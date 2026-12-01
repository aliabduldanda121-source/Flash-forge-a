package com.example.engine

import android.content.Context
import android.net.Uri
import com.example.data.local.NandroidBackupEntity
import com.example.model.LocalDeviceTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RootFlashEngine {

    data class ShellExecutionResult(
        val success: Boolean,
        val exitCode: Int,
        val output: String
    )

    data class NandroidBackupResult(
        val success: Boolean,
        val entity: NandroidBackupEntity? = null,
        val errorMessage: String? = null
    )

    data class BackupVerificationResult(
        val valid: Boolean,
        val verifiedCount: Int,
        val totalExpectedCount: Int,
        val details: List<String>
    )

    suspend fun verifySuAccess(suPath: String): ShellExecutionResult = withContext(Dispatchers.IO) {
        runSuCommand(suPath, "id")
    }

    /**
     * Automatically dumps critical boot/firmware partitions via su + dd before flashing,
     * computes SHA-256 digests for every backed-up .img file, and saves a verifiable snapshot.
     */
    suspend fun createPreFlashNandroidBackup(
        context: Context,
        telemetry: LocalDeviceTelemetry,
        partitionsToBackup: List<String>,
        onProgress: (Float, String) -> Unit,
        onLog: (String) -> Unit
    ): NandroidBackupResult = withContext(Dispatchers.IO) {
        val suPath = telemetry.rootBinaryPath
            ?: return@withContext NandroidBackupResult(
                success = false,
                errorMessage = "Root binary (su) not found. Root access is required to dump local block partitions."
            )

        val suCheck = runSuCommand(suPath, "id")
        if (!suCheck.success || !suCheck.output.contains("uid=0")) {
            return@withContext NandroidBackupResult(
                success = false,
                errorMessage = "Root permission denied or unavailable: ${suCheck.output}"
            )
        }

        val slotSuffix = if (telemetry.isAbUpdateSupported && telemetry.activeSlot.startsWith("_")) {
            telemetry.activeSlot
        } else {
            ""
        }

        val resolvedTargets = resolveBlockDevicePaths(suPath, partitionsToBackup, slotSuffix)
        if (resolvedTargets.isEmpty()) {
            return@withContext NandroidBackupResult(
                success = false,
                errorMessage = "No readable block partition nodes resolved under /dev/block/*/by-name."
            )
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val backupName = "nandroid_${telemetry.deviceCodename}_$stamp"
        val baseDir = File(context.getExternalFilesDir("nandroid_backups"), backupName)
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            return@withContext NandroidBackupResult(
                success = false,
                errorMessage = "Unable to create Nandroid backup directory: ${baseDir.absolutePath}"
            )
        }

        val shaManifestEntries = mutableListOf<String>()
        val backedUpNames = mutableListOf<String>()
        var totalBytes = 0L

        resolvedTargets.forEachIndexed { index, (partName, blockPath) ->
            onProgress(
                index.toFloat() / resolvedTargets.size.toFloat(),
                "Backing up $partName..."
            )
            val outFile = File(baseDir, "$partName.img")
            onLog("dd if=$blockPath of=${outFile.absolutePath} bs=4096")
            val ddRes = runSuCommand(
                suPath,
                "dd if=\"$blockPath\" of=\"${outFile.absolutePath}\" bs=4096 && chmod 644 \"${outFile.absolutePath}\""
            )
            if (!ddRes.success || !outFile.exists() || outFile.length() == 0L) {
                return@withContext NandroidBackupResult(
                    success = false,
                    errorMessage = "Backup failed on partition '$partName': ${ddRes.output}"
                )
            }
            val sha = computeFileSha256(outFile)
            shaManifestEntries += "$partName=$sha"
            backedUpNames += partName
            totalBytes += outFile.length()
            onLog("Verified $partName.img (${outFile.length()} bytes) sha256=${sha.take(16)}...")
        }

        onProgress(1f, "Nandroid snapshot verified")

        val entity = NandroidBackupEntity(
            backupName = backupName,
            createdAtMillis = System.currentTimeMillis(),
            deviceModel = telemetry.modelNumber,
            deviceCodename = telemetry.deviceCodename,
            androidVersion = telemetry.androidRelease,
            activeSlot = telemetry.activeSlot,
            backupMode = "LOCAL_ROOT_DD",
            storagePath = baseDir.absolutePath,
            partitionsCsv = backedUpNames.joinToString(","),
            totalSizeBytes = totalBytes,
            sha256Manifest = shaManifestEntries.joinToString(";"),
            isVerified = true
        )

        NandroidBackupResult(success = true, entity = entity)
    }

    /**
     * Verifies all backed up partition images against their saved SHA-256 manifest.
     */
    suspend fun verifyBackupIntegrity(backup: NandroidBackupEntity): BackupVerificationResult =
        withContext(Dispatchers.IO) {
            if (backup.backupMode == "RECOVERY_TWRP_ORS") {
                val scriptFile = File(backup.storagePath)
                val exists = scriptFile.exists()
                return@withContext BackupVerificationResult(
                    valid = exists,
                    verifiedCount = if (exists) 1 else 0,
                    totalExpectedCount = 1,
                    details = listOf(
                        if (exists) "OpenRecoveryScript present at ${backup.storagePath}"
                        else "Recovery script/folder not accessible from Android sandbox (${backup.storagePath}); restore from custom recovery."
                    )
                )
            }

            val dir = File(backup.storagePath)
            val expectedMap = backup.checksumMap
            if (!dir.exists() || !dir.isDirectory || expectedMap.isEmpty()) {
                return@withContext BackupVerificationResult(
                    valid = false,
                    verifiedCount = 0,
                    totalExpectedCount = expectedMap.size,
                    details = listOf("Backup directory missing: ${backup.storagePath}")
                )
            }

            var verifiedCount = 0
            val details = mutableListOf<String>()
            expectedMap.forEach { (partName, expectedSha) ->
                val imgFile = File(dir, "$partName.img")
                if (!imgFile.exists()) {
                    details += "$partName.img: MISSING"
                } else {
                    val actualSha = computeFileSha256(imgFile)
                    if (actualSha.equals(expectedSha, ignoreCase = true)) {
                        verifiedCount++
                        details += "$partName.img: SHA-256 OK (${imgFile.length()} bytes)"
                    } else {
                        details += "$partName.img: CHECKSUM MISMATCH"
                    }
                }
            }

            BackupVerificationResult(
                valid = verifiedCount == expectedMap.size && expectedMap.isNotEmpty(),
                verifiedCount = verifiedCount,
                totalExpectedCount = expectedMap.size,
                details = details
            )
        }

    /**
     * Restores a saved Nandroid snapshot back to local block partitions via su + dd.
     */
    suspend fun restoreNandroidBackupLocal(
        telemetry: LocalDeviceTelemetry,
        backup: NandroidBackupEntity,
        onProgress: (Float, String) -> Unit,
        onLog: (String) -> Unit
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val suPath = telemetry.rootBinaryPath
            ?: return@withContext ShellExecutionResult(false, -1, "Root binary (su) not available.")

        val verification = verifyBackupIntegrity(backup)
        if (!verification.valid) {
            return@withContext ShellExecutionResult(
                false,
                -1,
                "Restore aborted: Nandroid integrity check failed.\n" + verification.details.joinToString("\n")
            )
        }

        val dir = File(backup.storagePath)
        val partitions = backup.partitionList
        val resolvedTargets = resolveBlockDevicePaths(suPath, partitions, slotSuffix = "")
        if (resolvedTargets.isEmpty()) {
            return@withContext ShellExecutionResult(
                false,
                -1,
                "Could not resolve target block nodes for ${backup.partitionsCsv}."
            )
        }

        resolvedTargets.forEachIndexed { index, (partName, blockPath) ->
            val imgFile = File(dir, "$partName.img")
            onProgress(index.toFloat() / resolvedTargets.size.toFloat(), "Restoring $partName...")
            onLog("Restoring $partName.img -> $blockPath")
            val res = runSuCommand(
                suPath,
                "dd if=\"${imgFile.absolutePath}\" of=\"$blockPath\" bs=4096 && sync"
            )
            if (!res.success) {
                return@withContext ShellExecutionResult(
                    false,
                    res.exitCode,
                    "Failed restoring $partName: ${res.output}"
                )
            }
        }
        onProgress(1f, "Restoration complete")
        ShellExecutionResult(
            true,
            0,
            "Successfully restored ${resolvedTargets.size} partition(s) from ${backup.backupName}. Reboot to apply."
        )
    }

    /**
     * Stages a SAF URI image into app cache, verifies it is non-empty, flashes via su + dd, and cleans up.
     */
    suspend fun flashUriToLocalPartition(
        context: Context,
        suPath: String,
        uri: Uri,
        partitionName: String,
        onLog: (String) -> Unit
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val blockPath = resolveSingleBlockPath(suPath, partitionName)
            ?: return@withContext ShellExecutionResult(
                false,
                -1,
                "Partition '$partitionName' not found under /dev/block/*/by-name."
            )

        val stagedFile = File(context.cacheDir, "staged_${partitionName}.img")
        try {
            onLog("Staging image to ${stagedFile.name}...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedFile).use { output ->
                    input.copyTo(output, 65536)
                }
            } ?: return@withContext ShellExecutionResult(false, -1, "Unable to read source URI.")

            if (stagedFile.length() <= 0L) {
                return@withContext ShellExecutionResult(false, -1, "Staged image is empty.")
            }

            onLog("Flashing ${stagedFile.length()} bytes -> $blockPath")
            runSuCommand(suPath, "dd if=\"${stagedFile.absolutePath}\" of=\"$blockPath\" bs=4096 && sync")
        } finally {
            runCatching { stagedFile.delete() }
        }
    }

    /**
     * Writes an OpenRecoveryScript to /cache/recovery/openrecoveryscript for TWRP / OrangeFox
     * so recovery creates a full Nandroid backup (SDBO) before flashing a ROM ZIP.
     */
    suspend fun writeTwrpAutoBackupAndFlashScript(
        suPath: String,
        backupName: String,
        romZipPathOnDevice: String?
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val scriptLines = buildList {
            add("backup SDBO $backupName")
            if (!romZipPathOnDevice.isNullOrBlank()) {
                add("install $romZipPathOnDevice")
                add("wipe cache")
            }
        }.joinToString("\n")
        val cmd = "mkdir -p /cache/recovery && printf '%s\\n' \"$scriptLines\" > /cache/recovery/openrecoveryscript"
        runSuCommand(suPath, cmd)
    }

    suspend fun writeTwrpRestoreScript(
        suPath: String,
        backupName: String
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val cmd = "mkdir -p /cache/recovery && printf 'restore %s\\n' \"$backupName\" > /cache/recovery/openrecoveryscript"
        runSuCommand(suPath, cmd)
    }

    private fun resolveBlockDevicePaths(
        suPath: String,
        partitions: List<String>,
        slotSuffix: String
    ): List<Pair<String, String>> {
        val resolved = mutableListOf<Pair<String, String>>()
        partitions.forEach { baseName ->
            val candidateNames = if (slotSuffix.isNotBlank() && !baseName.endsWith("_a") && !baseName.endsWith("_b")) {
                listOf("$baseName$slotSuffix", baseName)
            } else {
                listOf(baseName)
            }
            for (name in candidateNames) {
                val path = resolveSingleBlockPath(suPath, name)
                if (path != null) {
                    resolved += name to path
                    break
                }
            }
        }
        return resolved
    }

    private fun resolveSingleBlockPath(suPath: String, partitionName: String): String? {
        val checkCmd = """
            for d in /dev/block/bootdevice/by-name /dev/block/by-name /dev/block/platform/soc/by-name; do
              if [ -e "${'$'}d/$partitionName" ]; then echo "${'$'}d/$partitionName"; exit 0; fi
            done
        """.trimIndent()
        val res = runSuCommand(suPath, checkCmd)
        val out = res.output.lines().firstOrNull { it.startsWith("/dev/block/") }?.trim()
        return out?.takeIf { it.isNotBlank() }
    }

    private fun runSuCommand(suPath: String, command: String): ShellExecutionResult {
        return try {
            val process = ProcessBuilder(suPath, "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            val exitCode = process.waitFor()
            ShellExecutionResult(success = exitCode == 0, exitCode = exitCode, output = output)
        } catch (e: Exception) {
            ShellExecutionResult(success = false, exitCode = -1, output = e.message ?: "Shell error")
        }
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), 65536).use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
