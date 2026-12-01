package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.BootImageHeaderInfo
import com.example.model.PackageFormat
import com.example.model.PayloadHeaderInfo
import com.example.model.RomPackageAnalysis
import com.example.model.SparseHeaderInfo
import com.example.model.ZipPackageSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipInputStream

object RomPackageInspector {

    private val BOOT_MAGIC = "ANDROID!".toByteArray(Charsets.US_ASCII)
    private val PAYLOAD_MAGIC = "CrAU".toByteArray(Charsets.US_ASCII)
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val SPARSE_MAGIC = byteArrayOf(0x3A, 0xFF.toByte(), 0x26, 0xED.toByte())

    suspend fun inspectUri(
        context: Context,
        uri: Uri,
        onProgress: (Float) -> Unit
    ): RomPackageAnalysis = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var fileName = "unknown_package"
        var fileSize = -1L

        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) fileSize = cursor.getLong(sizeIdx)
            }
        }

        // Pass 1: Read magic header + compute SHA-256 and MD5
        val sha256Digest = MessageDigest.getInstance("SHA-256")
        val md5Digest = MessageDigest.getInstance("MD5")
        val headerBuffer = ByteArray(4096)
        var headerBytesRead = 0
        var totalRead = 0L

        resolver.openInputStream(uri)?.use { rawStream ->
            val buffered = BufferedInputStream(rawStream, 65536)
            val chunk = ByteArray(65536)
            while (true) {
                val read = buffered.read(chunk)
                if (read <= 0) break
                if (headerBytesRead < headerBuffer.size) {
                    val toCopy = minOf(read, headerBuffer.size - headerBytesRead)
                    System.arraycopy(chunk, 0, headerBuffer, headerBytesRead, toCopy)
                    headerBytesRead += toCopy
                }
                sha256Digest.update(chunk, 0, read)
                md5Digest.update(chunk, 0, read)
                totalRead += read
                if (fileSize > 0) {
                    onProgress((totalRead.toFloat() / fileSize.toFloat()).coerceIn(0f, 0.85f))
                }
            }
        } ?: error("Unable to open selected file URI.")

        val actualSize = if (fileSize > 0) fileSize else totalRead
        val sha256Hex = sha256Digest.digest().joinToString("") { "%02x".format(it) }
        val md5Hex = md5Digest.digest().joinToString("") { "%02x".format(it) }

        val header = headerBuffer.copyOf(headerBytesRead)
        var format = detectMagicFormat(header, fileName)
        var bootInfo: BootImageHeaderInfo? = null
        var payloadInfo: PayloadHeaderInfo? = null
        var sparseInfo: SparseHeaderInfo? = null
        var zipSummary: ZipPackageSummary? = null
        val metadataMap = linkedMapOf<String, String>()
        val targetDevices = linkedSetOf<String>()
        val suggestedPartitions = linkedSetOf<String>()

        var fastbootBundlePlan: com.example.model.FastbootBundlePlan? = null

        when (format) {
            PackageFormat.ANDROID_BOOT_IMAGE -> {
                bootInfo = parseBootHeader(header)
                val lowerName = fileName.lowercase()
                when {
                    "init_boot" in lowerName -> suggestedPartitions += "init_boot"
                    "vendor_boot" in lowerName -> suggestedPartitions += "vendor_boot"
                    "recovery" in lowerName -> suggestedPartitions += "recovery"
                    else -> suggestedPartitions += listOf("boot", "init_boot")
                }
            }
            PackageFormat.AB_PAYLOAD_BIN -> {
                payloadInfo = parsePayloadHeader(header)
                suggestedPartitions += listOf("A/B OTA (system/vendor/boot)")
            }
            PackageFormat.SPARSE_IMAGE -> {
                sparseInfo = parseSparseHeader(header)
                val lowerName = fileName.lowercase()
                when {
                    "super" in lowerName -> suggestedPartitions += "super"
                    "system" in lowerName -> suggestedPartitions += "system"
                    "vendor" in lowerName -> suggestedPartitions += "vendor"
                    "userdata" in lowerName -> suggestedPartitions += "userdata"
                    else -> suggestedPartitions += "system"
                }
            }
            PackageFormat.AB_OTA_ZIP -> {
                val zipResult = inspectZipPackage(context, uri)
                zipSummary = zipResult.summary
                metadataMap.putAll(zipResult.metadata)
                targetDevices.addAll(zipResult.targets)
                format = zipResult.detectedFormat
                suggestedPartitions.addAll(zipResult.suggestedPartitions)
            }
            PackageFormat.FASTBOOT_TGZ_ARCHIVE -> {
                val isGzip = FastbootTgzEngine.isGzipStream(header, fileName)
                val tgzResult = context.contentResolver.openInputStream(uri)?.use { stream ->
                    FastbootTgzEngine.inspectTarStream(
                        rawStream = stream,
                        isGzip = isGzip,
                        sourceLabel = fileName
                    )
                }
                if (tgzResult != null) {
                    zipSummary = ZipPackageSummary(
                        totalEntries = tgzResult.totalEntries,
                        hasPayloadBin = false,
                        hasUpdaterScript = false,
                        hasAnyKernelScript = false,
                        imageFiles = tgzResult.imageFiles,
                        sampleEntries = tgzResult.sampleEntries
                    )
                    metadataMap.putAll(tgzResult.metadata)
                    targetDevices.addAll(tgzResult.targets)
                    fastbootBundlePlan = tgzResult.previewPlan
                    suggestedPartitions.addAll(tgzResult.previewPlan.steps.map { it.partitionName })
                }
            }
            PackageFormat.RAW_PARTITION_IMAGE -> {
                val lowerName = fileName.lowercase()
                when {
                    "vbmeta" in lowerName -> suggestedPartitions += "vbmeta"
                    "dtbo" in lowerName -> suggestedPartitions += "dtbo"
                    "boot" in lowerName -> suggestedPartitions += "boot"
                    "recovery" in lowerName -> suggestedPartitions += "recovery"
                    "radio" in lowerName || "modem" in lowerName -> suggestedPartitions += "modem"
                }
            }
            else -> Unit
        }

        onProgress(1f)

        RomPackageAnalysis(
            uriString = uri.toString(),
            fileName = fileName,
            fileSizeBytes = actualSize,
            sha256 = sha256Hex,
            md5 = md5Hex,
            format = format,
            bootImageHeader = bootInfo,
            payloadHeader = payloadInfo,
            sparseHeader = sparseInfo,
            zipSummary = zipSummary,
            extractedMetadata = metadataMap,
            detectedTargetDevices = targetDevices.toList(),
            suggestedPartitions = suggestedPartitions.toList(),
            fastbootBundlePlan = fastbootBundlePlan
        )
    }

    fun inspectExtractedFastbootPlan(
        plan: com.example.model.FastbootBundlePlan
    ): RomPackageAnalysis {
        val totalSize = plan.steps.sumOf { it.sizeBytes }
        val manifestSha = FastbootTgzEngine.computeDirectoryManifestSha256(plan)
        val targets = listOfNotNull(plan.targetCodename)
        val metadata = linkedMapOf(
            "extracted_root" to plan.extractedRootDir,
            "flash_steps" to "${plan.steps.size}"
        ).apply {
            plan.scriptName?.let { put("flash_script", it) }
            if (plan.skippedUnsafeCommands.isNotEmpty()) {
                put("skipped_lock_cmds", "${plan.skippedUnsafeCommands.size}")
            }
        }
        return RomPackageAnalysis(
            uriString = Uri.fromFile(File(plan.extractedRootDir)).toString(),
            fileName = plan.sourceLabel,
            fileSizeBytes = totalSize,
            sha256 = manifestSha,
            md5 = manifestSha.take(32),
            format = PackageFormat.FASTBOOT_TGZ_ARCHIVE,
            zipSummary = ZipPackageSummary(
                totalEntries = plan.steps.size,
                hasPayloadBin = false,
                hasUpdaterScript = false,
                hasAnyKernelScript = false,
                imageFiles = plan.steps.map { it.imageFileName },
                sampleEntries = plan.steps.map { "${it.partitionName} <- ${it.imageRelativePath}" }
            ),
            extractedMetadata = metadata,
            detectedTargetDevices = targets,
            suggestedPartitions = plan.steps.map { it.partitionName },
            fastbootBundlePlan = plan
        )
    }

    private fun detectMagicFormat(header: ByteArray, fileName: String): PackageFormat {
        if (header.size >= 8 && header.copyOfRange(0, 8).contentEquals(BOOT_MAGIC)) {
            return PackageFormat.ANDROID_BOOT_IMAGE
        }
        if (header.size >= 4 && header.copyOfRange(0, 4).contentEquals(PAYLOAD_MAGIC)) {
            return PackageFormat.AB_PAYLOAD_BIN
        }
        if (header.size >= 4 && header.copyOfRange(0, 4).contentEquals(SPARSE_MAGIC)) {
            return PackageFormat.SPARSE_IMAGE
        }
        if (header.size >= 4 && header.copyOfRange(0, 4).contentEquals(ZIP_MAGIC)) {
            return PackageFormat.AB_OTA_ZIP
        }
        if (FastbootTgzEngine.isGzipStream(header, fileName) || FastbootTgzEngine.isTarStream(header, fileName)) {
            return PackageFormat.FASTBOOT_TGZ_ARCHIVE
        }
        if (fileName.endsWith(".img", ignoreCase = true)) {
            return PackageFormat.RAW_PARTITION_IMAGE
        }
        return PackageFormat.UNKNOWN_BINARY
    }

    private fun parseBootHeader(header: ByteArray): BootImageHeaderInfo? {
        if (header.size < 64) return null
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        // offset 8: kernel_size, 12: kernel_addr, 16: ramdisk_size, 24: second_size, 36: page_size, 40: header_version
        val kernelSize = buf.getInt(8).toUInt().toLong()
        val ramdiskSize = buf.getInt(16).toUInt().toLong()
        val secondSize = buf.getInt(24).toUInt().toLong()
        val field36 = buf.getInt(36).toUInt().toLong()
        val headerVersion = buf.getInt(40)

        // In v3/v4, offset 36 is reserved/header_size and page size is fixed at 4096
        val isV3OrV4 = headerVersion in 3..4
        val pageSize = if (isV3OrV4) 4096 else field36.toInt().coerceAtLeast(2048)
        val osVersionRaw = if (header.size >= 48) buf.getInt(44).toUInt() else 0u

        val osVerStr = decodeOsVersion(osVersionRaw)
        val patchStr = decodePatchLevel(osVersionRaw)

        val boardName = if (!isV3OrV4 && header.size >= 64) {
            readNullTerminatedAscii(header, 48, 16)
        } else null

        val cmdline = when {
            !isV3OrV4 && header.size >= 576 -> readNullTerminatedAscii(header, 64, 512)
            isV3OrV4 && header.size >= 560 -> readNullTerminatedAscii(header, 48, 512)
            else -> null
        }

        return BootImageHeaderInfo(
            headerVersion = headerVersion.coerceIn(0, 4),
            kernelSize = kernelSize,
            ramdiskSize = ramdiskSize,
            secondOrVendorRamdiskSize = secondSize,
            pageSize = pageSize,
            osVersion = osVerStr,
            securityPatchLevel = patchStr,
            boardName = boardName?.takeIf { it.isNotBlank() },
            cmdline = cmdline?.takeIf { it.isNotBlank() }
        )
    }

    private fun decodeOsVersion(packed: UInt): String? {
        val osVal = packed shr 11
        if (osVal == 0u) return null
        val major = (osVal shr 14) and 0x7Fu
        val minor = (osVal shr 7) and 0x7Fu
        val patch = osVal and 0x7Fu
        return if (major > 0u) "$major.$minor.$patch" else null
    }

    private fun decodePatchLevel(packed: UInt): String? {
        val patchVal = packed and 0x7FFu
        if (patchVal == 0u) return null
        val yearOffset = (patchVal shr 4).toInt()
        val month = (patchVal and 0xFu).toInt()
        if (month !in 1..12) return null
        val year = 2000 + yearOffset
        return "%04d-%02d".format(year, month)
    }

    private fun parsePayloadHeader(header: ByteArray): PayloadHeaderInfo? {
        if (header.size < 24) return null
        val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        val version = buf.getLong(4)
        val manifestSize = buf.getLong(12)
        val sigSize = buf.getInt(20)
        return PayloadHeaderInfo(
            formatVersion = version,
            manifestSize = manifestSize,
            metadataSignatureSize = sigSize
        )
    }

    private fun parseSparseHeader(header: ByteArray): SparseHeaderInfo? {
        if (header.size < 28) return null
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val major = buf.getShort(4).toInt() and 0xFFFF
        val minor = buf.getShort(6).toInt() and 0xFFFF
        val blockSize = buf.getInt(12).toUInt().toLong()
        val totalBlocks = buf.getInt(16).toUInt().toLong()
        val totalChunks = buf.getInt(20).toUInt().toLong()
        return SparseHeaderInfo(
            majorVersion = major,
            minorVersion = minor,
            blockSize = blockSize,
            totalBlocks = totalBlocks,
            totalChunks = totalChunks,
            expandedSizeBytes = blockSize * totalBlocks
        )
    }

    private data class ZipInspectionResult(
        val summary: ZipPackageSummary,
        val metadata: Map<String, String>,
        val targets: Set<String>,
        val detectedFormat: PackageFormat,
        val suggestedPartitions: Set<String>
    )

    private fun inspectZipPackage(context: Context, uri: Uri): ZipInspectionResult {
        var totalEntries = 0
        var hasPayload = false
        var hasUpdaterScript = false
        var hasAnyKernel = false
        val imageFiles = mutableListOf<String>()
        val sampleEntries = mutableListOf<String>()
        val metadata = linkedMapOf<String, String>()
        val targets = linkedSetOf<String>()
        val suggestedPartitions = linkedSetOf<String>()

        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw, 65536)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory) {
                        totalEntries++
                        if (sampleEntries.size < 25) sampleEntries += name
                        when {
                            name.equals("payload.bin", ignoreCase = true) -> hasPayload = true
                            name.endsWith("updater-script", ignoreCase = true) -> hasUpdaterScript = true
                            name.endsWith("anykernel.sh", ignoreCase = true) -> {
                                hasAnyKernel = true
                                val content = readSmallTextEntry(zis)
                                parseAnyKernelText(content, metadata, targets)
                            }
                            name.equals("META-INF/com/android/metadata", ignoreCase = true) ||
                                name.equals("payload_properties.txt", ignoreCase = true) ||
                                name.equals("android-info.txt", ignoreCase = true) -> {
                                val content = readSmallTextEntry(zis)
                                parseKeyValueMetadata(content, metadata, targets)
                            }
                            name.endsWith(".img", ignoreCase = true) -> {
                                val shortImg = name.substringAfterLast('/')
                                imageFiles += shortImg
                                suggestedPartitions += shortImg.removeSuffix(".img")
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        val format = when {
            hasPayload -> PackageFormat.AB_OTA_ZIP
            hasAnyKernel -> PackageFormat.ANYKERNEL_ZIP
            hasUpdaterScript -> PackageFormat.LEGACY_RECOVERY_ZIP
            imageFiles.isNotEmpty() -> PackageFormat.FASTBOOT_IMAGE_BUNDLE
            else -> PackageFormat.LEGACY_RECOVERY_ZIP
        }

        if (hasPayload) suggestedPartitions += "A/B OTA Sideload / Payload"
        if (hasAnyKernel) suggestedPartitions += "boot / kernel"

        return ZipInspectionResult(
            summary = ZipPackageSummary(
                totalEntries = totalEntries,
                hasPayloadBin = hasPayload,
                hasUpdaterScript = hasUpdaterScript,
                hasAnyKernelScript = hasAnyKernel,
                imageFiles = imageFiles,
                sampleEntries = sampleEntries
            ),
            metadata = metadata,
            targets = targets,
            detectedFormat = format,
            suggestedPartitions = suggestedPartitions
        )
    }

    private fun readSmallTextEntry(zis: ZipInputStream, maxBytes: Int = 16384): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var total = 0
        while (total < maxBytes) {
            val r = zis.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (r <= 0) break
            baos.write(buf, 0, r)
            total += r
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private fun parseKeyValueMetadata(
        text: String,
        metadata: MutableMap<String, String>,
        targets: MutableSet<String>
    ) {
        text.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx > 0) {
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                metadata[key] = value
                if (key == "pre-device" || key == "post-device" || key == "device" || key == "require board") {
                    value.split(',', '|').map { it.trim() }.filter { it.isNotBlank() }.forEach {
                        targets += it
                    }
                }
            }
        }
    }

    private fun parseAnyKernelText(
        text: String,
        metadata: MutableMap<String, String>,
        targets: MutableSet<String>
    ) {
        text.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("device.name")) {
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx > 0) {
                    val key = trimmed.substring(0, eqIdx).trim()
                    val value = trimmed.substring(eqIdx + 1).trim().trim('"', '\'')
                    if (value.isNotBlank()) {
                        metadata[key] = value
                        targets += value
                    }
                }
            }
        }
    }

    private fun readNullTerminatedAscii(bytes: ByteArray, offset: Int, maxLen: Int): String {
        val end = minOf(bytes.size, offset + maxLen)
        val sb = StringBuilder()
        for (i in offset until end) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) break
            if (b in 32..126) sb.append(b.toChar())
        }
        return sb.toString().trim()
    }
}
