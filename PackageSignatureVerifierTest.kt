package com.example

import com.example.engine.OemPublicKeyRegistry
import com.example.engine.PackageSignatureVerifier
import com.example.engine.SignatureVerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackageSignatureVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun generateRsa2048KeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        return gen.generateKeyPair()
    }

    /**
     * Builds a real AVB 2.0 (AVB0) signed vbmeta image using an RSA-2048 key pair.
     */
    private fun buildSignedAvbImage(file: File, keyPair: KeyPair, corruptSignature: Boolean = false) {
        val rsaPub = keyPair.public as RSAPublicKey
        val rawMod = rsaPub.modulus.toByteArray()
        val modulus256 = when {
            rawMod.size == 256 -> rawMod
            rawMod.size > 256 -> rawMod.copyOfRange(rawMod.size - 256, rawMod.size)
            else -> ByteArray(256 - rawMod.size) + rawMod
        }

        // AvbRSAPublicKeyHeader (8 bytes) + 256-byte modulus + 256-byte rr = 520 bytes
        val avbKeyBlob = ByteArray(8 + 256 + 256)
        ByteBuffer.wrap(avbKeyBlob).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0, 2048)
            putInt(4, 0)
        }
        System.arraycopy(modulus256, 0, avbKeyBlob, 8, 256)

        val auxBlock = avbKeyBlob
        val authBlockSize = 32 + 256 // 32B SHA-256 hash + 256B RSA-2048 signature

        val header = ByteArray(256)
        System.arraycopy("AVB0".toByteArray(Charsets.US_ASCII), 0, header, 0, 4)
        ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(4, 1) // major
            putInt(8, 0) // minor
            putLong(12, authBlockSize.toLong())
            putLong(20, auxBlock.size.toLong())
            putInt(28, 1) // SHA256_RSA2048
            putLong(32, 0L) // hash offset
            putLong(40, 32L) // hash size
            putLong(48, 32L) // sig offset
            putLong(56, 256L) // sig size
            putLong(64, 0L) // pubkey offset
            putLong(72, avbKeyBlob.size.toLong())
        }
        val rel = "avbtool 1.3.0".toByteArray(Charsets.US_ASCII)
        System.arraycopy(rel, 0, header, 128, rel.size)

        val dataToSign = header + auxBlock
        val sha256 = MessageDigest.getInstance("SHA-256").digest(dataToSign)
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(dataToSign)
        }.sign()

        if (corruptSignature) {
            sig[0] = (sig[0].toInt() xor 0xFF).toByte()
        }

        val authBlock = sha256 + sig
        file.writeBytes(header + authBlock + auxBlock)
    }

    @Test
    fun `valid signed AVB0 image passes RSA signature and pinned key fingerprint check`() {
        val kp = generateRsa2048KeyPair()
        val imgFile = tempFolder.newFile("vbmeta.img")
        buildSignedAvbImage(imgFile, kp)

        val pinnedFp = OemPublicKeyRegistry.sha256Hex(kp.public.encoded)
        val report = PackageSignatureVerifier.verifyFile(
            file = imgFile,
            fileName = "vbmeta.img",
            pinnedKeyFingerprintHex = pinnedFp
        )

        assertEquals(SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY, report.status)
        assertTrue(report.isCryptographicallyValid)
        assertTrue(report.integrityPassed)
    }

    @Test
    fun `corrupted AVB0 RSA signature fails verification`() {
        val kp = generateRsa2048KeyPair()
        val imgFile = tempFolder.newFile("boot_tampered.img")
        buildSignedAvbImage(imgFile, kp, corruptSignature = true)

        val report = PackageSignatureVerifier.verifyFile(
            file = imgFile,
            fileName = "boot_tampered.img"
        )

        assertEquals(SignatureVerificationStatus.INVALID_SIGNATURE, report.status)
        assertFalse(report.isCryptographicallyValid)
        assertFalse(report.integrityPassed)
    }

    @Test
    fun `mismatched pinned OEM key fails with KEY_MISMATCH`() {
        val kp1 = generateRsa2048KeyPair()
        val kp2 = generateRsa2048KeyPair()
        val imgFile = tempFolder.newFile("vbmeta_wrong_key.img")
        buildSignedAvbImage(imgFile, kp1)

        val wrongPinnedFp = OemPublicKeyRegistry.sha256Hex(kp2.public.encoded)
        val report = PackageSignatureVerifier.verifyFile(
            file = imgFile,
            fileName = "vbmeta_wrong_key.img",
            pinnedKeyFingerprintHex = wrongPinnedFp
        )

        assertEquals(SignatureVerificationStatus.KEY_MISMATCH, report.status)
        assertFalse(report.integrityPassed)
    }

    @Test
    fun `zip with tampered entry fails MANIFEST_MF hash verification`() {
        val zipFile = tempFolder.newFile("tampered_rom.zip")
        val originalPayload = "original-rom-bytes".toByteArray()
        val validDigestB64 = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(originalPayload)
        )
        val manifestText = "Manifest-Version: 1.0\r\n\r\nName: payload.bin\r\nSHA-256-Digest: $validDigestB64\r\n\r\n"

        ZipOutputStream(ByteArrayOutputStream().also { }).close()
        zipFile.outputStream().use { fos ->
            ZipOutputStream(fos).use { zos ->
                zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
                zos.write(manifestText.toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("payload.bin"))
                zos.write("tampered-rom-bytes".toByteArray())
                zos.closeEntry()
            }
        }

        val report = PackageSignatureVerifier.verifyFile(
            file = zipFile,
            fileName = "tampered_rom.zip"
        )

        assertEquals(SignatureVerificationStatus.HASH_MISMATCH, report.status)
        assertFalse(report.integrityPassed)
    }
}
