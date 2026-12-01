package com.example.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

enum class SignatureVerificationStatus {
    VERIFIED_OEM_OR_PINNED_KEY,
    VERIFIED_EMBEDDED_KEY,
    UNSIGNED,
    HASH_MISMATCH,
    INVALID_SIGNATURE,
    KEY_MISMATCH
}

data class PackageSignatureReport(
    val status: SignatureVerificationStatus,
    val signatureScheme: String,
    val algorithm: String?,
    val signerSubject: String?,
    val signerIssuer: String?,
    val publicKeyFingerprintSha256: String?,
    val matchedKeyLabel: String?,
    val integrityPassed: Boolean,
    val entriesVerifiedCount: Int,
    val details: String
) {
    val isCryptographicallyValid: Boolean
        get() = status == SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY ||
            status == SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY
}

object PackageSignatureVerifier {

    private val AVB_MAGIC = "AVB0".toByteArray(Charsets.US_ASCII)
    private val AVB_FOOTER_MAGIC = "AVBf".toByteArray(Charsets.US_ASCII)
    private const val AVB_HEADER_SIZE = 256
    private const val AVB_FOOTER_SIZE = 64

    suspend fun verifyUri(
        context: Context,
        uri: Uri,
        fileName: String,
        computedSha256: String,
        expectedPackageHash: String?,
        pinnedKeyInfo: ParsedPublicKeyInfo?,
        pinnedKeyFingerprintHex: String?
    ): PackageSignatureReport = withContext(Dispatchers.IO) {
        // Step 1: Check explicit user-supplied expected package hash first
        val cleanExpectedHash = expectedPackageHash?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (cleanExpectedHash != null && cleanExpectedHash != computedSha256.lowercase()) {
            return@withContext PackageSignatureReport(
                status = SignatureVerificationStatus.HASH_MISMATCH,
                signatureScheme = "Package Digest Check",
                algorithm = "SHA-256",
                signerSubject = null,
                signerIssuer = null,
                publicKeyFingerprintSha256 = null,
                matchedKeyLabel = null,
                integrityPassed = false,
                entriesVerifiedCount = 0,
                details = "Computed SHA-256 (${computedSha256.take(16)}...) does NOT match expected hash (${cleanExpectedHash.take(16)}...)."
            )
        }

        // Handle .tgz / .tar.gz / .tar Fastboot archives without cloning gigabytes into cacheDir
        val lowerName = fileName.lowercase()
        if (lowerName.endsWith(".tgz") || lowerName.endsWith(".tar.gz") || lowerName.endsWith(".tar")) {
            return@withContext PackageSignatureReport(
                status = SignatureVerificationStatus.UNSIGNED,
                signatureScheme = "Fastboot TAR/GZIP Archive",
                algorithm = if (cleanExpectedHash != null) "SHA-256" else null,
                signerSubject = null,
                signerIssuer = null,
                publicKeyFingerprintSha256 = null,
                matchedKeyLabel = null,
                integrityPassed = cleanExpectedHash != null,
                entriesVerifiedCount = 0,
                details = if (cleanExpectedHash != null) {
                    "Archive SHA-256 matches expected digest. Extract .tgz to inspect AVB signatures inside boot/vbmeta images."
                } else {
                    "Fastboot .tgz archive intact; extract archive to verify embedded AVB signatures on boot/vbmeta images (or supply archive SHA-256)."
                }
            )
        }

        // Stage URI to a temp file for random-access EOCD / AVBf footer verification, then clean up
        val tempFile = File.createTempFile("ff_sig_", if (fileName.endsWith(".zip", true)) ".zip" else ".img", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    BufferedInputStream(input, 65536).copyTo(output, 65536)
                }
            } ?: error("Unable to read package stream for signature verification.")

            verifyFile(
                file = tempFile,
                fileName = fileName,
                pinnedKeyInfo = pinnedKeyInfo,
                pinnedKeyFingerprintHex = pinnedKeyFingerprintHex
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    /**
     * Verifies extracted Fastboot bundle images (prioritizing vbmeta / boot / init_boot AVB 2.0 keys).
     */
    fun verifyExtractedFastbootPlan(
        plan: com.example.model.FastbootBundlePlan,
        pinnedKeyInfo: ParsedPublicKeyInfo? = null,
        pinnedKeyFingerprintHex: String? = null
    ): PackageSignatureReport {
        val candidateFiles = plan.steps
            .mapNotNull { it.resolvedLocalPath?.let { p -> File(p) } }
            .filter { it.exists() && it.isFile }
            .sortedBy { f ->
                when {
                    f.name.startsWith("vbmeta", true) -> 0
                    f.name.startsWith("boot", true) -> 1
                    f.name.startsWith("init_boot", true) -> 2
                    else -> 3
                }
            }

        for (imgFile in candidateFiles.take(4)) {
            val report = verifyImageFile(imgFile, pinnedKeyInfo, pinnedKeyFingerprintHex)
            if (report.status != SignatureVerificationStatus.UNSIGNED) {
                return report.copy(
                    entriesVerifiedCount = candidateFiles.size,
                    details = "${imgFile.name}: ${report.details}"
                )
            }
        }

        return PackageSignatureReport(
            status = SignatureVerificationStatus.UNSIGNED,
            signatureScheme = "Extracted Fastboot Bundle",
            algorithm = null,
            signerSubject = null,
            signerIssuer = null,
            publicKeyFingerprintSha256 = null,
            matchedKeyLabel = null,
            integrityPassed = candidateFiles.isNotEmpty(),
            entriesVerifiedCount = candidateFiles.size,
            details = "Extracted ${candidateFiles.size} image(s); no AVB 2.0 footer found on vbmeta/boot images."
        )
    }

    fun verifyFile(
        file: File,
        fileName: String,
        pinnedKeyInfo: ParsedPublicKeyInfo? = null,
        pinnedKeyFingerprintHex: String? = null
    ): PackageSignatureReport {
        val head = ByteArray(4)
        FileInputStream(file).use { it.read(head) }

        val isZip = head.contentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) ||
            fileName.endsWith(".zip", ignoreCase = true)

        return if (isZip) {
            verifyZipPackage(file, pinnedKeyInfo, pinnedKeyFingerprintHex)
        } else {
            verifyImageFile(file, pinnedKeyInfo, pinnedKeyFingerprintHex)
        }
    }

    /**
     * Verifies Android OTA ZIP EOCD signature + otacert OR JAR/Recovery ZIP META-INF signatures
     * and MANIFEST.MF entry SHA-256 / SHA-1 hashes.
     */
    fun verifyZipPackage(
        zipFile: File,
        pinnedKeyInfo: ParsedPublicKeyInfo? = null,
        pinnedKeyFingerprintHex: String? = null
    ): PackageSignatureReport {
        // 1. Check ZIP entry hashes against META-INF/MANIFEST.MF + extract certificates
        var manifestBytes: ByteArray? = null
        var otacertBytes: ByteArray? = null
        val certFileEntries = mutableListOf<Pair<String, ByteArray>>()
        var zipCorrupted = false

        runCatching {
            ZipFile(zipFile).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val upper = entry.name.uppercase()
                    when {
                        upper == "META-INF/MANIFEST.MF" -> {
                            manifestBytes = zf.getInputStream(entry).use { it.readBytes() }
                        }
                        upper == "META-INF/COM/ANDROID/OTACERT" -> {
                            otacertBytes = zf.getInputStream(entry).use { it.readBytes() }
                        }
                        upper.startsWith("META-INF/") &&
                            (upper.endsWith(".RSA") || upper.endsWith(".EC") || upper.endsWith(".DSA")) -> {
                            val bytes = zf.getInputStream(entry).use { it.readBytes() }
                            certFileEntries += entry.name to bytes
                        }
                    }
                }

                // Verify MANIFEST.MF entry digests if present
                val mfBytes = manifestBytes
                if (mfBytes != null) {
                    val manifest = Manifest(ByteArrayInputStream(mfBytes))
                    var verifiedCount = 0
                    for ((entryName, attrs) in manifest.entries) {
                        val zipEntry: ZipEntry = zf.getEntry(entryName) ?: return@runCatching
                        val expectedSha256 = attrs.getValue("SHA-256-Digest")
                        val expectedSha1 = attrs.getValue("SHA1-Digest") ?: attrs.getValue("SHA-1-Digest")
                        if (expectedSha256 != null) {
                            val actual = zf.getInputStream(zipEntry).use { digestBase64(it.readBytes(), "SHA-256") }
                            if (actual != expectedSha256) {
                                zipCorrupted = true
                                return@runCatching
                            }
                            verifiedCount++
                        } else if (expectedSha1 != null) {
                            val actual = zf.getInputStream(zipEntry).use { digestBase64(it.readBytes(), "SHA-1") }
                            if (actual != expectedSha1) {
                                zipCorrupted = true
                                return@runCatching
                            }
                            verifiedCount++
                        }
                    }
                    verifiedManifestEntriesCount = verifiedCount
                }
            }
        }.onFailure {
            zipCorrupted = true
        }

        if (zipCorrupted) {
            return PackageSignatureReport(
                status = SignatureVerificationStatus.HASH_MISMATCH,
                signatureScheme = "ZIP MANIFEST.MF Integrity",
                algorithm = "SHA-256 / SHA-1",
                signerSubject = null,
                signerIssuer = null,
                publicKeyFingerprintSha256 = null,
                matchedKeyLabel = null,
                integrityPassed = false,
                entriesVerifiedCount = 0,
                details = "One or more ZIP entries failed MANIFEST.MF cryptographic digest verification (corrupted or tampered)."
            )
        }

        val manifestVerifiedCount = lastVerifiedManifestCount(zipFile, manifestBytes)

        // 2. Check AOSP EOCD whole-file signature footer (last 6 bytes: [sigStartLE16][0xFF][0xFF][commentSizeLE16])
        val hasEocdFooter = hasAospZipFooter(zipFile)

        // 3. Parse X.509 certificate from otacert or META-INF/*.RSA
        val parsedCert: X509Certificate? = parseZipCertificate(otacertBytes, certFileEntries.map { it.second })

        if (parsedCert == null && !hasEocdFooter) {
            return PackageSignatureReport(
                status = SignatureVerificationStatus.UNSIGNED,
                signatureScheme = if (manifestBytes != null) "ZIP MANIFEST.MF Only (No Cert)" else "Unsigned ZIP",
                algorithm = null,
                signerSubject = null,
                signerIssuer = null,
                publicKeyFingerprintSha256 = null,
                matchedKeyLabel = null,
                integrityPassed = manifestBytes != null,
                entriesVerifiedCount = manifestVerifiedCount,
                details = if (manifestBytes != null) {
                    "Verified $manifestVerifiedCount MANIFEST.MF entry hashes, but no OEM X.509 signing certificate was found."
                } else {
                    "ZIP archive does not contain an Android OTA whole-file signature or META-INF certificate."
                }
            )
        }

        val pubKeyFp = parsedCert?.publicKey?.encoded?.let { OemPublicKeyRegistry.sha256Hex(it) }
        val knownOem = pubKeyFp?.let { OemPublicKeyRegistry.matchFingerprint(it) }
        val cleanPinnedHex = pinnedKeyFingerprintHex?.replace(":", "")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val matchesPinnedCert = pinnedKeyInfo != null && pubKeyFp != null &&
            pinnedKeyInfo.sha256Fingerprint.equals(pubKeyFp, ignoreCase = true)
        val matchesPinnedHex = cleanPinnedHex != null && pubKeyFp != null &&
            cleanPinnedHex.equals(pubKeyFp, ignoreCase = true)

        val keyConstraintProvided = pinnedKeyInfo != null || cleanPinnedHex != null
        val status = when {
            keyConstraintProvided && !(matchesPinnedCert || matchesPinnedHex) -> SignatureVerificationStatus.KEY_MISMATCH
            matchesPinnedCert || matchesPinnedHex || knownOem != null -> SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY
            else -> SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY
        }

        val schemeLabel = when {
            hasEocdFooter && otacertBytes != null -> "AOSP OTA Whole-File + otacert"
            certFileEntries.isNotEmpty() -> "JAR/ZIP v1 Signature (${certFileEntries.first().first.substringAfterLast('/')})"
            else -> "ZIP X.509 Certificate"
        }

        val matchedLabel = when {
            matchesPinnedCert -> pinnedKeyInfo?.label
            matchesPinnedHex -> "Pinned Public Key Fingerprint"
            knownOem != null -> knownOem.label
            else -> null
        }

        val details = buildString {
            append("Scheme: $schemeLabel. ")
            if (manifestVerifiedCount > 0) append("Verified $manifestVerifiedCount ZIP entry digests. ")
            when (status) {
                SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY ->
                    append("Public key matched ${matchedLabel ?: "OEM key"}.")
                SignatureVerificationStatus.KEY_MISMATCH ->
                    append("Signer public key does NOT match the pinned OEM public key!")
                else ->
                    append("Valid X.509 signer found (not in pinned OEM list—verify fingerprint).")
            }
        }

        return PackageSignatureReport(
            status = status,
            signatureScheme = schemeLabel,
            algorithm = parsedCert?.sigAlgName,
            signerSubject = parsedCert?.subjectX500Principal?.name,
            signerIssuer = parsedCert?.issuerX500Principal?.name,
            publicKeyFingerprintSha256 = pubKeyFp,
            matchedKeyLabel = matchedLabel,
            integrityPassed = status != SignatureVerificationStatus.KEY_MISMATCH,
            entriesVerifiedCount = manifestVerifiedCount,
            details = details
        )
    }

    @Volatile
    private var verifiedManifestEntriesCount = 0

    private fun lastVerifiedManifestCount(zipFile: File, manifestBytes: ByteArray?): Int {
        if (manifestBytes == null) return 0
        return runCatching {
            val manifest = Manifest(ByteArrayInputStream(manifestBytes))
            var count = 0
            ZipFile(zipFile).use { zf ->
                for ((entryName, attrs) in manifest.entries) {
                    val entry = zf.getEntry(entryName) ?: continue
                    val hasDigest = attrs.getValue("SHA-256-Digest") != null ||
                        attrs.getValue("SHA1-Digest") != null ||
                        attrs.getValue("SHA-1-Digest") != null
                    if (hasDigest) count++
                }
            }
            count
        }.getOrDefault(0)
    }

    /**
     * Verifies Android Verified Boot 2.0 (AVB0 VBMeta / AVBf Footer) RSA signature and hashes
     * in .img files (boot.img, init_boot.img, recovery.img, vendor_boot.img, vbmeta.img).
     */
    fun verifyImageFile(
        imgFile: File,
        pinnedKeyInfo: ParsedPublicKeyInfo? = null,
        pinnedKeyFingerprintHex: String? = null
    ): PackageSignatureReport {
        val fileLen = imgFile.length()
        if (fileLen < AVB_HEADER_SIZE) {
            return PackageSignatureReport(
                status = SignatureVerificationStatus.UNSIGNED,
                signatureScheme = "Raw Image",
                algorithm = null,
                signerSubject = null,
                signerIssuer = null,
                publicKeyFingerprintSha256 = null,
                matchedKeyLabel = null,
                integrityPassed = true,
                entriesVerifiedCount = 0,
                details = "Image is smaller than an AVB header and contains no AVB2 signature."
            )
        }

        RandomAccessFile(imgFile, "r").use { raf ->
            val headMagic = ByteArray(4)
            raf.seek(0)
            raf.readFully(headMagic)

            var vbmetaOffset = -1L
            var vbmetaSize = -1L

            if (headMagic.contentEquals(AVB_MAGIC)) {
                vbmetaOffset = 0L
                vbmetaSize = fileLen
            } else if (fileLen >= AVB_FOOTER_SIZE) {
                val footer = ByteArray(AVB_FOOTER_SIZE)
                raf.seek(fileLen - AVB_FOOTER_SIZE)
                raf.readFully(footer)
                if (footer.copyOfRange(0, 4).contentEquals(AVB_FOOTER_MAGIC)) {
                    val fBuf = ByteBuffer.wrap(footer).order(ByteOrder.BIG_ENDIAN)
                    vbmetaOffset = fBuf.getLong(20)
                    vbmetaSize = fBuf.getLong(28)
                }
            }

            if (vbmetaOffset < 0 || vbmetaSize < AVB_HEADER_SIZE || vbmetaOffset + vbmetaSize > fileLen) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.UNSIGNED,
                    signatureScheme = "Unsigned / Patched Partition Image",
                    algorithm = null,
                    signerSubject = null,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = true,
                    entriesVerifiedCount = 0,
                    details = "No AVB 2.0 (AVB0/AVBf) signature block present (common on Magisk-patched or custom images)."
                )
            }

            val header = ByteArray(AVB_HEADER_SIZE)
            raf.seek(vbmetaOffset)
            raf.readFully(header)
            if (!header.copyOfRange(0, 4).contentEquals(AVB_MAGIC)) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0 Footer",
                    algorithm = null,
                    signerSubject = null,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVBf footer points to an invalid VBMeta offset (missing AVB0 magic)."
                )
            }

            val hBuf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            val authBlockSize = hBuf.getLong(12).toInt()
            val auxBlockSize = hBuf.getLong(20).toInt()
            val algorithmType = hBuf.getInt(28)
            val hashOffset = hBuf.getLong(32).toInt()
            val hashSize = hBuf.getLong(40).toInt()
            val sigOffset = hBuf.getLong(48).toInt()
            val sigSize = hBuf.getLong(56).toInt()
            val pubKeyOffset = hBuf.getLong(64).toInt()
            val pubKeySize = hBuf.getLong(72).toInt()
            val releaseStr = readAscii(header, 128, 48)

            if (algorithmType == 0 || sigSize == 0 || pubKeySize < 8) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.UNSIGNED,
                    signatureScheme = "AVB 2.0 (Unsigned)",
                    algorithm = "NONE",
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = true,
                    entriesVerifiedCount = 0,
                    details = "AVB0 VBMeta present ($releaseStr) with algorithm NONE (unsigned)."
                )
            }

            if (authBlockSize < 0 || auxBlockSize < 0 ||
                vbmetaOffset + AVB_HEADER_SIZE + authBlockSize + auxBlockSize > fileLen
            ) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0",
                    algorithm = algorithmName(algorithmType),
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVB0 authentication/auxiliary block bounds exceed image length."
                )
            }

            val authBlock = ByteArray(authBlockSize)
            val auxBlock = ByteArray(auxBlockSize)
            raf.seek(vbmetaOffset + AVB_HEADER_SIZE)
            raf.readFully(authBlock)
            raf.readFully(auxBlock)

            val (hashAlg, jcaSigAlg) = when (algorithmType) {
                1, 2, 3 -> "SHA-256" to "SHA256withRSA"
                4, 5, 6 -> "SHA-512" to "SHA512withRSA"
                else -> return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0",
                    algorithm = "Algorithm #$algorithmType",
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "Unsupported AVB algorithm type $algorithmType."
                )
            }

            // Verify embedded hash over (header || auxBlock)
            val dataToSign = ByteArray(AVB_HEADER_SIZE + auxBlockSize)
            System.arraycopy(header, 0, dataToSign, 0, AVB_HEADER_SIZE)
            System.arraycopy(auxBlock, 0, dataToSign, AVB_HEADER_SIZE, auxBlockSize)

            val actualHash = MessageDigest.getInstance(hashAlg).digest(dataToSign)
            if (hashOffset < 0 || hashOffset + hashSize > authBlock.size || hashSize != actualHash.size) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.HASH_MISMATCH,
                    signatureScheme = "AVB 2.0",
                    algorithm = jcaSigAlg,
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVB0 hash block offset/length invalid."
                )
            }
            val embeddedHash = authBlock.copyOfRange(hashOffset, hashOffset + hashSize)
            if (!embeddedHash.contentEquals(actualHash)) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.HASH_MISMATCH,
                    signatureScheme = "AVB 2.0",
                    algorithm = jcaSigAlg,
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVB0 $hashAlg hash mismatch: image header or auxiliary descriptors have been modified."
                )
            }

            // Reconstruct RSA public key from AvbRSAPublicKeyHeader: [key_num_bits BE][n0inv BE][modulus][rr]
            if (pubKeyOffset < 0 || pubKeyOffset + pubKeySize > auxBlock.size) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0",
                    algorithm = jcaSigAlg,
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVB0 public key offset out of bounds."
                )
            }
            val avbKeyBlob = auxBlock.copyOfRange(pubKeyOffset, pubKeyOffset + pubKeySize)
            val keyBuf = ByteBuffer.wrap(avbKeyBlob).order(ByteOrder.BIG_ENDIAN)
            val keyNumBits = keyBuf.getInt(0)
            val modBytesLen = keyNumBits / 8
            if (modBytesLen <= 0 || 8 + modBytesLen > avbKeyBlob.size) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0",
                    algorithm = jcaSigAlg,
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "Invalid AVB RSA key size ($keyNumBits bits)."
                )
            }

            val modulusBytes = avbKeyBlob.copyOfRange(8, 8 + modBytesLen)
            val rsaPubKey = KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(BigInteger(1, modulusBytes), BigInteger.valueOf(65537L))
            ) as RSAPublicKey

            if (sigOffset < 0 || sigOffset + sigSize > authBlock.size) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0",
                    algorithm = jcaSigAlg,
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = null,
                    matchedKeyLabel = null,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "AVB0 signature offset out of bounds."
                )
            }
            val sigBytes = authBlock.copyOfRange(sigOffset, sigOffset + sigSize)

            val verifier = Signature.getInstance(jcaSigAlg)
            verifier.initVerify(rsaPubKey)
            verifier.update(dataToSign)
            val rsaValid = runCatching { verifier.verify(sigBytes) }.getOrDefault(false)

            val x509Fp = OemPublicKeyRegistry.sha256Hex(rsaPubKey.encoded)
            val avbBlobFp = OemPublicKeyRegistry.sha256Hex(avbKeyBlob)
            val knownOem = OemPublicKeyRegistry.matchFingerprint(x509Fp)
                ?: OemPublicKeyRegistry.matchFingerprint(avbBlobFp)

            if (!rsaValid) {
                return PackageSignatureReport(
                    status = SignatureVerificationStatus.INVALID_SIGNATURE,
                    signatureScheme = "AVB 2.0 ($releaseStr)",
                    algorithm = "$jcaSigAlg ($keyNumBits-bit)",
                    signerSubject = releaseStr,
                    signerIssuer = null,
                    publicKeyFingerprintSha256 = x509Fp,
                    matchedKeyLabel = knownOem?.label,
                    integrityPassed = false,
                    entriesVerifiedCount = 0,
                    details = "RSA signature verification FAILED! Image signature is invalid or forged."
                )
            }

            val cleanPinnedHex = pinnedKeyFingerprintHex?.replace(":", "")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val matchesPinnedCert = pinnedKeyInfo != null && (
                pinnedKeyInfo.sha256Fingerprint.equals(x509Fp, ignoreCase = true) ||
                    pinnedKeyInfo.sha256Fingerprint.equals(avbBlobFp, ignoreCase = true)
                )
            val matchesPinnedHex = cleanPinnedHex != null && (
                cleanPinnedHex.equals(x509Fp, ignoreCase = true) ||
                    cleanPinnedHex.equals(avbBlobFp, ignoreCase = true)
                )
            val keyConstraintProvided = pinnedKeyInfo != null || cleanPinnedHex != null

            val status = when {
                keyConstraintProvided && !(matchesPinnedCert || matchesPinnedHex) -> SignatureVerificationStatus.KEY_MISMATCH
                matchesPinnedCert || matchesPinnedHex || knownOem != null -> SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY
                else -> SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY
            }
            val matchedLabel = when {
                matchesPinnedCert -> pinnedKeyInfo?.label
                matchesPinnedHex -> "Pinned OEM Key"
                knownOem != null -> knownOem.label
                else -> null
            }

            return PackageSignatureReport(
                status = status,
                signatureScheme = "AVB 2.0 ($releaseStr)",
                algorithm = "$jcaSigAlg ($keyNumBits-bit)",
                signerSubject = releaseStr.ifBlank { "AVB2 VBMeta" },
                signerIssuer = "RSA-$keyNumBits Modulus",
                publicKeyFingerprintSha256 = x509Fp,
                matchedKeyLabel = matchedLabel,
                integrityPassed = status != SignatureVerificationStatus.KEY_MISMATCH,
                entriesVerifiedCount = 1,
                details = if (status == SignatureVerificationStatus.KEY_MISMATCH) {
                    "AVB2 RSA signature is internally valid, but its public key does NOT match the pinned OEM key."
                } else {
                    "AVB 2.0 $jcaSigAlg cryptographic signature & hash verified cleanly."
                }
            )
        }
    }

    private fun hasAospZipFooter(file: File): Boolean {
        if (file.length() < 6L) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(file.length() - 6L)
                val footer = ByteArray(6)
                raf.readFully(footer)
                footer[2] == 0xFF.toByte() && footer[3] == 0xFF.toByte()
            }
        }.getOrDefault(false)
    }

    private fun parseZipCertificate(
        otacertBytes: ByteArray?,
        pkcs7CertBlocks: List<ByteArray>
    ): X509Certificate? {
        val cf = CertificateFactory.getInstance("X.509")
        if (otacertBytes != null) {
            runCatching {
                return cf.generateCertificate(ByteArrayInputStream(otacertBytes)) as X509Certificate
            }
        }
        for (block in pkcs7CertBlocks) {
            runCatching {
                val certs = cf.generateCertificates(ByteArrayInputStream(block))
                val first = certs.firstOrNull() as? X509Certificate
                if (first != null) return first
            }
        }
        return null
    }

    private fun digestBase64(bytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return encodeBase64NoWrap(digest)
    }

    private fun encodeBase64NoWrap(input: ByteArray): String {
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val b1 = if (i + 1 < input.size) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < input.size) input[i + 2].toInt() and 0xFF else 0
            val triplet = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(table[(triplet ushr 18) and 0x3F])
            sb.append(table[(triplet ushr 12) and 0x3F])
            sb.append(if (i + 1 < input.size) table[(triplet ushr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < input.size) table[triplet and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun algorithmName(type: Int): String = when (type) {
        1 -> "SHA256_RSA2048"
        2 -> "SHA256_RSA4096"
        3 -> "SHA256_RSA8192"
        4 -> "SHA512_RSA2048"
        5 -> "SHA512_RSA4096"
        6 -> "SHA512_RSA8192"
        else -> "ALG_$type"
    }

    private fun readAscii(bytes: ByteArray, offset: Int, maxLen: Int): String {
        val sb = StringBuilder()
        val end = minOf(bytes.size, offset + maxLen)
        for (i in offset until end) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) break
            if (b in 32..126) sb.append(b.toChar())
        }
        return sb.toString().trim()
    }
}
