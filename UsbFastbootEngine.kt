package com.example.engine

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import com.example.model.FastbootErrorClassifier
import com.example.model.FastbootErrorInfo
import com.example.model.FlashStage
import com.example.model.UsbFastbootDeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

object UsbFastbootEngine {

    const val ACTION_USB_PERMISSION = UsbHostPermissionHandler.ACTION_USB_PERMISSION

    private const val FASTBOOT_CLASS = 0xFF
    private const val FASTBOOT_SUBCLASS = 0x42
    private const val FASTBOOT_PROTOCOL = 0x03

    private const val USB_TIMEOUT_MS = 10_000
    private const val BULK_CHUNK_SIZE = 16 * 1024

    data class StageProgressUpdate(
        val stage: FlashStage,
        val transferredBytes: Long,
        val totalBytes: Long,
        val fraction: Float,
        val throughputLabel: String,
        val wireCode: String? = null
    )

    data class FastbootCommandResult(
        val success: Boolean,
        val message: String,
        val infoLines: List<String> = emptyList(),
        val wireCode: String? = null,
        val errorInfo: FastbootErrorInfo? = null
    )

    private data class FastbootTransport(
        val connection: UsbDeviceConnection,
        val usbInterface: UsbInterface,
        val endpointOut: UsbEndpoint,
        val endpointIn: UsbEndpoint
    )

    fun scanConnectedDevices(context: Context): List<Pair<UsbDevice, UsbFastbootDeviceInfo>> {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return usbManager.deviceList.values.map { device ->
            val classification = UsbHostPermissionHandler.classifyDevice(device)
            val hasPerm = usbManager.hasPermission(device)
            val info = UsbFastbootDeviceInfo(
                deviceId = device.deviceId,
                deviceName = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                manufacturerName = device.manufacturerName,
                productName = device.productName,
                serialNumber = if (hasPerm) runCatching { device.serialNumber }.getOrNull() else null,
                hasPermission = hasPerm,
                isFastbootInterface = classification.isFastboot,
                interfaceSummary = classification.summary
            )
            device to info
        }
    }

    fun requestPermission(context: Context, device: UsbDevice) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val intent = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        usbManager.requestPermission(device, intent)
    }

    suspend fun queryAllVariables(
        context: Context,
        device: UsbDevice,
        onLog: (String) -> Unit
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val result = executeSimpleCommand(context, device, "getvar:all", onLog)
        val vars = linkedMapOf<String, String>()
        result.infoLines.forEach { line ->
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim()
                val v = line.substring(colon + 1).trim()
                vars[k] = v
            }
        }
        if (vars.isEmpty()) {
            // Fallback individual probes for bootloaders without getvar:all
            listOf("product", "model", "unlocked", "current-slot", "slot-count", "is-userspace", "max-download-size", "version-os")
                .forEach { key ->
                    val r = executeSimpleCommand(context, device, "getvar:$key", onLog)
                    if (r.success && r.message.isNotBlank()) {
                        vars[key] = r.message
                    }
                }
        }
        vars
    }

    suspend fun executeSimpleCommand(
        context: Context,
        device: UsbDevice,
        command: String,
        onLog: (String) -> Unit
    ): FastbootCommandResult = withContext(Dispatchers.IO) {
        val transport = openTransport(context, device)
            ?: return@withContext FastbootCommandResult(
                success = false,
                message = "Could not open Fastboot USB interface (missing permission or bulk endpoints)."
            )
        try {
            onLog(">> $command")
            val cmdBytes = command.toByteArray(Charsets.US_ASCII)
            val sent = transport.connection.bulkTransfer(
                transport.endpointOut,
                cmdBytes,
                cmdBytes.size,
                USB_TIMEOUT_MS
            )
            if (sent < 0) {
                return@withContext FastbootCommandResult(
                    success = false,
                    message = "USB bulk OUT transfer failed for '$command'."
                )
            }
            readResponseLoop(transport, onLog)
        } finally {
            closeTransport(transport)
        }
    }

    suspend fun flashUriToPartition(
        context: Context,
        device: UsbDevice,
        uri: Uri,
        totalBytes: Long,
        partitionName: String,
        onStageUpdate: (StageProgressUpdate) -> Unit,
        onLog: (String) -> Unit
    ): FastbootCommandResult = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: return@withContext FastbootCommandResult(
                success = false,
                message = "Cannot open source URI for flashing.",
                wireCode = "IO_OPEN_ERR",
                errorInfo = FastbootErrorClassifier.classify("Cannot open source URI", FlashStage.USB_HANDSHAKE)
            )
        stream.use { input ->
            flashStreamToPartition(
                context = context,
                device = device,
                inputStream = input,
                totalBytes = totalBytes,
                partitionName = partitionName,
                onStageUpdate = onStageUpdate,
                onLog = onLog
            )
        }
    }

    suspend fun flashFileToPartition(
        context: Context,
        device: UsbDevice,
        file: File,
        partitionName: String,
        onStageUpdate: (StageProgressUpdate) -> Unit,
        onLog: (String) -> Unit
    ): FastbootCommandResult = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canRead()) {
            val msg = "Backup image missing: ${file.absolutePath}"
            return@withContext FastbootCommandResult(
                success = false,
                message = msg,
                wireCode = "IO_MISSING",
                errorInfo = FastbootErrorClassifier.classify(msg, FlashStage.USB_HANDSHAKE)
            )
        }
        FileInputStream(file).use { input ->
            flashStreamToPartition(
                context = context,
                device = device,
                inputStream = input,
                totalBytes = file.length(),
                partitionName = partitionName,
                onStageUpdate = onStageUpdate,
                onLog = onLog
            )
        }
    }

    private fun flashStreamToPartition(
        context: Context,
        device: UsbDevice,
        inputStream: InputStream,
        totalBytes: Long,
        partitionName: String,
        onStageUpdate: (StageProgressUpdate) -> Unit,
        onLog: (String) -> Unit
    ): FastbootCommandResult {
        if (totalBytes <= 0L) {
            val msg = "Image size must be greater than 0 bytes."
            return FastbootCommandResult(
                success = false,
                message = msg,
                wireCode = "SIZE_ZERO",
                errorInfo = FastbootErrorClassifier.classify(msg, FlashStage.USB_HANDSHAKE)
            )
        }

        onStageUpdate(
            StageProgressUpdate(
                stage = FlashStage.USB_HANDSHAKE,
                transferredBytes = 0L,
                totalBytes = totalBytes,
                fraction = 0.05f,
                throughputLabel = "Opening USB OTG",
                wireCode = "USB_CLAIM"
            )
        )

        val transport = openTransport(context, device)
            ?: return FastbootCommandResult(
                success = false,
                message = "Could not open Fastboot USB interface (missing permission or bulk endpoints).",
                wireCode = "USB_IF_ERR",
                errorInfo = FastbootErrorClassifier.classify(
                    "Could not open Fastboot USB interface permission",
                    FlashStage.USB_HANDSHAKE
                )
            )

        try {
            val downloadCmd = "download:%08x".format(totalBytes)
            onLog(">> $downloadCmd")
            val cmdBytes = downloadCmd.toByteArray(Charsets.US_ASCII)
            val cmdSent = transport.connection.bulkTransfer(
                transport.endpointOut,
                cmdBytes,
                cmdBytes.size,
                USB_TIMEOUT_MS
            )
            if (cmdSent < 0) {
                val msg = "Failed to send download handshake over USB bulk endpoint."
                return FastbootCommandResult(
                    success = false,
                    message = msg,
                    wireCode = "BULK_OUT_ERR",
                    errorInfo = FastbootErrorClassifier.classify(msg, FlashStage.USB_HANDSHAKE)
                )
            }

            val handshake = readSinglePacket(transport)
                ?: return FastbootCommandResult(
                    success = false,
                    message = "Timed out waiting for Fastboot DATA response.",
                    wireCode = "USB_TIMEOUT",
                    errorInfo = FastbootErrorClassifier.classify("Timed out waiting for Fastboot DATA response.", FlashStage.USB_HANDSHAKE)
                )
            onLog("<< $handshake")

            if (!handshake.startsWith("DATA")) {
                val errDetail = handshake.removePrefix("FAIL").ifBlank { handshake }
                return FastbootCommandResult(
                    success = false,
                    message = errDetail,
                    wireCode = if (handshake.startsWith("FAIL")) "FAIL" else handshake.take(8),
                    errorInfo = FastbootErrorClassifier.classify(errDetail, FlashStage.USB_HANDSHAKE)
                )
            }

            onStageUpdate(
                StageProgressUpdate(
                    stage = FlashStage.STREAM_TRANSFER,
                    transferredBytes = 0L,
                    totalBytes = totalBytes,
                    fraction = 0.1f,
                    throughputLabel = "0.0 MB/s",
                    wireCode = handshake
                )
            )

            val buffered = BufferedInputStream(inputStream, BULK_CHUNK_SIZE)
            val buffer = ByteArray(BULK_CHUNK_SIZE)
            var sentBytes = 0L
            val startMs = System.currentTimeMillis()

            while (sentBytes < totalBytes) {
                val read = buffered.read(buffer)
                if (read <= 0) break
                var offset = 0
                while (offset < read) {
                    val sliceLen = read - offset
                    val slice = if (offset == 0 && sliceLen == buffer.size) {
                        buffer
                    } else {
                        buffer.copyOfRange(offset, offset + sliceLen)
                    }
                    val transferred = transport.connection.bulkTransfer(
                        transport.endpointOut,
                        slice,
                        slice.size,
                        USB_TIMEOUT_MS
                    )
                    if (transferred <= 0) {
                        val msg = "USB bulk data transfer stalled at $sentBytes / $totalBytes bytes."
                        return FastbootCommandResult(
                            success = false,
                            message = msg,
                            wireCode = "BULK_STALL",
                            errorInfo = FastbootErrorClassifier.classify(msg, FlashStage.STREAM_TRANSFER)
                        )
                    }
                    offset += transferred
                    sentBytes += transferred
                }
                val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                val mbps = (sentBytes / (1024.0 * 1024.0)) / elapsedSec
                val streamFrac = (sentBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                onStageUpdate(
                    StageProgressUpdate(
                        stage = FlashStage.STREAM_TRANSFER,
                        transferredBytes = sentBytes,
                        totalBytes = totalBytes,
                        fraction = 0.1f + (streamFrac * 0.65f),
                        throughputLabel = "%.1f MB/s".format(mbps),
                        wireCode = handshake
                    )
                )
            }

            val downloadResult = readResponseLoop(transport, onLog, stage = FlashStage.STREAM_TRANSFER)
            if (!downloadResult.success) {
                return downloadResult.copy(message = "Download failed: ${downloadResult.message}")
            }

            onStageUpdate(
                StageProgressUpdate(
                    stage = FlashStage.PARTITION_WRITE,
                    transferredBytes = totalBytes,
                    totalBytes = totalBytes,
                    fraction = 0.85f,
                    throughputLabel = "Flashing $partitionName",
                    wireCode = "OKAY_DL"
                )
            )

            val flashCmd = "flash:$partitionName"
            onLog(">> $flashCmd")
            val flashBytes = flashCmd.toByteArray(Charsets.US_ASCII)
            val flashSent = transport.connection.bulkTransfer(
                transport.endpointOut,
                flashBytes,
                flashBytes.size,
                USB_TIMEOUT_MS
            )
            if (flashSent < 0) {
                val msg = "Failed to send flash:$partitionName command."
                return FastbootCommandResult(
                    success = false,
                    message = msg,
                    wireCode = "BULK_OUT_ERR",
                    errorInfo = FastbootErrorClassifier.classify(msg, FlashStage.PARTITION_WRITE)
                )
            }

            val flashRes = readResponseLoop(
                transport = transport,
                onLog = onLog,
                timeoutMs = 60_000,
                stage = FlashStage.PARTITION_WRITE
            )
            if (flashRes.success) {
                onStageUpdate(
                    StageProgressUpdate(
                        stage = FlashStage.VERIFIED_COMPLETE,
                        transferredBytes = totalBytes,
                        totalBytes = totalBytes,
                        fraction = 1f,
                        throughputLabel = "OKAY",
                        wireCode = "OKAY"
                    )
                )
            }
            return flashRes
        } finally {
            closeTransport(transport)
        }
    }

    private fun readResponseLoop(
        transport: FastbootTransport,
        onLog: (String) -> Unit,
        timeoutMs: Int = USB_TIMEOUT_MS,
        stage: FlashStage = FlashStage.USB_HANDSHAKE
    ): FastbootCommandResult {
        val infoLines = mutableListOf<String>()
        while (true) {
            val packet = readSinglePacket(transport, timeoutMs)
                ?: return FastbootCommandResult(
                    success = false,
                    message = "USB read timeout waiting for Fastboot response.",
                    infoLines = infoLines,
                    wireCode = "USB_TIMEOUT",
                    errorInfo = FastbootErrorClassifier.classify("USB read timeout waiting for Fastboot response.", stage)
                )
            onLog("<< $packet")
            when {
                packet.startsWith("INFO") -> infoLines += packet.removePrefix("INFO")
                packet.startsWith("OKAY") -> {
                    return FastbootCommandResult(
                        success = true,
                        message = packet.removePrefix("OKAY"),
                        infoLines = infoLines,
                        wireCode = "OKAY"
                    )
                }
                packet.startsWith("FAIL") -> {
                    val failMsg = packet.removePrefix("FAIL").trim()
                    return FastbootCommandResult(
                        success = false,
                        message = failMsg,
                        infoLines = infoLines,
                        wireCode = "FAIL",
                        errorInfo = FastbootErrorClassifier.classify(failMsg, stage)
                    )
                }
                packet.startsWith("DATA") -> {
                    return FastbootCommandResult(
                        success = true,
                        message = packet,
                        infoLines = infoLines,
                        wireCode = packet
                    )
                }
                else -> {
                    val msg = "Unknown Fastboot packet: $packet"
                    return FastbootCommandResult(
                        success = false,
                        message = msg,
                        infoLines = infoLines,
                        wireCode = "PROTO_ERR",
                        errorInfo = FastbootErrorClassifier.classify(msg, stage)
                    )
                }
            }
        }
    }

    private fun readSinglePacket(
        transport: FastbootTransport,
        timeoutMs: Int = USB_TIMEOUT_MS
    ): String? {
        val buf = ByteArray(256)
        val count = transport.connection.bulkTransfer(
            transport.endpointIn,
            buf,
            buf.size,
            timeoutMs
        )
        if (count <= 0) return null
        return String(buf, 0, count, Charsets.US_ASCII).trimEnd('\u0000', '\r', '\n')
    }

    private fun findFastbootInterface(device: UsbDevice): UsbInterface? {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == FASTBOOT_CLASS &&
                intf.interfaceSubclass == FASTBOOT_SUBCLASS &&
                intf.interfaceProtocol == FASTBOOT_PROTOCOL
            ) {
                return intf
            }
        }
        return null
    }

    private fun openTransport(context: Context, device: UsbDevice): FastbootTransport? {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return null
        if (!usbManager.hasPermission(device)) return null
        val intf = findFastbootInterface(device) ?: return null

        var epOut: UsbEndpoint? = null
        var epIn: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
            }
        }
        if (epOut == null || epIn == null) return null

        val conn = usbManager.openDevice(device) ?: return null
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            return null
        }
        return FastbootTransport(conn, intf, epOut, epIn)
    }

    private fun closeTransport(transport: FastbootTransport) {
        runCatching { transport.connection.releaseInterface(transport.usbInterface) }
        runCatching { transport.connection.close() }
    }
}
