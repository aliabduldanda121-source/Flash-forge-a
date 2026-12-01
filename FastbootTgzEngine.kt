package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.model.FastbootBundlePlan
import com.example.model.FastbootPlanStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

object FastbootTgzEngine {

    private const val TAR_BLOCK_SIZE = 512
    private const val IO_BUFFER_SIZE = 65536
    private val NON_CRITICAL_SKIP_DIRS = setOf("__MACOSX", ".git")

    data class TgzInspectionSummary(
        val totalEntries: Int,
        val imageFiles: List<String>,
        val scriptFiles: List<String>,
        val sampleEntries: List<String>,
        val metadata: Map<String, String>,
        val targets: Set<String>,
        val previewPlan: FastbootBundlePlan
    )

    data class TarParsedEntry(
        val path: String,
        val size: Long,
        val typeFlag: Byte
    )

    fun isGzipStream(header: ByteArray, fileName: String): Boolean {
        val gzipMagic = header.size >= 2 &&
            (header[0].toInt() and 0xFF) == 0x1F &&
            (header[1].toInt() and 0xFF) == 0x8B
        return gzipMagic ||
            fileName.endsWith(".tgz", ignoreCase = true) ||
            fileName.endsWith(".tar.gz", ignoreCase = true)
    }

    fun isTarStream(header: ByteArray, fileName: String): Boolean {
        val hasUstar = header.size >= 262 &&
            String(header, 257, 5, Charsets.US_ASCII) == "ustar"
        return hasUstar || fileName.endsWith(".tar", ignoreCase = true)
    }

    fun getExtractionWorkspaceRoot(context: Context): File {
        val dir = context.getExternalFilesDir("extracted_fastboot")
            ?: File(context.filesDir, "extracted_fastboot")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Streams a .tgz/.tar.gz/.tar archive to inspect its entries, flashing scripts, and partition images
     * without extracting multi-gigabyte .img files into memory or disk.
     */
    fun inspectTarStream(
        rawStream: InputStream,
        isGzip: Boolean,
        sourceLabel: String
    ): TgzInspectionSummary {
        val buffered = BufferedInputStream(rawStream, IO_BUFFER_SIZE)
        val tarStream: InputStream = if (isGzip) GZIPInputStream(buffered, IO_BUFFER_SIZE) else buffered

        var totalEntries = 0
        val imageMap = linkedMapOf<String, Long>() // relativePath -> size
        val scriptContents = linkedMapOf<String, String>()
        val sampleEntries = mutableListOf<String>()
        val metadata = linkedMapOf<String, String>()
        val targets = linkedSetOf<String>()

        tarStream.use { stream ->
            iterateTarEntries(stream) { entry, payloadReader ->
                if (entry.typeFlag == '0'.code.toByte() || entry.typeFlag == 0.toByte()) {
                    val cleanPath = sanitizeRelativePath(entry.path) ?: return@iterateTarEntries false
                    totalEntries++
                    if (sampleEntries.size < 30) sampleEntries += cleanPath

                    val lower = cleanPath.lowercase()
                    when {
                        lower.endsWith(".img") || lower.endsWith(".mbn") || lower.endsWith(".bin") || lower.endsWith(".elf") -> {
                            imageMap[cleanPath] = entry.size
                        }
                        (lower.endsWith(".sh") || lower.endsWith(".bat") || lower.endsWith("android-info.txt")) &&
                            entry.size in 1L..(512L * 1024L) -> {
                            val text = readBytesBounded(payloadReader, entry.size).toString(Charsets.UTF_8)
                            scriptContents[cleanPath] = text
                            return@iterateTarEntries true // already consumed
                        }
                    }
                }
                false // caller skips remaining payload
            }
        }

        val plan = buildPlanFromScriptsAndImages(
            sourceLabel = sourceLabel,
            extractedRootDir = "",
            scriptContents = scriptContents,
            availableImages = imageMap.map { (rel, sz) ->
                IndexedImage(rel, rel.substringAfterLast('/'), sz, null)
            },
            isExtractedOnDisk = false
        )

        plan.targetCodename?.let { targets += it }
        plan.scriptName?.let { metadata["flash_script"] = it }
        metadata["images_detected"] = "${imageMap.size}"
        metadata["flash_steps"] = "${plan.steps.size}"

        return TgzInspectionSummary(
            totalEntries = totalEntries,
            imageFiles = imageMap.keys.map { it.substringAfterLast('/') },
            scriptFiles = scriptContents.keys.toList(),
            sampleEntries = sampleEntries,
            metadata = metadata,
            targets = targets,
            previewPlan = plan
        )
    }

    /**
     * Extracts a .tgz / .tar.gz / .tar archive safely to [destDir] with canonical path-traversal guards
     * and returns the executable [FastbootBundlePlan].
     */
    suspend fun extractArchiveUri(
        context: Context,
        uri: Uri,
        fileName: String,
        onProgress: (Float, String) -> Unit
    ): FastbootBundlePlan = withContext(Dispatchers.IO) {
        val workspaceRoot = getExtractionWorkspaceRoot(context)
        val folderSlug = fileName
            .replace(Regex("\\.(tar\\.gz|tgz|tar)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(64)
            .ifBlank { "fastboot_${System.currentTimeMillis()}" }
        val destDir = File(workspaceRoot, folderSlug)
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()

        val headBuf = ByteArray(512)
        val headCount = context.contentResolver.openInputStream(uri)?.use { it.read(headBuf) } ?: 0
        val head = headBuf.copyOf(headCount.coerceAtLeast(0))
        val isGzip = isGzipStream(head, fileName)

        context.contentResolver.openInputStream(uri)?.use { raw ->
            extractArchiveStream(
                rawStream = raw,
                isGzip = isGzip,
                destDir = destDir,
                sourceLabel = fileName,
                onProgress = onProgress
            )
        } ?: error("Unable to open firmware archive for extraction.")
    }

    suspend fun extractArchiveStream(
        rawStream: InputStream,
        isGzip: Boolean,
        destDir: File,
        sourceLabel: String,
        onProgress: (Float, String) -> Unit
    ): FastbootBundlePlan = withContext(Dispatchers.IO) {
        if (!destDir.exists()) destDir.mkdirs()
        val destCanonical = destDir.canonicalPath
        val buffered = BufferedInputStream(rawStream, IO_BUFFER_SIZE)
        val tarStream: InputStream = if (isGzip) GZIPInputStream(buffered, IO_BUFFER_SIZE) else buffered

        var filesExtracted = 0
        val buffer = ByteArray(IO_BUFFER_SIZE)

        tarStream.use { stream ->
            iterateTarEntries(stream) { entry, payloadReader ->
                coroutineContext.ensureActive()
                val cleanRel = sanitizeRelativePath(entry.path) ?: return@iterateTarEntries false
                val targetFile = File(destDir, cleanRel)
                val targetCanonical = targetFile.canonicalPath
                if (targetCanonical != destCanonical && !targetCanonical.startsWith(destCanonical + File.separator)) {
                    throw SecurityException("Blocked unsafe TAR path traversal entry: ${entry.path}")
                }

                if (entry.typeFlag == '5'.code.toByte()) {
                    targetFile.mkdirs()
                    return@iterateTarEntries false
                }

                if (entry.typeFlag == '0'.code.toByte() || entry.typeFlag == 0.toByte()) {
                    targetFile.parentFile?.mkdirs()
                    filesExtracted++
                    onProgress(
                        ((filesExtracted % 20) / 20f).coerceIn(0.05f, 0.92f),
                        "Extracting $cleanRel"
                    )
                    FileOutputStream(targetFile).use { out ->
                        var remaining = entry.size
                        while (remaining > 0L) {
                            coroutineContext.ensureActive()
                            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                            val read = payloadReader.read(buffer, 0, toRead)
                            if (read <= 0) throw EOFException("Unexpected EOF while extracting $cleanRel")
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                    return@iterateTarEntries true
                }
                false
            }
        }

        onProgress(0.96f, "Indexing extracted Fastboot partitions...")
        val plan = buildFlashPlanFromDirectory(destDir, sourceLabel)
        onProgress(1f, "Extracted ${plan.steps.size} partition image(s)")
        plan
    }

    /**
     * Stages an already-extracted .tgz firmware folder selected by the user via OpenDocumentTree
     * into FlashForge's fastboot workspace and builds an executable [FastbootBundlePlan].
     */
    suspend fun stageExtractedTreeUri(
        context: Context,
        treeUri: Uri,
        onProgress: (Float, String) -> Unit
    ): Pair<File, FastbootBundlePlan> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rawFolderName = rootDocId.substringAfterLast(':').substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(64)
            .ifBlank { "extracted_${System.currentTimeMillis()}" }

        val workspaceRoot = getExtractionWorkspaceRoot(context)
        val destDir = File(workspaceRoot, rawFolderName)
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()

        val collected = mutableListOf<Pair<String, Uri>>() // relativePath -> docUri
        fun walk(docId: String, prefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: ""
                    if (name in NON_CRITICAL_SKIP_DIRS) continue
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(childId, rel)
                    } else {
                        val lower = name.lowercase()
                        if (lower.endsWith(".img") ||
                            lower.endsWith(".sh") ||
                            lower.endsWith(".bat") ||
                            lower.endsWith(".txt") ||
                            lower.endsWith(".mbn") ||
                            lower.endsWith(".bin") ||
                            lower.endsWith(".elf")
                        ) {
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            collected += rel to fileUri
                        }
                    }
                }
            }
        }

        walk(rootDocId, "")
        if (collected.isEmpty()) {
            error("No Fastboot firmware images (.img) or scripts (.sh/.bat) found in selected folder.")
        }

        val buffer = ByteArray(IO_BUFFER_SIZE)
        val destCanonical = destDir.canonicalPath
        collected.forEachIndexed { idx, (rel, docUri) ->
            coroutineContext.ensureActive()
            val cleanRel = sanitizeRelativePath(rel) ?: return@forEachIndexed
            val outFile = File(destDir, cleanRel)
            val canon = outFile.canonicalPath
            if (!canon.startsWith(destCanonical + File.separator)) return@forEachIndexed
            outFile.parentFile?.mkdirs()

            onProgress(
                ((idx + 1).toFloat() / collected.size.toFloat()).coerceIn(0.05f, 0.95f),
                "Staging $cleanRel (${idx + 1}/${collected.size})"
            )
            resolver.openInputStream(docUri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val r = input.read(buffer)
                        if (r <= 0) break
                        output.write(buffer, 0, r)
                    }
                }
            }
        }

        val plan = buildFlashPlanFromDirectory(destDir, rawFolderName)
        onProgress(1f, "Ready (${plan.steps.size} Fastboot partition steps)")
        destDir to plan
    }

    /**
     * Scans an extracted firmware directory on disk (either freshly extracted from .tgz
     * or imported from user storage) and produces an ordered [FastbootBundlePlan].
     */
    fun buildFlashPlanFromDirectory(
        rootDir: File,
        sourceLabel: String = rootDir.name
    ): FastbootBundlePlan {
        // Handle single top-level wrapper folder inside .tgz (common in Xiaomi TGZ archives: venus_global_images_.../images/boot.img)
        val effectiveRoot = unwrapSingleTopDirectory(rootDir)

        val scriptContents = linkedMapOf<String, String>()
        val images = mutableListOf<IndexedImage>()

        effectiveRoot.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val rel = file.relativeTo(effectiveRoot).invariantSeparatorsPath
                val lower = rel.lowercase()
                when {
                    lower.endsWith(".img") || lower.endsWith(".mbn") || lower.endsWith(".bin") || lower.endsWith(".elf") -> {
                        images += IndexedImage(
                            relativePath = rel,
                            fileName = file.name,
                            sizeBytes = file.length(),
                            absolutePath = file.absolutePath
                        )
                    }
                    (lower.endsWith(".sh") || lower.endsWith(".bat") || lower.endsWith("android-info.txt")) &&
                        file.length() <= 512L * 1024L -> {
                        scriptContents[rel] = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                    }
                }
            }

        return buildPlanFromScriptsAndImages(
            sourceLabel = sourceLabel,
            extractedRootDir = effectiveRoot.absolutePath,
            scriptContents = scriptContents,
            availableImages = images,
            isExtractedOnDisk = true
        )
    }

    fun computeDirectoryManifestSha256(plan: FastbootBundlePlan): String {
        val digest = MessageDigest.getInstance("SHA-256")
        plan.steps.sortedBy { it.partitionName }.forEach { step ->
            digest.update("${step.partitionName}:${step.imageFileName}:${step.sizeBytes}\n".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun unwrapSingleTopDirectory(rootDir: File): File {
        var current = rootDir
        repeat(2) {
            val children = current.listFiles()?.filter { it.name !in NON_CRITICAL_SKIP_DIRS } ?: return current
            if (children.size == 1 && children[0].isDirectory && children[0].name != "images") {
                current = children[0]
            } else {
                return current
            }
        }
        return current
    }

    private data class IndexedImage(
        val relativePath: String,
        val fileName: String,
        val sizeBytes: Long,
        val absolutePath: String?
    )

    private fun buildPlanFromScriptsAndImages(
        sourceLabel: String,
        extractedRootDir: String,
        scriptContents: Map<String, String>,
        availableImages: List<IndexedImage>,
        isExtractedOnDisk: Boolean
    ): FastbootBundlePlan {
        // Choose safest/best flash script: prefer flash_all_except_storage.sh -> flash_all_except_data_storage.sh -> flash_all.sh -> flash-all.sh -> .bat
        val scriptPriority = listOf(
            "flash_all_except_storage.sh",
            "flash_all_except_data_storage.sh",
            "flash_all.sh",
            "flash-all.sh",
            "flash_all_except_storage.bat",
            "flash_all.bat"
        )
        val chosenEntry = scriptPriority.firstNotNullOfOrNull { targetName ->
            scriptContents.entries.firstOrNull {
                it.key.substringAfterLast('/').equals(targetName, ignoreCase = true)
            }
        } ?: scriptContents.entries.firstOrNull {
            val n = it.key.substringAfterLast('/').lowercase()
            n.startsWith("flash") && (n.endsWith(".sh") || n.endsWith(".bat"))
        }

        val detectedCodename = detectCodenameFromTexts(scriptContents.values)
        val skippedUnsafe = mutableListOf<String>()
        val steps = mutableListOf<FastbootPlanStep>()

        if (chosenEntry != null) {
            val parsed = parseFastbootScript(
                scriptText = chosenEntry.value,
                availableImages = availableImages
            )
            steps += parsed.steps
            skippedUnsafe += parsed.skippedUnsafeCommands
        }

        // Fallback: if script produced no image steps, infer partition plan directly from extracted .img files
        if (steps.isEmpty()) {
            val priorityOrder = listOf(
                "xbl", "abl", "tz", "aop", "hyp", "devcfg", "modem", "dsp", "bluetooth",
                "boot", "init_boot", "vendor_boot", "dtbo", "recovery", "vbmeta", "vbmeta_system", "super"
            )
            val sortedImages = availableImages
                .filter { it.fileName.endsWith(".img", ignoreCase = true) }
                .sortedWith(
                    compareBy<IndexedImage> { img ->
                        val base = img.fileName.substringBeforeLast('.').lowercase()
                        val idx = priorityOrder.indexOf(base)
                        if (idx >= 0) idx else priorityOrder.size
                    }.thenBy { it.fileName }
                )

            sortedImages.forEach { img ->
                val base = img.fileName.substringBeforeLast('.')
                    .lowercase()
                    .replace(Regex("_sparsechunk\\d+$"), "")
                if (base != "userdata") {
                    steps += FastbootPlanStep(
                        partitionName = base,
                        imageRelativePath = img.relativePath,
                        imageFileName = img.fileName,
                        sizeBytes = img.sizeBytes,
                        resolvedLocalPath = img.absolutePath
                    )
                }
            }
        }

        return FastbootBundlePlan(
            sourceLabel = sourceLabel,
            extractedRootDir = extractedRootDir,
            scriptName = chosenEntry?.key?.substringAfterLast('/'),
            targetCodename = detectedCodename,
            steps = steps,
            skippedUnsafeCommands = skippedUnsafe,
            isExtractedOnDisk = isExtractedOnDisk
        )
    }

    private data class ScriptParseResult(
        val steps: List<FastbootPlanStep>,
        val skippedUnsafeCommands: List<String>
    )

    private fun parseFastbootScript(
        scriptText: String,
        availableImages: List<IndexedImage>
    ): ScriptParseResult {
        val steps = mutableListOf<FastbootPlanStep>()
        val skipped = mutableListOf<String>()
        val imageByName = availableImages.associateBy { it.fileName.lowercase() }
        val imageByRelSuffix = availableImages

        val flashRegex = Regex("""fastboot\b.*?\bflash\s+([A-Za-z0-9_]+)\s+([^\s|;&]+)""")

        scriptText.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("REM ", ignoreCase = true) || line.startsWith("::")) {
                return@forEach
            }
            val lower = line.lowercase()
            if ("oem lock" in lower || "flashing lock" in lower) {
                skipped += line
                return@forEach
            }

            val m = flashRegex.find(line) ?: return@forEach
            var partition = m.groupValues[1].trim()
            // Xiaomi scripts sometimes write "flash boot_ab images/boot.img" -> strip _ab for active slot handling or flash directly
            if (partition.endsWith("_ab", ignoreCase = true) && partition.length > 3) {
                partition = partition.dropLast(3)
            }
            val rawPathToken = m.groupValues[2]
                .trim('"', '\'')
                .replace("\\", "/")
                .replace("`dirname $0`/", "")
                .replace("\${0%/*}/", "")
                .replace("%~dp0", "")
                .trimStart('.', '/')

            val imgFileName = rawPathToken.substringAfterLast('/')
            val matchedImg = imageByRelSuffix.firstOrNull {
                it.relativePath.equals(rawPathToken, ignoreCase = true) ||
                    it.relativePath.endsWith("/$rawPathToken", ignoreCase = true)
            } ?: imageByName[imgFileName.lowercase()]

            if (matchedImg != null) {
                steps += FastbootPlanStep(
                    partitionName = partition,
                    imageRelativePath = matchedImg.relativePath,
                    imageFileName = matchedImg.fileName,
                    sizeBytes = matchedImg.sizeBytes,
                    resolvedLocalPath = matchedImg.absolutePath
                )
            }
        }
        return ScriptParseResult(steps = steps, skippedUnsafeCommands = skipped)
    }

    private fun detectCodenameFromTexts(texts: Iterable<String>): String? {
        val productGrepRegex = Regex("""grep\s+[^"']*["']\^?product:\s*\*?([A-Za-z0-9_.-]+)""")
        val currentDevRegex = Regex("""(?:CURRENT_DEVICE|product|require board)\s*=\s*["']?([A-Za-z0-9_.-]+)""", RegexOption.IGNORE_CASE)
        for (text in texts) {
            productGrepRegex.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { return it }
            currentDevRegex.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun iterateTarEntries(
        stream: InputStream,
        onEntry: (TarParsedEntry, InputStream) -> Boolean
    ) {
        val header = ByteArray(TAR_BLOCK_SIZE)
        var nextLongName: String? = null
        var paxPathOverride: String? = null
        var paxSizeOverride: Long? = null

        while (true) {
            val readCount = readFully(stream, header, TAR_BLOCK_SIZE)
            if (readCount == 0) break
            if (readCount < TAR_BLOCK_SIZE) break
            if (header.all { it == 0.toByte() }) {
                // Consume trailing zero block if present
                break
            }

            verifyTarHeaderChecksum(header)

            val typeFlag = header[156]
            val rawName = readTarAscii(header, 0, 100)
            val prefix = readTarAscii(header, 345, 155)
            val ustarName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            val rawSize = parseTarSize(header)

            when (typeFlag) {
                'L'.code.toByte() -> {
                    val bytes = readBytesExact(stream, rawSize)
                    skipTarPadding(stream, rawSize)
                    nextLongName = bytes.toString(Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                }
                'x'.code.toByte() -> {
                    val bytes = readBytesExact(stream, rawSize)
                    skipTarPadding(stream, rawSize)
                    val pax = parsePaxHeaders(bytes.toString(Charsets.UTF_8))
                    paxPathOverride = pax["path"]
                    paxSizeOverride = pax["size"]?.toLongOrNull()
                }
                'g'.code.toByte() -> {
                    skipFully(stream, rawSize)
                    skipTarPadding(stream, rawSize)
                }
                else -> {
                    val resolvedName = paxPathOverride ?: nextLongName ?: ustarName
                    val resolvedSize = paxSizeOverride ?: rawSize
                    nextLongName = null
                    paxPathOverride = null
                    paxSizeOverride = null

                    val countingReader = BoundedInputStream(stream, resolvedSize)
                    val consumed = onEntry(
                        TarParsedEntry(
                            path = resolvedName,
                            size = resolvedSize,
                            typeFlag = typeFlag
                        ),
                        countingReader
                    )
                    if (!consumed || countingReader.remaining > 0L) {
                        skipFully(stream, countingReader.remaining)
                    }
                    skipTarPadding(stream, resolvedSize)
                }
            }
        }
    }

    private fun verifyTarHeaderChecksum(header: ByteArray) {
        val stored = readTarAscii(header, 148, 8).trim().toIntOrNull(8) ?: return
        var sum = 0
        for (i in 0 until TAR_BLOCK_SIZE) {
            val b = if (i in 148..155) ' '.code else (header[i].toInt() and 0xFF)
            sum += b
        }
        if (stored != sum) {
            throw IllegalStateException("Corrupted TAR header checksum (expected $stored, computed $sum).")
        }
    }

    private fun parseTarSize(header: ByteArray): Long {
        val first = header[124].toInt() and 0xFF
        if ((first and 0x80) != 0) {
            // GNU base-256 size for files >= 8 GiB
            var result = (first and 0x7F).toLong()
            for (i in 125..135) {
                result = (result shl 8) or (header[i].toInt() and 0xFF).toLong()
            }
            return result
        }
        val octal = readTarAscii(header, 124, 12).trim()
        return octal.toLongOrNull(8) ?: 0L
    }

    private fun parsePaxHeaders(text: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        text.lines().forEach { line ->
            val spaceIdx = line.indexOf(' ')
            if (spaceIdx > 0 && spaceIdx + 1 < line.length) {
                val kv = line.substring(spaceIdx + 1)
                val eq = kv.indexOf('=')
                if (eq > 0) {
                    map[kv.substring(0, eq)] = kv.substring(eq + 1)
                }
            }
        }
        return map
    }

    private fun readTarAscii(buf: ByteArray, offset: Int, len: Int): String {
        val end = minOf(buf.size, offset + len)
        var actualEnd = offset
        while (actualEnd < end && buf[actualEnd] != 0.toByte()) actualEnd++
        return String(buf, offset, actualEnd - offset, Charsets.UTF_8)
    }

    private fun sanitizeRelativePath(raw: String): String? {
        val normalized = raw.replace('\\', '/').trim().trimStart('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        if (segments.first() in NON_CRITICAL_SKIP_DIRS) return null
        return segments.joinToString("/")
    }

    private fun readFully(stream: InputStream, buf: ByteArray, len: Int): Int {
        var offset = 0
        while (offset < len) {
            val r = stream.read(buf, offset, len - offset)
            if (r < 0) return offset
            offset += r
        }
        return offset
    }

    private fun readBytesExact(stream: InputStream, size: Long): ByteArray {
        val capped = size.coerceAtMost(1024L * 1024L).toInt()
        val out = ByteArray(capped)
        readFully(stream, out, capped)
        if (size > capped) skipFully(stream, size - capped)
        return out
    }

    private fun readBytesBounded(stream: InputStream, size: Long, maxBytes: Int = 512 * 1024): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var left = minOf(size, maxBytes.toLong())
        while (left > 0L) {
            val r = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r <= 0) break
            baos.write(buf, 0, r)
            left -= r
        }
        return baos.toByteArray()
    }

    private fun skipTarPadding(stream: InputStream, entrySize: Long) {
        val rem = (entrySize % TAR_BLOCK_SIZE).toInt()
        if (rem != 0) {
            skipFully(stream, (TAR_BLOCK_SIZE - rem).toLong())
        }
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (r <= 0) break
                remaining -= r
            }
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val r = delegate.read(b, off, toRead)
            if (r > 0) remaining -= r
            return r
        }
    }
}
