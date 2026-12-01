package com.example.model

enum class FlashStage(val stepIndex: Int, val shortLabel: String, val description: String) {
    PRE_FLIGHT_GATE(0, "Gate", "Checking model, Android version, and signature"),
    NANDROID_BACKUP(1, "Backup", "Creating pre-flash Nandroid partition snapshot"),
    USB_HANDSHAKE(2, "Handshake", "Claiming interface & Fastboot DATA handshake"),
    STREAM_TRANSFER(3, "Transfer", "Streaming binary image blocks over transport"),
    PARTITION_WRITE(4, "Write", "Writing & syncing partition flash blocks"),
    VERIFIED_COMPLETE(5, "Done", "Partition write verified complete")
}

enum class PartitionTaskStatus {
    PENDING,
    ACTIVE,
    SUCCEEDED,
    FAILED
}

data class FastbootErrorInfo(
    val code: String,
    val rawMessage: String,
    val remediation: String
)

object FastbootErrorClassifier {

    fun classify(rawFailure: String, stage: FlashStage): FastbootErrorInfo {
        val msg = rawFailure.trim()
        val lower = msg.lowercase()
        return when {
            stage == FlashStage.NANDROID_BACKUP -> FastbootErrorInfo(
                code = "NANDROID_BACKUP_ERR",
                rawMessage = msg.ifBlank { "Pre-flash Nandroid backup failed." },
                remediation = "Pre-flash backup failed; flashing was aborted safely before modifying partitions."
            )
            "lock" in lower || "unlocked" in lower || "not allowed in lock" in lower -> FastbootErrorInfo(
                code = "FB_ERR_BOOTLOADER_LOCKED",
                rawMessage = msg,
                remediation = "Bootloader is locked. Enable OEM Unlocking and run 'fastboot flashing unlock' first."
            )
            "no such partition" in lower || "partition doesn't exist" in lower || "cannot find" in lower || "not found" in lower -> FastbootErrorInfo(
                code = "FB_ERR_PARTITION_NOT_FOUND",
                rawMessage = msg,
                remediation = "Target partition does not exist on this slot/device (check _a/_b suffix or fastbootd)."
            )
            "too large" in lower || "exceeds" in lower || ("size" in lower && "max" in lower) -> FastbootErrorInfo(
                code = "FB_ERR_IMAGE_TOO_LARGE",
                rawMessage = msg,
                remediation = "Image exceeds partition or max-download-size buffer. Verify target partition or sparse format."
            )
            "sparse" in lower || "invalid sparse" in lower -> FastbootErrorInfo(
                code = "FB_ERR_INVALID_SPARSE",
                rawMessage = msg,
                remediation = "Target expected a valid Android sparse image or fastbootd mode for dynamic super partition."
            )
            "permission" in lower -> FastbootErrorInfo(
                code = "FB_ERR_USB_PERMISSION",
                rawMessage = msg,
                remediation = "USB Host permission is missing or revoked. Re-authorize the OTG device on the Target tab."
            )
            "timeout" in lower || "timed out" in lower -> FastbootErrorInfo(
                code = "FB_ERR_USB_TIMEOUT",
                rawMessage = msg,
                remediation = "USB bulk transfer timed out. Check OTG cable seating and ensure device remains in Fastboot mode."
            )
            "stalled" in lower || "bulk" in lower || "interface" in lower -> FastbootErrorInfo(
                code = "FB_ERR_USB_TRANSPORT",
                rawMessage = msg,
                remediation = "USB bulk endpoint transfer failed. Reconnect OTG cable and re-scan USB devices."
            )
            "command" in lower && ("not supported" in lower || "unknown" in lower) -> FastbootErrorInfo(
                code = "FB_ERR_UNSUPPORTED_CMD",
                rawMessage = msg,
                remediation = "Bootloader rejected this Fastboot command; device may require fastbootd userspace mode."
            )
            "avb" in lower || "signature" in lower || "verify" in lower || "rollback" in lower -> FastbootErrorInfo(
                code = "FB_ERR_VERIFIED_BOOT",
                rawMessage = msg,
                remediation = "Anti-rollback or AVB verification rejected image on target bootloader."
            )
            else -> FastbootErrorInfo(
                code = "FB_ERR_COMMAND_FAIL",
                rawMessage = msg.ifBlank { "Fastboot returned FAIL with no detail." },
                remediation = "Inspect the Diagnostic & Protocol Log below for raw bootloader INFO/FAIL packets."
            )
        }
    }
}

data class PartitionFlashTask(
    val id: String,
    val partitionName: String,
    val sourceFileName: String,
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val progressFraction: Float = 0f,
    val throughputLabel: String = "",
    val currentStage: FlashStage = FlashStage.PRE_FLIGHT_GATE,
    val status: PartitionTaskStatus = PartitionTaskStatus.PENDING,
    val fastbootWireCode: String? = null,
    val errorInfo: FastbootErrorInfo? = null,
    val startedAtMillis: Long = System.currentTimeMillis(),
    val finishedAtMillis: Long? = null
)

data class FlashSessionProgress(
    val sessionTitle: String,
    val transportLabel: String,
    val tasks: List<PartitionFlashTask>,
    val isFinished: Boolean = false,
    val sessionSucceeded: Boolean = false,
    val startedAtMillis: Long = System.currentTimeMillis()
) {
    val activeTaskIndex: Int
        get() = tasks.indexOfFirst { it.status == PartitionTaskStatus.ACTIVE }
            .takeIf { it >= 0 }
            ?: tasks.indexOfLast { it.status == PartitionTaskStatus.FAILED }
                .takeIf { it >= 0 }
            ?: (tasks.size - 1).coerceAtLeast(0)

    val completedCount: Int
        get() = tasks.count { it.status == PartitionTaskStatus.SUCCEEDED }

    val failedCount: Int
        get() = tasks.count { it.status == PartitionTaskStatus.FAILED }

    val overallProgress: Float
        get() = if (tasks.isEmpty()) 0f
        else tasks.sumOf {
            when (it.status) {
                PartitionTaskStatus.SUCCEEDED -> 1.0
                PartitionTaskStatus.PENDING -> 0.0
                PartitionTaskStatus.ACTIVE, PartitionTaskStatus.FAILED -> it.progressFraction.toDouble()
            }
        }.toFloat() / tasks.size.toFloat()
}
