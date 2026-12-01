package com.example.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class DownloadedFirmwareFile(
    val file: File,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long
) {
    val contentUri: Uri
        get() = Uri.fromFile(file)
}

data class FirmwarePortalLink(
    val id: String,
    val name: String,
    val subtitle: String,
    val url: String,
    val supportedFormats: String
)

object FirmwarePortalCatalog {
    val portals: List<FirmwarePortalLink> = listOf(
        FirmwarePortalLink(
            id = "google_ota",
            name = "Google Pixel Full OTA & Factory Images",
            subtitle = "Official signed Android system & security upgrades for Pixel 6–9 series",
            url = "https://developers.google.com/android/ota",
            supportedFormats = "Signed A/B OTA .zip"
        ),
        FirmwarePortalLink(
            id = "lineageos",
            name = "LineageOS Official Builds",
            subtitle = "Verified open-source AOSP upgrades for 200+ supported smartphones",
            url = "https://download.lineageos.org/",
            supportedFormats = "ROM .zip + boot/recovery .img"
        ),
        FirmwarePortalLink(
            id = "grapheneos",
            name = "GrapheneOS Releases",
            subtitle = "Hardened privacy & security Android releases with verified boot",
            url = "https://grapheneos.org/releases",
            supportedFormats = "Factory .zip / OTA .zip"
        ),
        FirmwarePortalLink(
            id = "fairphone",
            name = "Fairphone Official OS Packages",
            subtitle = "Official Fastboot-flashable factory firmware archives",
            url = "https://support.fairphone.com/hc/en-us/articles/18896094650513",
            supportedFormats = "Fastboot .zip / .img"
        ),
        FirmwarePortalLink(
            id = "nothing_archive",
            name = "Nothing / OnePlus / Xiaomi Firmware Info",
            subtitle = "Community-indexed official firmware & fastboot ROM mirrors",
            url = "https://xdaforums.com/",
            supportedFormats = "Fastboot / Recovery .zip"
        )
    )
}

object FirmwareDownloader {

    data class DownloadResult(
        val success: Boolean,
        val file: File? = null,
        val sha256: String? = null,
        val errorMessage: String? = null
    )

    fun getFirmwareDir(context: Context): File {
        val dir = context.getExternalFilesDir("firmware_downloads")
            ?: File(context.filesDir, "firmware_downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listDownloadedFiles(context: Context): List<DownloadedFirmwareFile> {
        val dir = getFirmwareDir(context)
        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                DownloadedFirmwareFile(
                    file = it,
                    fileName = it.name,
                    sizeBytes = it.length(),
                    lastModifiedMillis = it.lastModified()
                )
            }
            .orEmpty()
    }

    suspend fun downloadFirmware(
        context: Context,
        rawUrl: String,
        expectedSha256: String?,
        onProgress: (Float, String) -> Unit
    ): DownloadResult = withContext(Dispatchers.IO) {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
            !cleanUrl.startsWith("http://", ignoreCase = true)
        ) {
            return@withContext DownloadResult(
                success = false,
                errorMessage = "Enter a valid HTTP/HTTPS firmware package URL."
            )
        }

        val dir = getFirmwareDir(context)
        var connection: HttpURLConnection? = null
        var partFile: File? = null

        try {
            var currentUrl = URL(cleanUrl)
            var redirects = 0
            while (redirects < 5) {
                val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "FlashForge-Android/1.0")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) error("Redirect without Location header.")
                    currentUrl = URL(currentUrl, loc)
                    redirects++
                } else {
                    connection = conn
                    break
                }
            }

            val activeConn = connection ?: error("Too many HTTP redirects.")
            val status = activeConn.responseCode
            if (status !in 200..299) {
                return@withContext DownloadResult(
                    success = false,
                    errorMessage = "HTTP $status ${activeConn.responseMessage.orEmpty()}"
                )
            }

            val fileName = resolveFileName(activeConn, currentUrl)
            val targetFile = File(dir, fileName)
            val tempPart = File(dir, "$fileName.part")
            partFile = tempPart

            val totalBytes = activeConn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            val startMs = System.currentTimeMillis()

            BufferedInputStream(activeConn.inputStream, 65536).use { input ->
                FileOutputStream(tempPart).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read

                        val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                        val mbps = (downloaded / (1024.0 * 1024.0)) / elapsedSec
                        val frac = if (totalBytes > 0) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                        val label = if (totalBytes > 0) {
                            "${(frac * 100).toInt()}% • %.1f MB/s".format(mbps)
                        } else {
                            "${downloaded / (1024 * 1024)} MB • %.1f MB/s".format(mbps)
                        }
                        onProgress(frac, label)
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            val cleanExpected = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (cleanExpected != null && cleanExpected != actualSha) {
                tempPart.delete()
                return@withContext DownloadResult(
                    success = false,
                    sha256 = actualSha,
                    errorMessage = "Downloaded file SHA-256 ($actualSha) did not match expected checksum ($cleanExpected). Deleted corrupted download."
                )
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempPart.renameTo(targetFile)) {
                tempPart.copyTo(targetFile, overwrite = true)
                tempPart.delete()
            }

            DownloadResult(
                success = true,
                file = targetFile,
                sha256 = actualSha
            )
        } catch (e: Exception) {
            partFile?.delete()
            DownloadResult(
                success = false,
                errorMessage = e.message ?: "Firmware download failed."
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun resolveFileName(conn: HttpURLConnection, url: URL): String {
        val disposition = conn.getHeaderField("Content-Disposition")
        if (!disposition.isNullOrBlank()) {
            val match = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(disposition)
            val candidate = match?.groupValues?.getOrNull(1)?.trim()
            if (!candidate.isNullOrBlank()) {
                return sanitizeFileName(candidate)
            }
        }
        val pathSeg = url.path.substringAfterLast('/').trim()
        return sanitizeFileName(if (pathSeg.isNotBlank()) pathSeg else "firmware_${System.currentTimeMillis()}.zip")
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(120)
            .ifBlank { "firmware_${System.currentTimeMillis()}.zip" }
}
