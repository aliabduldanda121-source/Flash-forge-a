package com.example

import com.example.model.FastbootErrorClassifier
import com.example.model.FlashSessionProgress
import com.example.model.FlashStage
import com.example.model.PartitionFlashTask
import com.example.model.PartitionTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastbootErrorClassifierTest {

    @Test
    fun classifyBootloaderLockedFailure() {
        val info = FastbootErrorClassifier.classify(
            "Flashing is not allowed in Lock State",
            FlashStage.PARTITION_WRITE
        )
        assertEquals("FB_ERR_BOOTLOADER_LOCKED", info.code)
        assertTrue(info.remediation.contains("unlock", ignoreCase = true))
    }

    @Test
    fun classifyPartitionNotFoundFailure() {
        val info = FastbootErrorClassifier.classify(
            "No such partition boot_z",
            FlashStage.PARTITION_WRITE
        )
        assertEquals("FB_ERR_PARTITION_NOT_FOUND", info.code)
    }

    @Test
    fun classifyImageTooLargeFailure() {
        val info = FastbootErrorClassifier.classify(
            "Requested download size exceeds max-download-size",
            FlashStage.USB_HANDSHAKE
        )
        assertEquals("FB_ERR_IMAGE_TOO_LARGE", info.code)
    }

    @Test
    fun classifyInvalidSparseFailure() {
        val info = FastbootErrorClassifier.classify(
            "Invalid sparse file format at header magic",
            FlashStage.PARTITION_WRITE
        )
        assertEquals("FB_ERR_INVALID_SPARSE", info.code)
    }

    @Test
    fun classifyUsbTimeoutAndTransportFailures() {
        val timeoutInfo = FastbootErrorClassifier.classify(
            "USB read timeout waiting for Fastboot response.",
            FlashStage.PARTITION_WRITE
        )
        assertEquals("FB_ERR_USB_TIMEOUT", timeoutInfo.code)

        val stallInfo = FastbootErrorClassifier.classify(
            "USB bulk data transfer stalled at 1024 / 8192 bytes.",
            FlashStage.STREAM_TRANSFER
        )
        assertEquals("FB_ERR_USB_TRANSPORT", stallInfo.code)
    }

    @Test
    fun classifyVerifiedBootAndNandroidBackupFailures() {
        val avbInfo = FastbootErrorClassifier.classify(
            "AVB rollback index check failed",
            FlashStage.PARTITION_WRITE
        )
        assertEquals("FB_ERR_VERIFIED_BOOT", avbInfo.code)

        val backupInfo = FastbootErrorClassifier.classify(
            "dd permission denied on block device",
            FlashStage.NANDROID_BACKUP
        )
        assertEquals("NANDROID_BACKUP_ERR", backupInfo.code)
    }

    @Test
    fun sessionProgressComputesOverallAndActiveIndices() {
        val session = FlashSessionProgress(
            sessionTitle = "USB Rescue",
            transportLabel = "USB OTG FASTBOOT",
            tasks = listOf(
                PartitionFlashTask(
                    id = "1",
                    partitionName = "boot_a",
                    sourceFileName = "boot.img",
                    totalBytes = 1000L,
                    progressFraction = 1f,
                    currentStage = FlashStage.VERIFIED_COMPLETE,
                    status = PartitionTaskStatus.SUCCEEDED
                ),
                PartitionFlashTask(
                    id = "2",
                    partitionName = "dtbo_a",
                    sourceFileName = "dtbo.img",
                    totalBytes = 1000L,
                    progressFraction = 0.5f,
                    currentStage = FlashStage.STREAM_TRANSFER,
                    status = PartitionTaskStatus.ACTIVE
                ),
                PartitionFlashTask(
                    id = "3",
                    partitionName = "vbmeta_a",
                    sourceFileName = "vbmeta.img",
                    totalBytes = 1000L,
                    progressFraction = 0f,
                    currentStage = FlashStage.PRE_FLIGHT_GATE,
                    status = PartitionTaskStatus.PENDING
                )
            )
        )

        assertEquals(1, session.activeTaskIndex)
        assertEquals(1, session.completedCount)
        assertEquals(0, session.failedCount)
        assertEquals(0.5f, session.overallProgress, 0.001f)
    }
}
