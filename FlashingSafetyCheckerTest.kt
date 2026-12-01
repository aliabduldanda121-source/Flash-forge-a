package com.example

import com.example.data.local.SupportedDeviceEntity
import com.example.domain.CheckState
import com.example.domain.EligibilityStatus
import com.example.domain.FlashingEligibilityResult
import com.example.domain.FlashingSafetyChecker
import com.example.domain.SafetyCheckInput
import com.example.domain.SafetyStatus
import com.example.engine.OemLibraryCatalog
import com.example.engine.PackageSignatureReport
import com.example.engine.SignatureVerificationStatus
import com.example.model.LocalDeviceTelemetry
import com.example.model.PackageFormat
import com.example.model.RomPackageAnalysis
import com.example.model.TargetMode
import com.example.model.UsbFastbootDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashingSafetyCheckerTest {

    private fun sampleLocal(
        batteryPct: Int = 80,
        charging: Boolean = false,
        freeBytes: Long = 2_000_000_000L,
        bootloaderLocked: Boolean = false,
        rootPath: String? = "/system/bin/su"
    ) = LocalDeviceTelemetry(
        manufacturer = "Google",
        brand = "google",
        modelNumber = "Pixel 8",
        deviceCodename = "shiba",
        board = "shiba",
        hardware = "shiba",
        supportedAbis = listOf("arm64-v8a"),
        androidRelease = "14",
        sdkInt = 34,
        securityPatch = "2024-10-05",
        buildFingerprint = "google/shiba/shiba:14",
        bootloaderVersion = "ripcurrent",
        isAbUpdateSupported = true,
        activeSlot = "_a",
        isDynamicPartitions = true,
        isTrebleEnabled = true,
        vndkVersion = "34",
        verifiedBootState = "orange",
        bootloaderLocked = bootloaderLocked,
        isUsbHostSupported = true,
        isRootAvailable = rootPath != null,
        rootBinaryPath = rootPath,
        availableBlockPartitions = listOf("init_boot_a", "boot_a"),
        freeStorageBytes = freeBytes,
        totalStorageBytes = 64_000_000_000L,
        batteryPercent = batteryPct,
        isCharging = charging
    )

    private fun sampleUsb(unlocked: Boolean = true) = UsbFastbootDeviceInfo(
        deviceId = 1,
        deviceName = "/dev/bus/usb/001/002",
        vendorId = 0x18D1,
        productId = 0x4EE0,
        manufacturerName = "Google",
        productName = "Pixel 8",
        serialNumber = "ABC123",
        hasPermission = true,
        isFastbootInterface = true,
        interfaceSummary = "Fastboot",
        fastbootVars = mapOf(
            "product" to "shiba",
            "unlocked" to if (unlocked) "yes" else "no",
            "version-os" to "14"
        )
    )

    private fun sampleEligible() = FlashingEligibilityResult(
        status = EligibilityStatus.ELIGIBLE,
        canInitiateFlash = true,
        matchedDevice = SupportedDeviceEntity(
            manufacturer = "Google",
            marketingName = "Pixel 8",
            modelNumber = "Pixel 8",
            codename = "shiba",
            minAndroidSdk = 34,
            maxAndroidSdk = 36,
            minAndroidVersion = "14",
            maxAndroidVersion = "16",
            supportedAbis = "arm64-v8a",
            supportsAbUpdates = true,
            supportsDynamicPartitions = true,
            flashProtocol = "FASTBOOT",
            unlockPolicy = "Standard fastboot flashing unlock",
            notes = ""
        ),
        modelCheckPassed = true,
        androidVersionCheckPassed = true,
        protocolCheckPassed = true,
        bootloaderCheckPassed = true,
        checks = emptyList(),
        blockingReasons = emptyList(),
        summaryMessage = "Verified"
    )

    private fun samplePackage(format: PackageFormat = PackageFormat.ANDROID_BOOT_IMAGE) = RomPackageAnalysis(
        uriString = "file:///tmp/init_boot.img",
        fileName = "init_boot.img",
        fileSizeBytes = 8L * 1024L * 1024L,
        sha256 = "abcd1234",
        md5 = "1234abcd",
        format = format,
        signatureReport = PackageSignatureReport(
            status = SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY,
            signatureScheme = "AVB 2.0",
            algorithm = "SHA256withRSA",
            signerSubject = "CN=Pixel Release",
            signerIssuer = "CN=Pixel Release",
            publicKeyFingerprintSha256 = "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc",
            matchedKeyLabel = "Google Pixel OEM",
            integrityPassed = true,
            entriesVerifiedCount = 1,
            details = "Verified AVB key"
        )
    )

    @Test
    fun allChecksPassForAuthorizedUnlockedUsbTarget() {
        val report = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = sampleLocal(),
                usbDevice = sampleUsb(unlocked = true),
                eligibility = sampleEligible(),
                selectedPackage = samplePackage(),
                packageCompatibility = null,
                selectedPartition = "init_boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.SAFE, report.overallStatus)
        assertTrue(report.canProceed)
        assertEquals(0, report.blockingCount)
    }

    @Test
    fun blocksLockedBootloaderEvenInSafetyCheck() {
        val report = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = sampleLocal(),
                usbDevice = sampleUsb(unlocked = false),
                eligibility = sampleEligible(),
                selectedPackage = samplePackage(),
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.BLOCKED, report.overallStatus)
        assertFalse(report.canProceed)
        assertEquals(CheckState.FAIL, report.checks.first { it.id == "auth_gate" }.state)
    }

    @Test
    fun blocksCriticallyLowBatteryWhenNotCharging() {
        val report = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = sampleLocal(batteryPct = 12, charging = false),
                usbDevice = sampleUsb(unlocked = true),
                eligibility = sampleEligible(),
                selectedPackage = samplePackage(),
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.BLOCKED, report.overallStatus)
        assertEquals(CheckState.FAIL, report.checks.first { it.id == "battery" }.state)
    }

    @Test
    fun blocksRawPartitionFlashWhenZipArchiveSelected() {
        val report = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = sampleLocal(),
                usbDevice = sampleUsb(unlocked = true),
                eligibility = sampleEligible(),
                selectedPackage = samplePackage(PackageFormat.AB_OTA_ZIP),
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.BLOCKED, report.overallStatus)
        assertEquals(CheckState.FAIL, report.checks.first { it.id == "partition_format" }.state)
    }

    @Test
    fun oemLibraryMatchesVendorIdsAndManufacturers() {
        assertEquals("google_pixel", OemLibraryCatalog.matchByVendorId(0x18D1)?.id)
        assertEquals("samsung", OemLibraryCatalog.matchByVendorId(0x04E8)?.id)
        assertEquals("xiaomi_poco", OemLibraryCatalog.matchByVendorId(0x2717)?.id)
        assertEquals("motorola", OemLibraryCatalog.matchByVendorId(0x22B8)?.id)
        assertTrue(OemLibraryCatalog.search("Pixel").isNotEmpty())
    }
}
