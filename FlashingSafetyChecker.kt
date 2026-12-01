package com.example.domain

import com.example.engine.SignatureVerificationStatus
import com.example.model.LocalDeviceTelemetry
import com.example.model.PackageFormat
import com.example.model.RomPackageAnalysis
import com.example.model.TargetMode
import com.example.model.UsbFastbootDeviceInfo

enum class SafetyStatus {
    SAFE,
    CAUTION,
    BLOCKED
}

data class SafetyCheckInput(
    val mode: TargetMode,
    val localDevice: LocalDeviceTelemetry?,
    val usbDevice: UsbFastbootDeviceInfo?,
    val eligibility: FlashingEligibilityResult?,
    val selectedPackage: RomPackageAnalysis?,
    val packageCompatibility: PackageCompatibilityReport?,
    val selectedPartition: String,
    val requireVerifiedSignature: Boolean,
    val isSignatureGateSatisfied: Boolean,
    val autoBackupBeforeFlash: Boolean
)

data class SafetyCheckItem(
    val id: String,
    val title: String,
    val state: CheckState,
    val summary: String,
    val detail: String
)

data class FlashingSafetyReport(
    val overallStatus: SafetyStatus,
    val canProceed: Boolean,
    val checks: List<SafetyCheckItem>,
    val passedCount: Int,
    val warningCount: Int,
    val blockingCount: Int,
    val headline: String
)

/**
 * Comprehensive pre-flash hardware, power, storage, bootloader, and package safety verifier.
 * Enforces hardware lock & authorization boundaries without bypassing bootloader or root security.
 */
object FlashingSafetyChecker {

    private const val CRITICAL_MIN_BATTERY_PCT = 20
    private const val RECOMMENDED_BATTERY_PCT = 35
    private const val MIN_HOST_FREE_BYTES = 200L * 1024L * 1024L
    private val SENSITIVE_LOW_LEVEL_PARTITIONS = setOf(
        "bootloader", "abl", "xbl", "sbl1", "tz", "rpm", "hyp", "modem", "radio", "fsg", "persist"
    )

    fun evaluate(input: SafetyCheckInput): FlashingSafetyReport {
        val checks = mutableListOf<SafetyCheckItem>()
        val local = input.localDevice
        val pkg = input.selectedPackage

        // 1. Power & Battery Safety
        val pct = local?.batteryPercent
        val charging = local?.isCharging == true
        checks += when {
            pct == null -> SafetyCheckItem(
                id = "battery",
                title = "Power & Battery Stability",
                state = CheckState.WARN,
                summary = "Battery telemetry unavailable",
                detail = "Keep host and target devices charged above 35% to avoid mid-flash brownouts."
            )
            pct < CRITICAL_MIN_BATTERY_PCT && !charging -> SafetyCheckItem(
                id = "battery",
                title = "Power & Battery Stability",
                state = CheckState.FAIL,
                summary = "$pct% (Critically Low)",
                detail = "Host battery is below $CRITICAL_MIN_BATTERY_PCT% and not charging. Connect a charger before flashing."
            )
            pct < RECOMMENDED_BATTERY_PCT && !charging -> SafetyCheckItem(
                id = "battery",
                title = "Power & Battery Stability",
                state = CheckState.WARN,
                summary = "$pct% (Recommended >= $RECOMMENDED_BATTERY_PCT%)",
                detail = "Battery is low; connect external power or ensure USB OTG Y-power delivery if possible."
            )
            else -> SafetyCheckItem(
                id = "battery",
                title = "Power & Battery Stability",
                state = CheckState.PASS,
                summary = "$pct%${if (charging) " (Charging)" else ""}",
                detail = "Power margin is sufficient for uninterrupted partition transfer."
            )
        }

        // 2. Storage Headroom for Staging / Nandroid Backup
        val freeBytes = local?.freeStorageBytes ?: 0L
        val requiredStagingBytes = ((pkg?.fileSizeBytes ?: 0L) * 1.25).toLong() + MIN_HOST_FREE_BYTES
        checks += when {
            local == null -> SafetyCheckItem(
                id = "storage",
                title = "Storage Headroom",
                state = CheckState.WARN,
                summary = "Pending device telemetry",
                detail = "Waiting for internal storage probe."
            )
            input.mode == TargetMode.LOCAL_DEVICE && freeBytes < requiredStagingBytes -> SafetyCheckItem(
                id = "storage",
                title = "Storage Headroom",
                state = CheckState.FAIL,
                summary = "Insufficient free space",
                detail = "Local staging and Nandroid snapshot require at least ${(requiredStagingBytes / (1024 * 1024))} MB free."
            )
            freeBytes < MIN_HOST_FREE_BYTES -> SafetyCheckItem(
                id = "storage",
                title = "Storage Headroom",
                state = CheckState.WARN,
                summary = "Low internal space (< 200 MB)",
                detail = "Free up internal storage to ensure logs and backups can be written reliably."
            )
            else -> SafetyCheckItem(
                id = "storage",
                title = "Storage Headroom",
                state = CheckState.PASS,
                summary = "${freeBytes / (1024 * 1024)} MB available",
                detail = "Sufficient space for staging buffers, logs, and Nandroid metadata."
            )
        }

        // 3. Supported Devices DB & OS Compatibility Gate
        val elig = input.eligibility
        checks += when {
            elig == null -> SafetyCheckItem(
                id = "eligibility_gate",
                title = "Device Model & OS Gate",
                state = CheckState.FAIL,
                summary = "No target evaluated",
                detail = "Connect an authorized USB OTG target or verify local device profile first."
            )
            elig.status != EligibilityStatus.ELIGIBLE || !elig.canInitiateFlash -> SafetyCheckItem(
                id = "eligibility_gate",
                title = "Device Model & OS Gate",
                state = CheckState.FAIL,
                summary = "Blocked",
                detail = elig.summaryMessage
            )
            else -> SafetyCheckItem(
                id = "eligibility_gate",
                title = "Device Model & OS Gate",
                state = CheckState.PASS,
                summary = elig.matchedDevice?.marketingName ?: "Eligible",
                detail = "Model, Android SDK version, and flash protocol passed verification."
            )
        }

        // 4. Bootloader Lock & Root Authorization (Strict Policy - No Bypass)
        checks += when (input.mode) {
            TargetMode.USB_OTG_FASTBOOT -> {
                val usb = input.usbDevice
                when {
                    usb == null -> SafetyCheckItem(
                        id = "auth_gate",
                        title = "USB OTG & Bootloader Authorization",
                        state = CheckState.FAIL,
                        summary = "No USB OTG target",
                        detail = "Attach target smartphone in Fastboot mode via USB OTG."
                    )
                    !usb.hasPermission -> SafetyCheckItem(
                        id = "auth_gate",
                        title = "USB OTG & Bootloader Authorization",
                        state = CheckState.FAIL,
                        summary = "USB Host permission missing",
                        detail = "Grant Android USB Host permission for the attached OTG device."
                    )
                    usb.resolvedBootloaderUnlocked == false -> SafetyCheckItem(
                        id = "auth_gate",
                        title = "USB OTG & Bootloader Authorization",
                        state = CheckState.FAIL,
                        summary = "Bootloader Locked (No Bypass)",
                        detail = "Bootloader is locked. Locked devices block custom partition flashing at hardware level; use OEM-signed official OTA in Stock Recovery or unlock bootloader cleanly."
                    )
                    else -> SafetyCheckItem(
                        id = "auth_gate",
                        title = "USB OTG & Bootloader Authorization",
                        state = CheckState.PASS,
                        summary = if (usb.resolvedBootloaderUnlocked == true) "OTG Authorized • Unlocked" else "OTG Authorized",
                        detail = "USB Host permission granted and transport authorized."
                    )
                }
            }
            TargetMode.LOCAL_DEVICE -> when {
                local?.bootloaderLocked == true -> SafetyCheckItem(
                    id = "auth_gate",
                    title = "Local Bootloader & Root Gate",
                    state = CheckState.FAIL,
                    summary = "Bootloader Locked (No Bypass)",
                    detail = "Direct partition writes are blocked when bootloader is locked. Only OEM-signed official updates via System Updater or Stock Recovery are permitted."
                )
                local?.isRootAvailable != true -> SafetyCheckItem(
                    id = "auth_gate",
                    title = "Local Bootloader & Root Gate",
                    state = CheckState.FAIL,
                    summary = "Root (su) unavailable",
                    detail = "Unrooted phones cannot write /dev/block partitions directly. Flash from a second phone using USB OTG Fastboot mode after unlocking bootloader."
                )
                else -> SafetyCheckItem(
                    id = "auth_gate",
                    title = "Local Bootloader & Root Gate",
                    state = CheckState.PASS,
                    summary = "Unlocked & Rooted (${local.rootBinaryPath})",
                    detail = "Direct block partition access and Nandroid snapshots authorized."
                )
            }
        }

        // 5. Cryptographic Package Signature & Hash Gate
        checks += when {
            pkg == null -> SafetyCheckItem(
                id = "signature",
                title = "Package Integrity & OEM Signature",
                state = CheckState.FAIL,
                summary = "No image selected",
                detail = "Inspect a .img or .zip firmware package before initiating a flash."
            )
            !input.isSignatureGateSatisfied -> SafetyCheckItem(
                id = "signature",
                title = "Package Integrity & OEM Signature",
                state = CheckState.FAIL,
                summary = pkg.signatureReport?.status?.name ?: "Verification failed",
                detail = pkg.signatureReport?.details ?: "Package failed cryptographic signature or SHA-256 hash verification."
            )
            pkg.signatureReport?.status == SignatureVerificationStatus.UNSIGNED -> SafetyCheckItem(
                id = "signature",
                title = "Package Integrity & OEM Signature",
                state = CheckState.WARN,
                summary = "Unsigned (Override Active)",
                detail = "Strict signature enforcement is off; verify package SHA-256 manually."
            )
            else -> SafetyCheckItem(
                id = "signature",
                title = "Package Integrity & OEM Signature",
                state = CheckState.PASS,
                summary = "Cryptographically verified",
                detail = pkg.signatureReport?.details ?: "Signature and hash verified."
            )
        }

        // 6. Partition Target & Image Format Sanity
        val cleanPartition = input.selectedPartition.trim().lowercase()
        val basePart = cleanPartition.removeSuffix("_a").removeSuffix("_b")
        val tgzPlan = pkg?.fastbootBundlePlan
        val isZipArchive = pkg != null && (
            pkg.format == PackageFormat.AB_OTA_ZIP ||
                pkg.format == PackageFormat.LEGACY_RECOVERY_ZIP ||
                pkg.format == PackageFormat.ANYKERNEL_ZIP ||
                pkg.format == PackageFormat.FASTBOOT_IMAGE_BUNDLE
            )
        checks += when {
            pkg?.format == PackageFormat.FASTBOOT_TGZ_ARCHIVE -> when {
                input.mode != TargetMode.USB_OTG_FASTBOOT -> SafetyCheckItem(
                    id = "partition_format",
                    title = "Fastboot .tgz Bundle",
                    state = CheckState.FAIL,
                    summary = "Requires USB OTG Fastboot",
                    detail = "Multi-partition .tgz Fastboot firmware must be flashed over USB OTG Fastboot."
                )
                tgzPlan == null || !tgzPlan.isExtractedOnDisk -> SafetyCheckItem(
                    id = "partition_format",
                    title = "Fastboot .tgz Bundle",
                    state = CheckState.FAIL,
                    summary = "Extraction required",
                    detail = "Tap 'Extract .tgz for Fastboot' before flashing so individual partition images can be streamed."
                )
                tgzPlan.steps.isEmpty() -> SafetyCheckItem(
                    id = "partition_format",
                    title = "Fastboot .tgz Bundle",
                    state = CheckState.FAIL,
                    summary = "No flashable images",
                    detail = "No .img partition images or flash_all commands were found in the extracted folder."
                )
                input.packageCompatibility?.overallPassed == false -> SafetyCheckItem(
                    id = "partition_format",
                    title = "Fastboot .tgz Bundle",
                    state = CheckState.FAIL,
                    summary = "Target mismatch detected",
                    detail = input.packageCompatibility.items
                        .firstOrNull { it.state == CheckState.FAIL }?.detail
                        ?: "Package metadata does not match connected target device."
                )
                else -> SafetyCheckItem(
                    id = "partition_format",
                    title = "Fastboot .tgz Bundle",
                    state = CheckState.PASS,
                    summary = "${tgzPlan.steps.size} partition step(s) ready",
                    detail = "Extracted Fastboot plan ready (${tgzPlan.scriptName ?: "auto-indexed .img files"})."
                )
            }
            cleanPartition.isBlank() -> SafetyCheckItem(
                id = "partition_format",
                title = "Partition & Image Format",
                state = CheckState.FAIL,
                summary = "Empty partition name",
                detail = "Specify a valid target partition such as boot, init_boot, dtbo, or recovery."
            )
            pkg != null && isZipArchive -> SafetyCheckItem(
                id = "partition_format",
                title = "Partition & Image Format",
                state = CheckState.FAIL,
                summary = "ZIP archive cannot raw-flash to '$cleanPartition'",
                detail = "Recovery/OTA .zip archives must be installed via Stock/Custom Recovery ('adb sideload') or extracted to .img files first."
            )
            basePart in SENSITIVE_LOW_LEVEL_PARTITIONS -> SafetyCheckItem(
                id = "partition_format",
                title = "Partition & Image Format",
                state = CheckState.WARN,
                summary = "Critical firmware partition: '$cleanPartition'",
                detail = "Corrupting $cleanPartition can hard-brick the device. Double-check hardware revision and image compatibility."
            )
            input.packageCompatibility?.overallPassed == false -> SafetyCheckItem(
                id = "partition_format",
                title = "Partition & Image Format",
                state = CheckState.FAIL,
                summary = "Target mismatch detected",
                detail = input.packageCompatibility.items
                    .firstOrNull { it.state == CheckState.FAIL }?.detail
                    ?: "Package metadata does not match connected target device."
            )
            else -> SafetyCheckItem(
                id = "partition_format",
                title = "Partition & Image Format",
                state = CheckState.PASS,
                summary = "Target '$cleanPartition' aligned",
                detail = "Binary image format is appropriate for partition flashing."
            )
        }

        // 7. Backup & Rollback Rescue Readiness
        checks += if (input.mode == TargetMode.LOCAL_DEVICE) {
            if (input.autoBackupBeforeFlash) {
                SafetyCheckItem(
                    id = "rescue_readiness",
                    title = "Rollback & Nandroid Safety",
                    state = CheckState.PASS,
                    summary = "Auto-Nandroid Enabled",
                    detail = "Critical partitions will be dumped and SHA-256 verified before flashing."
                )
            } else {
                SafetyCheckItem(
                    id = "rescue_readiness",
                    title = "Rollback & Nandroid Safety",
                    state = CheckState.WARN,
                    summary = "Auto-Backup Disabled",
                    detail = "Enable Pre-Flash Nandroid Backup to guarantee instant boot-failure restoration."
                )
            }
        } else {
            SafetyCheckItem(
                id = "rescue_readiness",
                title = "Rollback & Nandroid Safety",
                state = CheckState.PASS,
                summary = "USB OTG Rescue Ready",
                detail = "Keep a stock boot/init_boot image available in your Rescue Vault if the target fails to boot."
            )
        }

        val passed = checks.count { it.state == CheckState.PASS }
        val warned = checks.count { it.state == CheckState.WARN }
        val blocked = checks.count { it.state == CheckState.FAIL }

        val overall = when {
            blocked > 0 -> SafetyStatus.BLOCKED
            warned > 0 -> SafetyStatus.CAUTION
            else -> SafetyStatus.SAFE
        }

        val headline = when (overall) {
            SafetyStatus.SAFE -> "All $passed pre-flash safety checks passed."
            SafetyStatus.CAUTION -> "$passed passed, $warned warning(s) require operator review."
            SafetyStatus.BLOCKED -> "Flash blocked by $blocked critical safety check(s)."
        }

        return FlashingSafetyReport(
            overallStatus = overall,
            canProceed = overall != SafetyStatus.BLOCKED,
            checks = checks,
            passedCount = passed,
            warningCount = warned,
            blockingCount = blocked,
            headline = headline
        )
    }
}
