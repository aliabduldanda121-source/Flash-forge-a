package com.example

import com.example.data.local.SupportedDeviceDao
import com.example.data.local.SupportedDeviceEntity
import com.example.data.local.SupportedDeviceSeeds
import com.example.data.repository.SupportedDeviceRepository
import com.example.data.local.NandroidBackupEntity
import com.example.domain.EligibilityStatus
import com.example.domain.FlashingEligibilityGate
import com.example.domain.TargetDeviceProbe
import com.example.model.TargetMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemorySupportedDeviceDao : SupportedDeviceDao {
    private val items = MutableStateFlow<List<SupportedDeviceEntity>>(emptyList())

    override fun getAllSupportedDevices(): Flow<List<SupportedDeviceEntity>> = items

    override fun searchDevices(query: String): Flow<List<SupportedDeviceEntity>> =
        items.map { list ->
            val q = query.lowercase()
            list.filter {
                it.marketingName.lowercase().contains(q) ||
                    it.modelNumber.lowercase().contains(q) ||
                    it.codename.lowercase().contains(q) ||
                    it.manufacturer.lowercase().contains(q)
            }
        }

    override suspend fun findMatchingDevices(
        modelNumber: String,
        codename: String
    ): List<SupportedDeviceEntity> {
        val m = modelNumber.trim().lowercase()
        val c = codename.trim().lowercase()
        return items.value.filter {
            it.modelNumber.trim().lowercase() == m ||
                it.codename.trim().lowercase() == c ||
                it.modelNumber.trim().lowercase() == c ||
                it.codename.trim().lowercase() == m
        }
    }

    override suspend fun count(): Int = items.value.size

    override suspend fun insertAll(devices: List<SupportedDeviceEntity>) {
        items.value = devices
    }

    override suspend fun insertDevice(device: SupportedDeviceEntity) {
        items.value = items.value + device
    }
}

class FlashingEligibilityGateTest {

    private lateinit var supportedRepo: SupportedDeviceRepository
    private lateinit var gate: FlashingEligibilityGate

    @Before
    fun setup() {
        val dao = InMemorySupportedDeviceDao()
        supportedRepo = SupportedDeviceRepository(dao)
        gate = FlashingEligibilityGate(supportedRepo)
    }

    @Test
    fun `supported model and android version passes gate`() = runTest {
        val result = gate.evaluate(
            TargetDeviceProbe(
                mode = TargetMode.USB_OTG_FASTBOOT,
                modelNumber = "Pixel 8 Pro",
                codename = "husky",
                androidVersion = "14",
                sdkInt = 34,
                bootloaderUnlocked = true
            )
        )
        assertEquals(EligibilityStatus.ELIGIBLE, result.status)
        assertTrue(result.canInitiateFlash)
        assertTrue(result.modelCheckPassed)
        assertTrue(result.androidVersionCheckPassed)
        assertNotNull(result.matchedDevice)
    }

    @Test
    fun `unsupported model number blocks flashing`() = runTest {
        val result = gate.evaluate(
            TargetDeviceProbe(
                mode = TargetMode.LOCAL_DEVICE,
                modelNumber = "UNKNOWN-X999",
                codename = "mystery",
                androidVersion = "14",
                sdkInt = 34,
                bootloaderUnlocked = true
            )
        )
        assertEquals(EligibilityStatus.BLOCKED, result.status)
        assertFalse(result.canInitiateFlash)
        assertFalse(result.modelCheckPassed)
    }

    @Test
    fun `supported model with unsupported android version blocks flashing`() = runTest {
        val result = gate.evaluate(
            TargetDeviceProbe(
                mode = TargetMode.LOCAL_DEVICE,
                modelNumber = "Pixel 8 Pro",
                codename = "husky",
                androidVersion = "11",
                sdkInt = 30,
                bootloaderUnlocked = true
            )
        )
        assertEquals(EligibilityStatus.BLOCKED, result.status)
        assertFalse(result.canInitiateFlash)
        assertTrue(result.modelCheckPassed)
        assertFalse(result.androidVersionCheckPassed)
    }

    @Test
    fun `samsung odin model is blocked from usb fastboot flashing`() = runTest {
        val result = gate.evaluate(
            TargetDeviceProbe(
                mode = TargetMode.USB_OTG_FASTBOOT,
                modelNumber = "SM-S928B",
                codename = "e3q",
                androidVersion = "14",
                sdkInt = 34,
                bootloaderUnlocked = true
            )
        )
        assertEquals(EligibilityStatus.BLOCKED, result.status)
        assertFalse(result.canInitiateFlash)
        assertFalse(result.protocolCheckPassed)
    }

    @Test
    fun `locked bootloader blocks flashing`() = runTest {
        val result = gate.evaluate(
            TargetDeviceProbe(
                mode = TargetMode.USB_OTG_FASTBOOT,
                modelNumber = "A065",
                codename = "Pong",
                androidVersion = "14",
                sdkInt = 34,
                bootloaderUnlocked = false
            )
        )
        assertEquals(EligibilityStatus.BLOCKED, result.status)
        assertFalse(result.canInitiateFlash)
        assertFalse(result.bootloaderCheckPassed)
    }

    @Test
    fun `seeded device list covers expected smartphones`() {
        assertTrue(SupportedDeviceSeeds.defaultDevices.size >= 25)
    }

    @Test
    fun `nandroid backup entity parses partition list and checksum manifest`() {
        val backup = NandroidBackupEntity(
            id = 1,
            backupName = "nandroid_husky_20261129",
            createdAtMillis = 123456789L,
            deviceModel = "Pixel 8 Pro",
            deviceCodename = "husky",
            androidVersion = "14",
            activeSlot = "_a",
            backupMode = "LOCAL_ROOT_DD",
            storagePath = "/sdcard/backups/husky",
            partitionsCsv = "boot_a,init_boot_a",
            totalSizeBytes = 1024L * 1024L * 128L,
            sha256Manifest = "boot_a=abc123;init_boot_a=def456",
            isVerified = true
        )
        assertEquals(listOf("boot_a", "init_boot_a"), backup.partitionList)
        assertEquals("abc123", backup.checksumMap["boot_a"])
        assertEquals("def456", backup.checksumMap["init_boot_a"])
    }
}
