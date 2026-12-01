package com.example.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.example.model.LocalDeviceTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object LocalDeviceInspector {

    suspend fun inspect(context: Context): LocalDeviceTelemetry = withContext(Dispatchers.IO) {
        val abUpdate = getProp("ro.build.ab_update").equals("true", ignoreCase = true)
        val slotSuffix = getProp("ro.boot.slot_suffix").ifBlank {
            if (abUpdate) "_a" else "none (A-only)"
        }
        val dynamicPartitions = getProp("ro.boot.dynamic_partitions").equals("true", ignoreCase = true)
        val trebleEnabled = getProp("ro.treble.enabled").equals("true", ignoreCase = true)
        val vndkVersion = getProp("ro.vndk.version").ifBlank { "N/A" }
        val verifiedBootState = getProp("ro.boot.verifiedbootstate").ifBlank { "unknown" }
        val flashLockedProp = getProp("ro.boot.flash.locked")
        val vbmetaStateProp = getProp("ro.boot.vbmeta.device_state")

        val bootloaderLocked: Boolean? = when {
            flashLockedProp == "1" -> true
            flashLockedProp == "0" -> false
            vbmetaStateProp.equals("locked", ignoreCase = true) -> true
            vbmetaStateProp.equals("unlocked", ignoreCase = true) -> false
            verifiedBootState.equals("orange", ignoreCase = true) -> false
            verifiedBootState.equals("green", ignoreCase = true) -> true
            else -> null
        }

        val rootPath = detectSuBinaryPath()
        val isUsbHost = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val totalBytes = statFs.totalBytes
        val freeBytes = statFs.availableBytes

        val blockPartitions = readBlockPartitions()
        val (batteryPercent, isCharging) = readBatteryStatus(context)

        LocalDeviceTelemetry(
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "Unknown" },
            brand = Build.BRAND.orEmpty().ifBlank { "Unknown" },
            modelNumber = Build.MODEL.orEmpty().ifBlank { "Unknown" },
            deviceCodename = Build.DEVICE.orEmpty().ifBlank { "Unknown" },
            board = Build.BOARD.orEmpty().ifBlank { "Unknown" },
            hardware = Build.HARDWARE.orEmpty().ifBlank { "Unknown" },
            supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { "Unknown" },
            sdkInt = Build.VERSION.SDK_INT,
            securityPatch = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Build.VERSION.SECURITY_PATCH.orEmpty().ifBlank { "Unknown" }
            } else {
                "N/A"
            },
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            bootloaderVersion = Build.BOOTLOADER.orEmpty().ifBlank { "Unknown" },
            isAbUpdateSupported = abUpdate,
            activeSlot = slotSuffix,
            isDynamicPartitions = dynamicPartitions,
            isTrebleEnabled = trebleEnabled,
            vndkVersion = vndkVersion,
            verifiedBootState = verifiedBootState,
            bootloaderLocked = bootloaderLocked,
            isUsbHostSupported = isUsbHost,
            isRootAvailable = rootPath != null,
            rootBinaryPath = rootPath,
            availableBlockPartitions = blockPartitions,
            freeStorageBytes = freeBytes,
            totalStorageBytes = totalBytes,
            batteryPercent = batteryPercent,
            isCharging = isCharging
        )
    }

    private fun readBatteryStatus(context: Context): Pair<Int?, Boolean> {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return null to false
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else null
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            pct to charging
        } catch (_: Exception) {
            null to false
        }
    }

    private fun getProp(key: String): String {
        return try {
            val process = ProcessBuilder("/system/bin/getprop", key)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            process.waitFor()
            output
        } catch (_: Exception) {
            ""
        }
    }

    private fun detectSuBinaryPath(): String? {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/local/su",
            "/data/local/bin/su",
            "/data/local/xbin/su",
            "/vendor/bin/su",
            "/apex/com.android.runtime/bin/su"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.exists() && f.canExecute()) return path
        }
        return try {
            val process = ProcessBuilder("which", "su").start()
            val out = process.inputStream.bufferedReader().use { it.readText().trim() }
            if (process.waitFor() == 0 && out.isNotBlank()) out else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readBlockPartitions(): List<String> {
        val dirs = listOf(
            "/dev/block/bootdevice/by-name",
            "/dev/block/by-name",
            "/dev/block/platform/soc/by-name"
        )
        for (dirPath in dirs) {
            val dir = File(dirPath)
            val list = dir.list()
            if (list != null && list.isNotEmpty()) {
                return list.sorted()
            }
        }
        return emptyList()
    }
}
