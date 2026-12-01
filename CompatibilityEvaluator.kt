package com.example.domain

import com.example.data.local.SupportedDeviceEntity
import com.example.model.LocalDeviceTelemetry
import com.example.model.PackageFormat
import com.example.model.RomPackageAnalysis
import com.example.model.TargetMode
import com.example.model.UsbFastbootDeviceInfo

data class PackageCompatibilityReport(
    val overallPassed: Boolean,
    val hasWarnings: Boolean,
    val items: List<EligibilityCheckDetail>
)

object CompatibilityEvaluator {

    fun evaluatePackageAgainstTarget(
        romPackage: RomPackageAnalysis,
        mode: TargetMode,
        localDevice: LocalDeviceTelemetry,
        usbDevice: UsbFastbootDeviceInfo?,
        matchedSupportedDevice: SupportedDeviceEntity?
    ): PackageCompatibilityReport {
        val items = mutableListOf<EligibilityCheckDetail>()

        val targetCodename = when (mode) {
            TargetMode.USB_OTG_FASTBOOT -> usbDevice?.resolvedCodename ?: localDevice.deviceCodename
            TargetMode.LOCAL_DEVICE -> localDevice.deviceCodename
        }
        val targetModel = when (mode) {
            TargetMode.USB_OTG_FASTBOOT -> usbDevice?.resolvedModelNumber ?: localDevice.modelNumber
            TargetMode.LOCAL_DEVICE -> localDevice.modelNumber
        }

        // 1. Target Device Codename Check against ROM metadata
        val packageTargets = romPackage.detectedTargetDevices
        if (packageTargets.isNotEmpty()) {
            val matched = packageTargets.any { pkgTarget ->
                pkgTarget.equals(targetCodename, ignoreCase = true) ||
                    pkgTarget.equals(targetModel, ignoreCase = true) ||
                    (matchedSupportedDevice != null && (
                        pkgTarget.equals(matchedSupportedDevice.codename, ignoreCase = true) ||
                            pkgTarget.equals(matchedSupportedDevice.modelNumber, ignoreCase = true)
                        ))
            }
            items += if (matched) {
                EligibilityCheckDetail(
                    title = "ROM Target Codename",
                    expected = packageTargets.joinToString(", "),
                    actual = targetCodename,
                    state = CheckState.PASS,
                    detail = "Package metadata targets '$targetCodename'."
                )
            } else {
                EligibilityCheckDetail(
                    title = "ROM Target Codename",
                    expected = packageTargets.joinToString(", "),
                    actual = targetCodename,
                    state = CheckState.FAIL,
                    detail = "Mismatch! This package is built for ${packageTargets.joinToString(", ")}, not '$targetCodename'."
                )
            }
        } else {
            items += EligibilityCheckDetail(
                title = "ROM Target Codename",
                expected = "Any / Raw Image",
                actual = targetCodename,
                state = CheckState.WARN,
                detail = "No explicit device codename found inside file metadata. Verify source before flashing."
            )
        }

        // 2. Partition / A/B Architecture Check
        val supportsAb = matchedSupportedDevice?.supportsAbUpdates ?: localDevice.isAbUpdateSupported
        when (romPackage.format) {
            PackageFormat.AB_OTA_ZIP, PackageFormat.AB_PAYLOAD_BIN -> {
                items += if (supportsAb) {
                    EligibilityCheckDetail(
                        title = "A/B Partition Scheme",
                        expected = "A/B Seamless Partitions",
                        actual = "Supported",
                        state = CheckState.PASS,
                        detail = "Payload.bin A/B package matches target A/B partition layout."
                    )
                } else {
                    EligibilityCheckDetail(
                        title = "A/B Partition Scheme",
                        expected = "A/B Seamless Partitions",
                        actual = "A-Only",
                        state = CheckState.FAIL,
                        detail = "Target device appears to be A-only; A/B payload.bin packages require A/B slots."
                    )
                }
            }
            PackageFormat.ANDROID_BOOT_IMAGE -> {
                val hdrVer = romPackage.bootImageHeader?.headerVersion
                items += EligibilityCheckDetail(
                    title = "Boot Image Header",
                    expected = "Valid ANDROID! header",
                    actual = "v${hdrVer ?: "?"} (${romPackage.bootImageHeader?.pageSize ?: 0}B page)",
                    state = CheckState.PASS,
                    detail = "Valid Android boot/init_boot image parsed successfully."
                )
            }
            PackageFormat.UNKNOWN_BINARY -> {
                items += EligibilityCheckDetail(
                    title = "Image Format",
                    expected = "Recognized Android ROM/IMG",
                    actual = "Unknown Binary",
                    state = CheckState.FAIL,
                    detail = "File header does not match ZIP, ANDROID! boot, CrAU payload, or Sparse image."
                )
            }
            else -> {
                items += EligibilityCheckDetail(
                    title = "Package Structure",
                    expected = "Flashable Format",
                    actual = romPackage.format.label,
                    state = CheckState.PASS,
                    detail = "Verified readable ${romPackage.format.label}."
                )
            }
        }

        // 3. Integrity Digest Check
        items += EligibilityCheckDetail(
            title = "Cryptographic Digest",
            expected = "SHA-256 Computed",
            actual = romPackage.sha256.take(16) + "...",
            state = CheckState.PASS,
            detail = "SHA-256 and MD5 checksums computed from full byte stream."
        )

        val anyFail = items.any { it.state == CheckState.FAIL }
        val anyWarn = items.any { it.state == CheckState.WARN }
        return PackageCompatibilityReport(
            overallPassed = !anyFail,
            hasWarnings = anyWarn,
            items = items
        )
    }
}
