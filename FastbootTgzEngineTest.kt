package com.example

import com.example.data.local.SupportedDeviceEntity
import com.example.domain.CheckState
import com.example.domain.EligibilityStatus
import com.example.domain.FlashingEligibilityResult
import com.example.domain.FlashingSafetyChecker
import com.example.domain.SafetyCheckInput
import com.example.domain.SafetyStatus
import com.example.engine.FastbootTgzEngine
import com.example.engine.PackageSignatureReport
import com.example.engine.SignatureVerificationStatus
import com.example.model.FastbootBundlePlan
import com.example.model.LocalDeviceTelemetry
import com.example.model.PackageFormat
import com.example.model.RomPackageAnalysis
import com.example.model.TargetMode
import com.example.model.UsbFastbootDeviceInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class FastbootTgzEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildSyntheticTgz(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzip ->
            entries.forEach { (path, content) ->
                val header = ByteArray(512)
                val nameBytes = path.toByteArray(Charsets.UTF_8)
                require(nameBytes.size <= 100) { "Test path too long: $path" }
                System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)

                // mode 0000644
                writeAscii(header, 100, "0000644\u0000")
                writeAscii(header, 108, "0000000\u0000")
                writeAscii(header, 116, "0000000\u0000")
                // size in 11 octal digits + NUL
                val octalSize = content.size.toString(8).padStart(11, '0') + "\u0000"
                writeAscii(header, 124, octalSize)
                // mtime
                writeAscii(header, 136, "14000000000\u0000")
                // blank checksum spaces during computation
                for (i in 148..155) header[i] = ' '.code.toByte()
                // typeflag '0' regular file
                header[156] = '0'.code.toByte()
                // ustar magic
                writeAscii(header, 257, "ustar\u0000")
                writeAscii(header, 263, "00")

                var sum = 0
                for (b in header) sum += (b.toInt() and 0xFF)
                val cksumStr = sum.toString(8).padStart(6, '0') + "\u0000 "
                writeAscii(header, 148, cksumStr)

                gzip.write(header)
                gzip.write(content)
                val rem = content.size % 512
                if (rem != 0) {
                    gzip.write(ByteArray(512 - rem))
                }
            }
            // Two 512-byte zero blocks at end of archive
            gzip.write(ByteArray(1024))
        }
        return baos.toByteArray()
    }

    private fun writeAscii(dest: ByteArray, offset: Int, text: String) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, dest, offset, bytes.size)
    }

    private val sampleFlashAllExceptStorage = """
        #!/bin/bash
        fastboot $* getvar product 2>&1 | grep "^product: *venus"
        if [ $? -ne 0 ] ; then echo "Missmatching image and device"; exit 1; fi
        fastboot $* flash boot_ab images/boot.img
        fastboot $* flash dtbo images/dtbo.img
        fastboot $* flash vbmeta images/vbmeta.img
    """.trimIndent()

    private val sampleFlashAllWithLock = """
        #!/bin/bash
        fastboot $* getvar product 2>&1 | grep "^product: *venus"
        fastboot $* flash boot images/boot.img
        fastboot $* oem lock
    """.trimIndent()

    @Test
    fun inspectTarStreamParsesScriptCodenameAndPartitionsWithoutDiskExtraction() {
        val tgz = buildSyntheticTgz(
            listOf(
                "venus_global_images/flash_all.sh" to sampleFlashAllWithLock.toByteArray(),
                "venus_global_images/flash_all_except_storage.sh" to sampleFlashAllExceptStorage.toByteArray(),
                "venus_global_images/images/boot.img" to ByteArray(2048) { 1 },
                "venus_global_images/images/dtbo.img" to ByteArray(1024) { 2 },
                "venus_global_images/images/vbmeta.img" to ByteArray(512) { 3 }
            )
        )

        val summary = FastbootTgzEngine.inspectTarStream(
            rawStream = ByteArrayInputStream(tgz),
            isGzip = true,
            sourceLabel = "venus_global.tgz"
        )

        assertEquals(5, summary.totalEntries)
        assertEquals("flash_all_except_storage.sh", summary.previewPlan.scriptName)
        assertEquals("venus", summary.previewPlan.targetCodename)
        assertFalse(summary.previewPlan.isExtractedOnDisk)
        assertEquals(listOf("boot", "dtbo", "vbmeta"), summary.previewPlan.steps.map { it.partitionName })
        assertTrue(summary.targets.contains("venus"))
    }

    @Test
    fun extractArchiveStreamExtractsFilesStripsLockAndBlocksTraversal() = runBlocking {
        val tgz = buildSyntheticTgz(
            listOf(
                "venus_global_images/flash_all.sh" to sampleFlashAllWithLock.toByteArray(),
                "venus_global_images/images/boot.img" to "BOOT_PAYLOAD".toByteArray(),
                "../evil.img" to "EVIL".toByteArray()
            )
        )

        val parentSandbox = tempFolder.newFolder("sandbox")
        val destDir = File(parentSandbox, "extracted_venus")

        val plan = FastbootTgzEngine.extractArchiveStream(
            rawStream = ByteArrayInputStream(tgz),
            isGzip = true,
            destDir = destDir,
            sourceLabel = "venus_global.tgz",
            onProgress = { _, _ -> }
        )

        assertTrue(plan.isExtractedOnDisk)
        assertEquals("flash_all.sh", plan.scriptName)
        assertEquals("venus", plan.targetCodename)
        assertEquals(listOf("fastboot $* oem lock"), plan.skippedUnsafeCommands)
        assertEquals(1, plan.steps.size)
        val bootStep = plan.steps.first()
        assertEquals("boot", bootStep.partitionName)
        assertNotNull(bootStep.resolvedLocalPath)
        assertTrue(File(bootStep.resolvedLocalPath!!).exists())

        // Path traversal file must not escape into parentSandbox
        assertFalse(File(parentSandbox, "evil.img").exists())
        assertFalse(File(destDir, "evil.img").exists())
    }

    @Test
    fun buildFlashPlanFromDirectoryFallsBackToOrderedImagesWithoutScript() {
        val root = tempFolder.newFolder("custom_fastboot")
        val wrapper = File(root, "pixel_factory_bundle").apply { mkdirs() }
        val images = File(wrapper, "images").apply { mkdirs() }
        File(images, "userdata.img").writeBytes(ByteArray(256))
        File(images, "vbmeta.img").writeBytes(ByteArray(256))
        File(images, "boot.img").writeBytes(ByteArray(256))
        File(images, "dtbo.img").writeBytes(ByteArray(256))

        val plan = FastbootTgzEngine.buildFlashPlanFromDirectory(root, "pixel_bundle")
        assertTrue(plan.isExtractedOnDisk)
        assertEquals(listOf("boot", "dtbo", "vbmeta"), plan.steps.map { it.partitionName })
        assertTrue(plan.steps.all { step ->
            val path = step.resolvedLocalPath
            path != null && File(path).exists()
        })
    }

    @Test
    fun safetyCheckerRequiresExtractionAndUsbModeForTgzBundles() {
        val local = LocalDeviceTelemetry(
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
            bootloaderLocked = false,
            isUsbHostSupported = true,
            isRootAvailable = true,
            rootBinaryPath = "/system/bin/su",
            availableBlockPartitions = listOf("boot_a"),
            freeStorageBytes = 4_000_000_000L,
            totalStorageBytes = 64_000_000_000L,
            batteryPercent = 85,
            isCharging = false
        )
        val usb = UsbFastbootDeviceInfo(
            deviceId = 1,
            deviceName = "/dev/bus/usb/001/002",
            vendorId = 0x18D1,
            productId = 0x4EE0,
            manufacturerName = "Google",
            productName = "Pixel 8",
            serialNumber = "XYZ",
            hasPermission = true,
            isFastbootInterface = true,
            interfaceSummary = "Fastboot",
            fastbootVars = mapOf("product" to "shiba", "unlocked" to "yes", "version-os" to "14")
        )
        val elig = FlashingEligibilityResult(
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
            summaryMessage = "Eligible"
        )
        val sig = PackageSignatureReport(
            status = SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY,
            signatureScheme = "AVB 2.0",
            algorithm = "SHA256withRSA",
            signerSubject = "CN=Pixel",
            signerIssuer = "CN=Pixel",
            publicKeyFingerprintSha256 = "abcd",
            matchedKeyLabel = "Google Pixel OEM",
            integrityPassed = true,
            entriesVerifiedCount = 1,
            details = "Verified"
        )
        val unextractedPlan = FastbootBundlePlan(
            sourceLabel = "shiba.tgz",
            extractedRootDir = "",
            scriptName = "flash_all.sh",
            targetCodename = "shiba",
            steps = listOf(
                com.example.model.FastbootPlanStep("boot", "images/boot.img", "boot.img", 1024L, null)
            ),
            isExtractedOnDisk = false
        )
        val extractedPlan = unextractedPlan.copy(
            extractedRootDir = "/tmp/extracted",
            isExtractedOnDisk = true,
            steps = listOf(
                com.example.model.FastbootPlanStep("boot", "images/boot.img", "boot.img", 1024L, "/tmp/extracted/images/boot.img")
            )
        )

        val pkgUnextracted = RomPackageAnalysis(
            uriString = "file:///shiba.tgz",
            fileName = "shiba.tgz",
            fileSizeBytes = 100_000L,
            sha256 = "1111",
            md5 = "2222",
            format = PackageFormat.FASTBOOT_TGZ_ARCHIVE,
            fastbootBundlePlan = unextractedPlan,
            signatureReport = sig
        )
        val blockedUnextracted = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = local,
                usbDevice = usb,
                eligibility = elig,
                selectedPackage = pkgUnextracted,
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.BLOCKED, blockedUnextracted.overallStatus)
        assertEquals(CheckState.FAIL, blockedUnextracted.checks.first { it.id == "partition_format" }.state)

        val pkgExtracted = pkgUnextracted.copy(fastbootBundlePlan = extractedPlan)
        val blockedLocalMode = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.LOCAL_DEVICE,
                localDevice = local,
                usbDevice = null,
                eligibility = elig,
                selectedPackage = pkgExtracted,
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.BLOCKED, blockedLocalMode.overallStatus)
        assertEquals(CheckState.FAIL, blockedLocalMode.checks.first { it.id == "partition_format" }.state)

        val safeUsbExtracted = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = TargetMode.USB_OTG_FASTBOOT,
                localDevice = local,
                usbDevice = usb,
                eligibility = elig,
                selectedPackage = pkgExtracted,
                packageCompatibility = null,
                selectedPartition = "boot",
                requireVerifiedSignature = true,
                isSignatureGateSatisfied = true,
                autoBackupBeforeFlash = true
            )
        )
        assertEquals(SafetyStatus.SAFE, safeUsbExtracted.overallStatus)
        assertTrue(safeUsbExtracted.canProceed)
    }
}
