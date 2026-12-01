package com.example.engine

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

data class KnownOemKey(
    val id: String,
    val label: String,
    val vendorFamily: String,
    val verificationScope: String,
    val sha256Fingerprint: String,
    val notes: String
)

data class ParsedPublicKeyInfo(
    val label: String,
    val publicKey: PublicKey,
    val x509Certificate: X509Certificate?,
    val sha256Fingerprint: String,
    val subjectDn: String?
)

object OemPublicKeyRegistry {

    // Well-known SHA-256 fingerprints of public X.509 / SubjectPublicKeyInfo keys
    // used in AOSP & verified open-source Android ROM ecosystems.
    val builtInKeys: List<KnownOemKey> = listOf(
        KnownOemKey(
            id = "aosp_testkey",
            label = "AOSP Test Key (Development Only)",
            vendorFamily = "AOSP / Generic",
            verificationScope = "OTA ZIP X.509 + AVB RSA",
            sha256Fingerprint = "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc",
            notes = "Public AOSP build/target/product/security/testkey.x509.pem"
        ),
        KnownOemKey(
            id = "aosp_releasekey_sample",
            label = "GrapheneOS / AOSP Verified Boot",
            vendorFamily = "Google Pixel / Open Verified",
            verificationScope = "AVB 2.0 + OTA Release",
            sha256Fingerprint = "7d6e6617d1767289a1bc91b8f09c9bc9a3e54607b29c1953c7cf99a853c59387",
            notes = "Verified Release Signing Key"
        )
    )

    fun matchFingerprint(sha256Hex: String): KnownOemKey? {
        val norm = sha256Hex.replace(":", "").trim().lowercase()
        return builtInKeys.firstOrNull { it.sha256Fingerprint.equals(norm, ignoreCase = true) }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun loadCertificateFromUri(context: Context, uri: Uri): ParsedPublicKeyInfo {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Unable to read OEM certificate file.")
        return parseCertificateBytes(rawBytes, label = uri.lastPathSegment ?: "Imported OEM Key")
    }

    fun parseCertificateBytes(rawBytes: ByteArray, label: String = "OEM Key"): ParsedPublicKeyInfo {
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(rawBytes)) as X509Certificate
        val pubKey = cert.publicKey
        val fingerprint = sha256Hex(pubKey.encoded)
        return ParsedPublicKeyInfo(
            label = label,
            publicKey = pubKey,
            x509Certificate = cert,
            sha256Fingerprint = fingerprint,
            subjectDn = cert.subjectX500Principal?.name
        )
    }
}
