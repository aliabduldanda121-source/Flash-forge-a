package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.TargetMode
import com.example.ui.components.EligibilityGateCard
import com.example.ui.components.StatusBadge
import com.example.ui.components.TelemetryMetricRow
import com.example.ui.components.formatByteSize
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.viewmodel.FlashForgeUiState

@Composable
fun TargetDeviceScreen(
    uiState: FlashForgeUiState,
    onSelectMode: (TargetMode) -> Unit,
    onScanUsb: () -> Unit,
    onRequestUsbPermission: (Int) -> Unit,
    onQueryFastbootVars: (Int) -> Unit,
    onUsbAndroidVersionChange: (String) -> Unit,
    onRefreshLocalTelemetry: () -> Unit,
    onOpenSupportedDb: () -> Unit,
    onNavigateToInspector: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Header Card
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_flash_hero),
                        contentDescription = stringResource(id = R.string.hero_banner_desc),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        ObsidianBg.copy(alpha = 0.25f),
                                        ObsidianBg.copy(alpha = 0.92f)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(16.dp)
                    ) {
                        StatusBadge(
                            label = if (uiState.targetMode == TargetMode.USB_OTG_FASTBOOT) {
                                "USB OTG FASTBOOT HOST"
                            } else {
                                "ON-DEVICE ROOT / RECOVERY"
                            },
                            accentColor = SignalCyan
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "FlashForge Hardware Bridge",
                            style = MaterialTheme.typography.headlineMedium,
                            color = Color.White
                        )
                        Text(
                            text = "Universal ROM verifier, Nandroid snapshot guard, and Fastboot flasher.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                    }
                }
            }
        }

        // Target Mode Switcher
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Flashing Target Mode", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilterChip(
                            selected = uiState.targetMode == TargetMode.USB_OTG_FASTBOOT,
                            onClick = { onSelectMode(TargetMode.USB_OTG_FASTBOOT) },
                            label = { Text("USB OTG Target") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("mode_usb_otg_chip")
                        )
                        FilterChip(
                            selected = uiState.targetMode == TargetMode.LOCAL_DEVICE,
                            onClick = { onSelectMode(TargetMode.LOCAL_DEVICE) },
                            label = { Text("This Smartphone") },
                            leadingIcon = {
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("mode_local_device_chip")
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onScanUsb,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("scan_usb_button")
                        ) {
                            Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(id = R.string.action_scan_usb))
                        }
                        OutlinedButton(
                            onClick = onNavigateToInspector,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("goto_inspector_button")
                        ) {
                            Text("Load ROM / IMG")
                        }
                    }
                }
            }
        }

        // Pre-Flash Supported Devices Gate Card
        item {
            EligibilityGateCard(
                eligibility = uiState.eligibilityResult,
                onOpenSupportedDb = onOpenSupportedDb
            )
        }

        // USB OTG Device Panel
        if (uiState.targetMode == TargetMode.USB_OTG_FASTBOOT) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("USB OTG Fastboot Link", style = MaterialTheme.typography.titleMedium)
                            StatusBadge(
                                label = if (uiState.localDevice?.isUsbHostSupported == true) "USB HOST READY" else "NO USB HOST",
                                accentColor = if (uiState.localDevice?.isUsbHostSupported == true) SignalEmerald else SignalAmber
                            )
                        }
                        Spacer(Modifier.height(8.dp))

                        val activeUsb = uiState.activeUsbDevice
                        if (activeUsb == null) {
                            Text(
                                text = stringResource(id = R.string.msg_usb_otg_waiting),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            TelemetryMetricRow(
                                "USB Product",
                                activeUsb.productName ?: activeUsb.deviceName
                            )
                            TelemetryMetricRow(
                                "VID : PID",
                                String.format("%04X : %04X", activeUsb.vendorId, activeUsb.productId)
                            )
                            TelemetryMetricRow("Interface", activeUsb.interfaceSummary)
                            TelemetryMetricRow(
                                "OTG Authorization",
                                when {
                                    activeUsb.hasPermission -> "AUTHORIZED"
                                    uiState.usbPermissionDeniedIds.contains(activeUsb.deviceId) -> "PERMISSION DENIED"
                                    else -> "AWAITING AUTHORIZATION"
                                },
                                valueColor = when {
                                    activeUsb.hasPermission -> SignalEmerald
                                    uiState.usbPermissionDeniedIds.contains(activeUsb.deviceId) -> com.example.ui.theme.SignalCrimson
                                    else -> SignalAmber
                                }
                            )
                            TelemetryMetricRow("Codename", activeUsb.resolvedCodename)
                            TelemetryMetricRow("Model", activeUsb.resolvedModelNumber)
                            TelemetryMetricRow(
                                "Fastboot Unlocked",
                                when (activeUsb.resolvedBootloaderUnlocked) {
                                    true -> "YES"
                                    false -> "NO (LOCKED)"
                                    null -> "Unknown (Query getvar)"
                                }
                            )
                            Spacer(Modifier.height(8.dp))

                            if (activeUsb.fastbootVars["version-os"].isNullOrBlank()) {
                                OutlinedTextField(
                                    value = uiState.usbAndroidVersionOverride,
                                    onValueChange = onUsbAndroidVersionChange,
                                    label = { Text("Verify Target Android Version (e.g. 14 or 15)") },
                                    supportingText = {
                                        Text("Many bootloaders omit version-os over Fastboot; enter target OS version for DB check.")
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("usb_android_version_input")
                                )
                                Spacer(Modifier.height(8.dp))
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!activeUsb.hasPermission) {
                                    Button(
                                        onClick = { onRequestUsbPermission(activeUsb.deviceId) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .testTag("grant_usb_permission_button")
                                    ) {
                                        Text(
                                            if (uiState.usbPermissionDeniedIds.contains(activeUsb.deviceId)) {
                                                "Retry USB OTG Authorization"
                                            } else {
                                                "Authorize USB OTG Device"
                                            }
                                        )
                                    }
                                } else {
                                    Button(
                                        onClick = { onQueryFastbootVars(activeUsb.deviceId) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .testTag("query_fastboot_vars_button")
                                    ) {
                                        Text("Query Fastboot getvar:all")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Local Hardware & Bootloader Telemetry Card
        item {
            val local = uiState.localDevice
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("This Smartphone Telemetry", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(
                            onClick = onRefreshLocalTelemetry,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("refresh_telemetry_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Telemetry", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Refresh")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(6.dp))

                    if (local == null) {
                        Text("Reading system properties...", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        TelemetryMetricRow("Manufacturer", local.manufacturer)
                        TelemetryMetricRow("Model Number", local.modelNumber)
                        TelemetryMetricRow("Codename", local.deviceCodename)
                        TelemetryMetricRow("Android Version", "${local.androidRelease} (API ${local.sdkInt})")
                        TelemetryMetricRow("Security Patch", local.securityPatch)
                        TelemetryMetricRow("ABI / Arch", local.supportedAbis.joinToString(", "))
                        TelemetryMetricRow("Bootloader", local.bootloaderVersion)
                        TelemetryMetricRow(
                            "A/B Seamless Slot",
                            if (local.isAbUpdateSupported) "A/B (${local.activeSlot})" else "A-Only"
                        )
                        TelemetryMetricRow(
                            "Dynamic Partitions",
                            if (local.isDynamicPartitions) "Enabled (super)" else "Legacy Static"
                        )
                        TelemetryMetricRow(
                            "Project Treble",
                            if (local.isTrebleEnabled) "Enabled (VNDK ${local.vndkVersion})" else "Disabled"
                        )
                        TelemetryMetricRow(
                            "Verified Boot / Lock",
                            "${local.verifiedBootState} / ${when (local.bootloaderLocked) { true -> "Locked"; false -> "Unlocked"; null -> "Unknown" }}"
                        )
                        TelemetryMetricRow(
                            "Root (su) Binary",
                            local.rootBinaryPath ?: "Not Detected (Stock)",
                            valueColor = if (local.isRootAvailable) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TelemetryMetricRow(
                            "Internal Storage",
                            "${formatByteSize(local.freeStorageBytes)} free / ${formatByteSize(local.totalStorageBytes)}"
                        )
                    }
                }
            }
        }
    }
}
