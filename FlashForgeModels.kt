package com.example.model

enum class TargetMode {
    USB_OTG_FASTBOOT,
    LOCAL_DEVICE
}

enum class PackageFormat(val label: String) {
    ANDROID_BOOT_IMAGE("Android Boot Image (ANDROID!)"),
    AB_PAYLOAD_BIN("A/B Update Payload (CrAU)"),
    SPARSE_IMAGE("Android Sparse Image"),
    AB_OTA_ZIP("A/B OTA ROM Package (ZIP)"),
    LEGACY_RECOVERY_ZIP("Recovery Flashable ROM (ZIP)"),
    ANYKERNEL_ZIP("AnyKernel / Kernel ZIP"),
    FASTBOOT_IMAGE_BUNDLE("Fastboot Image Bundle (ZIP)"),
    FASTBOOT_TGZ_ARCHIVE("Fastboot Firmware Archive (.tgz / .tar.gz)"),
    RAW_PARTITION_IMAGE("Raw Partition Image (.img)"),
    UNKNOWN_BINARY("Unknown Binary")
}

data class BootImageHeaderInfo(
    val headerVersion: Int,
    val kernelSize: Long,
    val ramdiskSize: Long,
    val secondOrVendorRamdiskSize: Long,
    val pageSize: Int,
    val osVersion: String?,
    val securityPatchLevel: String?,
    val boardName: String?,
    val cmdline: String?
)

data class PayloadHeaderInfo(
    val formatVersion: Long,
    val manifestSize: Long,
    val metadataSignatureSize: Int
)

data class SparseHeaderInfo(
    val majorVersion: Int,
    val minorVersion: Int,
    val blockSize: Long,
    val totalBlocks: Long,
    val totalChunks: Long,
    val expandedSizeBytes: Long
)

data class ZipPackageSummary(
    val totalEntries: Int,
    val hasPayloadBin: Boolean,
    val hasUpdaterScript: Boolean,
    val hasAnyKernelScript: Boolean,
    val imageFiles: List<String>,
    val sampleEntries: List<String>
)

data class FastbootPlanStep(
    val partitionName: String,
    val imageRelativePath: String,
    val imageFileName: String,
    val sizeBytes: Long,
    val resolvedLocalPath: String? = null
)

data class FastbootBundlePlan(
    val sourceLabel: String,
    val extractedRootDir: String,
    val scriptName: String?,
    val targetCodename: String?,
    val steps: List<FastbootPlanStep>,
    val skippedUnsafeCommands: List<String> = emptyList(),
    val isExtractedOnDisk: Boolean = true
)

data class RomPackageAnalysis(
    val uriString: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val md5: String,
    val format: PackageFormat,
    val bootImageHeader: BootImageHeaderInfo? = null,
    val payloadHeader: PayloadHeaderInfo? = null,
    val sparseHeader: SparseHeaderInfo? = null,
    val zipSummary: ZipPackageSummary? = null,
    val extractedMetadata: Map<String, String> = emptyMap(),
    val detectedTargetDevices: List<String> = emptyList(),
    val suggestedPartitions: List<String> = emptyList(),
    val fastbootBundlePlan: FastbootBundlePlan? = null,
    val signatureReport: com.example.engine.PackageSignatureReport? = null
)

data class LocalDeviceTelemetry(
    val manufacturer: String,
    val brand: String,
    val modelNumber: String,
    val deviceCodename: String,
    val board: String,
    val hardware: String,
    val supportedAbis: List<String>,
    val androidRelease: String,
    val sdkInt: Int,
    val securityPatch: String,
    val buildFingerprint: String,
    val bootloaderVersion: String,
    val isAbUpdateSupported: Boolean,
    val activeSlot: String,
    val isDynamicPartitions: Boolean,
    val isTrebleEnabled: Boolean,
    val vndkVersion: String,
    val verifiedBootState: String,
    val bootloaderLocked: Boolean?,
    val isUsbHostSupported: Boolean,
    val isRootAvailable: Boolean,
    val rootBinaryPath: String?,
    val availableBlockPartitions: List<String>,
    val freeStorageBytes: Long,
    val totalStorageBytes: Long,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false
)

data class UsbFastbootDeviceInfo(
    val deviceId: Int,
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val manufacturerName: String?,
    val productName: String?,
    val serialNumber: String?,
    val hasPermission: Boolean,
    val isFastbootInterface: Boolean,
    val interfaceSummary: String,
    val fastbootVars: Map<String, String> = emptyMap()
) {
    val resolvedCodename: String
        get() = fastbootVars["product"]?.takeIf { it.isNotBlank() }
            ?: productName?.takeIf { it.isNotBlank() }
            ?: "unknown"

    val resolvedModelNumber: String
        get() = fastbootVars["model"]?.takeIf { it.isNotBlank() }
            ?: fastbootVars["hw-revision"]?.takeIf { it.isNotBlank() }
            ?: fastbootVars["product"]?.takeIf { it.isNotBlank() }
            ?: productName?.takeIf { it.isNotBlank() }
            ?: String.format("USB-%04X:%04X", vendorId, productId)

    val resolvedBootloaderUnlocked: Boolean?
        get() = when (fastbootVars["unlocked"]?.lowercase()) {
            "yes", "true", "1" -> true
            "no", "false", "0" -> false
            else -> null
        }

    val maxDownloadSize: Long
        get() {
            val raw = fastbootVars["max-download-size"] ?: return 256L * 1024L * 1024L
            return raw.removePrefix("0x").toLongOrNull(16)
                ?: raw.toLongOrNull()
                ?: (256L * 1024L * 1024L)
        }
}

enum class LogLevel {
    INFO,
    SUCCESS,
    WARN,
    ERROR,
    PROTOCOL
}

data class ConsoleLogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
)

data class OemRunbook(
    val id: String,
    val oemName: String,
    val protocolName: String,
    val bootloaderKeyCombo: String,
    val recoveryKeyCombo: String,
    val unlockSteps: List<String>,
    val flashSteps: List<String>,
    val criticalWarnings: List<String>
)
