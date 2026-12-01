package com.example.domain

import com.example.data.local.SupportedDeviceEntity
import com.example.data.repository.SupportedDeviceRepository
import com.example.model.TargetMode

enum class EligibilityStatus {
    ELIGIBLE,
    BLOCKED
}

enum class CheckState {
    PASS,
    WARN,
    FAIL
}

data class EligibilityCheckDetail(
    val title: String,
    val expected: String,
    val actual: String,
    val state: CheckState,
    val detail: String
)

data class TargetDeviceProbe(
    val mode: TargetMode,
    val modelNumber: String,
    val codename: String,
    val androidVersion: String?,
    val sdkInt: Int?,
    val bootloaderUnlocked: Boolean?
)

data class FlashingEligibilityResult(
    val status: EligibilityStatus,
    val canInitiateFlash: Boolean,
    val matchedDevice: SupportedDeviceEntity?,
    val modelCheckPassed: Boolean,
    val androidVersionCheckPassed: Boolean,
    val protocolCheckPassed: Boolean,
    val bootloaderCheckPassed: Boolean,
    val checks: List<EligibilityCheckDetail>,
    val blockingReasons: List<String>,
    val summaryMessage: String
)

/**
 * Mandatory pre-flash logic gate.
 * Verifies a device's model number (and codename) plus its Android version / API level
 * against the Room-backed SupportedDeviceRepository before any flashing process can start.
 */
class FlashingEligibilityGate(
    private val supportedDeviceRepository: SupportedDeviceRepository
) {

    suspend fun evaluate(probe: TargetDeviceProbe): FlashingEligibilityResult {
        val checks = mutableListOf<EligibilityCheckDetail>()
        val blockingReasons = mutableListOf<String>()

        val cleanModel = probe.modelNumber.trim()
        val cleanCodename = probe.codename.trim()

        // 1. Model Number / Codename lookup against database
        val matches = supportedDeviceRepository.findMatchingDevices(
            modelNumber = cleanModel,
            codename = cleanCodename
        )

        val matchedDevice = selectBestMatch(matches, cleanModel, cleanCodename)
        val modelPassed = matchedDevice != null

        if (matchedDevice == null) {
            checks += EligibilityCheckDetail(
                title = "Supported Model Check",
                expected = "Registered device in Supported Devices DB",
                actual = "$cleanModel ($cleanCodename)",
                state = CheckState.FAIL,
                detail = "Model number '$cleanModel' / codename '$cleanCodename' was not found in the supported devices database."
            )
            blockingReasons += "Device model '$cleanModel' ($cleanCodename) is not in the supported devices database."

            return FlashingEligibilityResult(
                status = EligibilityStatus.BLOCKED,
                canInitiateFlash = false,
                matchedDevice = null,
                modelCheckPassed = false,
                androidVersionCheckPassed = false,
                protocolCheckPassed = false,
                bootloaderCheckPassed = false,
                checks = checks,
                blockingReasons = blockingReasons,
                summaryMessage = "Flashing blocked: unsupported device model '$cleanModel'."
            )
        }

        checks += EligibilityCheckDetail(
            title = "Supported Model Check",
            expected = "${matchedDevice.modelNumber} (${matchedDevice.codename})",
            actual = "$cleanModel ($cleanCodename)",
            state = CheckState.PASS,
            detail = "Matched ${matchedDevice.marketingName} in database."
        )

        // 2. Android Version & API SDK check
        val resolvedSdk = probe.sdkInt ?: parseAndroidVersionToSdk(probe.androidVersion)
        val versionDisplay = buildString {
            append(probe.androidVersion?.takeIf { it.isNotBlank() } ?: "Unknown")
            if (resolvedSdk != null) append(" (API $resolvedSdk)")
        }
        val expectedRangeDisplay =
            "Android ${matchedDevice.minAndroidVersion}–${matchedDevice.maxAndroidVersion} " +
                "(API ${matchedDevice.minAndroidSdk}–${matchedDevice.maxAndroidSdk})"

        val androidVersionPassed: Boolean
        if (resolvedSdk == null) {
            androidVersionPassed = false
            checks += EligibilityCheckDetail(
                title = "Android Version Check",
                expected = expectedRangeDisplay,
                actual = versionDisplay,
                state = CheckState.FAIL,
                detail = "Android OS version could not be determined for this target. Select or verify the installed Android version before flashing."
            )
            blockingReasons += "Target Android version is unverified; expected $expectedRangeDisplay."
        } else if (resolvedSdk !in matchedDevice.minAndroidSdk..matchedDevice.maxAndroidSdk) {
            androidVersionPassed = false
            checks += EligibilityCheckDetail(
                title = "Android Version Check",
                expected = expectedRangeDisplay,
                actual = versionDisplay,
                state = CheckState.FAIL,
                detail = "$versionDisplay is outside the supported range for ${matchedDevice.marketingName}."
            )
            blockingReasons += "Android version $versionDisplay is unsupported (requires $expectedRangeDisplay)."
        } else {
            androidVersionPassed = true
            checks += EligibilityCheckDetail(
                title = "Android Version Check",
                expected = expectedRangeDisplay,
                actual = versionDisplay,
                state = CheckState.PASS,
                detail = "$versionDisplay is verified compatible with ${matchedDevice.marketingName}."
            )
        }

        // 3. Flashing Protocol Compatibility check
        val protocolPassed = when {
            probe.mode == TargetMode.USB_OTG_FASTBOOT &&
                matchedDevice.flashProtocol == "ODIN_HEIMDALL" -> false
            else -> true
        }
        if (!protocolPassed) {
            checks += EligibilityCheckDetail(
                title = "Transport Protocol Check",
                expected = "FASTBOOT / FASTBOOTD",
                actual = matchedDevice.flashProtocol,
                state = CheckState.FAIL,
                detail = "${matchedDevice.marketingName} uses ${matchedDevice.flashProtocol} (Download Mode), not Android Fastboot."
            )
            blockingReasons += "${matchedDevice.marketingName} requires Odin/Heimdall protocol instead of Fastboot."
        } else {
            checks += EligibilityCheckDetail(
                title = "Transport Protocol Check",
                expected = matchedDevice.flashProtocol,
                actual = if (probe.mode == TargetMode.USB_OTG_FASTBOOT) "USB OTG Fastboot" else "Local / Recovery",
                state = CheckState.PASS,
                detail = "Protocol ${matchedDevice.flashProtocol} is compatible with selected mode."
            )
        }

        // 4. Bootloader Lock State check
        val bootloaderPassed = probe.bootloaderUnlocked != false
        when (probe.bootloaderUnlocked) {
            true -> checks += EligibilityCheckDetail(
                title = "Bootloader Lock State",
                expected = "Unlocked",
                actual = "Unlocked",
                state = CheckState.PASS,
                detail = "Bootloader reports unlocked state; partition writes permitted."
            )
            false -> {
                checks += EligibilityCheckDetail(
                    title = "Bootloader Lock State",
                    expected = "Unlocked",
                    actual = "Locked",
                    state = CheckState.FAIL,
                    detail = "Bootloader is locked. Unlock policy: ${matchedDevice.unlockPolicy}."
                )
                blockingReasons += "Bootloader is locked (${matchedDevice.unlockPolicy})."
            }
            null -> checks += EligibilityCheckDetail(
                title = "Bootloader Lock State",
                expected = "Unlocked",
                actual = "Not Reported",
                state = CheckState.WARN,
                detail = "Unlock status was not reported by bootloader; ensure OEM unlocking is completed."
            )
        }

        val canFlash = modelPassed && androidVersionPassed && protocolPassed && bootloaderPassed

        return FlashingEligibilityResult(
            status = if (canFlash) EligibilityStatus.ELIGIBLE else EligibilityStatus.BLOCKED,
            canInitiateFlash = canFlash,
            matchedDevice = matchedDevice,
            modelCheckPassed = modelPassed,
            androidVersionCheckPassed = androidVersionPassed,
            protocolCheckPassed = protocolPassed,
            bootloaderCheckPassed = bootloaderPassed,
            checks = checks,
            blockingReasons = blockingReasons,
            summaryMessage = if (canFlash) {
                "Verified: ${matchedDevice.marketingName} on $versionDisplay is eligible for flashing."
            } else {
                "Flashing blocked: ${blockingReasons.firstOrNull() ?: "Compatibility check failed."}"
            }
        )
    }

    private fun selectBestMatch(
        matches: List<SupportedDeviceEntity>,
        modelNumber: String,
        codename: String
    ): SupportedDeviceEntity? {
        if (matches.isEmpty()) return null
        return matches.firstOrNull {
            it.modelNumber.equals(modelNumber, ignoreCase = true) &&
                it.codename.equals(codename, ignoreCase = true)
        } ?: matches.firstOrNull {
            it.modelNumber.equals(modelNumber, ignoreCase = true)
        } ?: matches.first()
    }

    companion object {
        fun parseAndroidVersionToSdk(versionString: String?): Int? {
            if (versionString.isNullOrBlank()) return null
            val normalized = versionString.trim().lowercase()
                .removePrefix("android")
                .trim()
            val major = normalized.substringBefore('.').toIntOrNull()
                ?: return null
            return when (major) {
                10 -> 29
                11 -> 30
                12 -> 31
                13 -> 33
                14 -> 34
                15 -> 35
                16 -> 36
                17 -> 37
                else -> if (major in 24..40) major else null
            }
        }
    }
}
