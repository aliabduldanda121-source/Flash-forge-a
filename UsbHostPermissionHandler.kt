package com.example.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.example.model.UsbFastbootDeviceInfo

/**
 * Dedicated USB Host OTG detection and runtime permission authorization handler.
 * Handles BroadcastReceiver registration (API 24-36), launch/newIntent USB_DEVICE_ATTACHED
 * extras, PendingIntent authorization prompts, and Android interface classification.
 */
class UsbHostPermissionHandler(
    private val context: Context,
    private val onDevicesChanged: () -> Unit,
    private val onPermissionResolved: (device: UsbDevice, granted: Boolean) -> Unit,
    private val onAndroidDeviceAttached: (device: UsbDevice) -> Unit
) {
    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private var isRegistered = false

    private val usbBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = extractUsbDevice(intent) ?: return
                    // Re-verify against UsbManager to prevent spoofed broadcasts
                    val osGranted = usbManager?.hasPermission(device) == true
                    val extraGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    onPermissionResolved(device, osGranted && extraGranted)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    onDevicesChanged()
                    val device = extractUsbDevice(intent)
                    if (device != null) {
                        onAndroidDeviceAttached(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    onDevicesChanged()
                }
            }
        }
    }

    fun isUsbHostSupported(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)

    fun register() {
        if (isRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // RECEIVER_EXPORTED ensures system USB service permission callbacks succeed across OEM ROMs;
            // onReceive verifies usbManager.hasPermission(device) directly.
            context.registerReceiver(usbBroadcastReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(usbBroadcastReceiver, filter)
        }
        isRegistered = true
    }

    fun unregister() {
        if (!isRegistered) return
        runCatching { context.unregisterReceiver(usbBroadcastReceiver) }
        isRegistered = false
    }

    /**
     * Handles activity launch / onNewIntent USB_DEVICE_ATTACHED intents when a phone
     * is plugged in via OTG.
     */
    fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            onDevicesChanged()
            val device = extractUsbDevice(intent)
            if (device != null) {
                onAndroidDeviceAttached(device)
            }
        }
    }

    fun hasPermission(device: UsbDevice): Boolean =
        usbManager?.hasPermission(device) == true

    fun requestPermission(device: UsbDevice): Boolean {
        val manager = usbManager ?: return false
        if (manager.hasPermission(device)) {
            onPermissionResolved(device, true)
            return true
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permissionIntent = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).apply {
                setPackage(context.packageName)
            },
            flags
        )
        manager.requestPermission(device, permissionIntent)
        return false
    }

    fun scanDevices(): List<Pair<UsbDevice, UsbFastbootDeviceInfo>> {
        val manager = usbManager ?: return emptyList()
        return manager.deviceList.values.map { device ->
            val classification = classifyDevice(device)
            val granted = manager.hasPermission(device)
            val info = UsbFastbootDeviceInfo(
                deviceId = device.deviceId,
                deviceName = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                manufacturerName = device.manufacturerName,
                productName = device.productName,
                serialNumber = if (granted) runCatching { device.serialNumber }.getOrNull() else null,
                hasPermission = granted,
                isFastbootInterface = classification.isFastboot,
                interfaceSummary = classification.summary
            )
            device to info
        }
    }

    data class UsbDeviceClassification(
        val isFastboot: Boolean,
        val isAndroidDevice: Boolean,
        val summary: String
    )

    companion object {
        const val ACTION_USB_PERMISSION = "com.aistudio.flashforge.rtxmnp.USB_PERMISSION"

        private const val FASTBOOT_CLASS = 0xFF
        private const val FASTBOOT_SUBCLASS = 0x42
        private const val FASTBOOT_PROTOCOL = 0x03
        private const val ADB_PROTOCOL = 0x01

        private val KNOWN_ANDROID_VENDOR_IDS = setOf(
            0x18D1, // Google
            0x04E8, // Samsung
            0x2717, // Xiaomi
            0x2A70, // OnePlus
            0x22B8, // Motorola
            0x2B0E, // Nothing
            0x05C6, // Qualcomm
            0x0E8D, // MediaTek
            0x0B05, // ASUS
            0x0FCE, // Sony
            0x12D1, // Huawei
            0x22D9, // OPPO / Realme
            0x2D95, // Vivo
            0x0BB4  // HTC
        )

        fun classifyDevice(device: UsbDevice): UsbDeviceClassification {
            var hasFastboot = false
            var hasAdb = false
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == FASTBOOT_CLASS && intf.interfaceSubclass == FASTBOOT_SUBCLASS) {
                    if (intf.interfaceProtocol == FASTBOOT_PROTOCOL) hasFastboot = true
                    if (intf.interfaceProtocol == ADB_PROTOCOL) hasAdb = true
                }
            }
            val knownOem = device.vendorId in KNOWN_ANDROID_VENDOR_IDS
            val summary = when {
                hasFastboot -> "Fastboot Bootloader (0xFF/0x42/0x03)"
                hasAdb -> "Android ADB Interface (0xFF/0x42/0x01)"
                knownOem -> "Android OTG Device (VID 0x%04X)".format(device.vendorId)
                device.interfaceCount > 0 -> {
                    val first = device.getInterface(0)
                    "USB 0x%02X / 0x%02X / 0x%02X".format(
                        first.interfaceClass,
                        first.interfaceSubclass,
                        first.interfaceProtocol
                    )
                }
                else -> "USB Peripheral"
            }
            return UsbDeviceClassification(
                isFastboot = hasFastboot,
                isAndroidDevice = hasFastboot || hasAdb || knownOem,
                summary = summary
            )
        }

        private fun extractUsbDevice(intent: Intent): UsbDevice? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
        }
    }
}
