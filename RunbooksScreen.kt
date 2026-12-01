package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.model.OemRunbook
import com.example.ui.components.StatusBadge
import com.example.ui.components.TelemetryMetricRow
import com.example.ui.theme.MonoTextStyle
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.viewmodel.FlashForgeUiState

@Composable
fun RunbooksScreen(
    uiState: FlashForgeUiState,
    runbooks: List<OemRunbook>,
    onSelectRunbook: (String) -> Unit,
    onOemSearchQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = runbooks.firstOrNull { it.id == uiState.selectedRunbookId } ?: runbooks.first()
    val clipboard = LocalClipboardManager.current

    val pkgName = uiState.selectedPackage?.fileName ?: "<rom_or_boot_image>"
    val generatedScript = buildString {
        appendLine("# Target: ${selected.oemName} (${uiState.localDevice?.deviceCodename ?: "device"})")
        appendLine("adb reboot bootloader")
        if (selected.id == "samsung") {
            appendLine("# Use Odin/Heimdall in Download Mode (Fastboot unsupported on Samsung):")
            appendLine("heimdall flash --RECOVERY recovery.img --no-reboot")
        } else {
            appendLine("fastboot getvar all")
            appendLine("fastboot flash ${uiState.selectedPartition} \"$pkgName\"")
            appendLine("fastboot reboot recovery")
            appendLine("# In Recovery -> Apply Update -> Apply from ADB:")
            appendLine("adb sideload \"$pkgName\"")
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.LibraryBooks,
                        contentDescription = "OEM Library & Runbooks",
                        tint = SignalCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("OEM Library & Flashing Runbooks", style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Browse OEM USB Vendor IDs, unlock policies, official firmware portals, signing key baselines, and recovery runbooks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    runbooks.forEach { rb ->
                        FilterChip(
                            selected = rb.id == selected.id,
                            onClick = { onSelectRunbook(rb.id) },
                            label = { Text(rb.oemName.substringBefore(" (")) },
                            modifier = Modifier.testTag("runbook_chip_${rb.id}")
                        )
                    }
                }
            }
        }

        // Selected OEM Runbook Hardware Combos & Steps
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
                        Text(selected.oemName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        StatusBadge(label = selected.protocolName, accentColor = SignalCyan)
                    }
                    Spacer(Modifier.height(10.dp))
                    TelemetryMetricRow("Bootloader Combo", selected.bootloaderKeyCombo, monospace = false)
                    TelemetryMetricRow("Recovery Combo", selected.recoveryKeyCombo, monospace = false)
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Bootloader Unlock Steps", style = MaterialTheme.typography.titleMedium)
                    selected.unlockSteps.forEachIndexed { idx, step ->
                        Text("${idx + 1}. $step", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Flashing Procedure", style = MaterialTheme.typography.titleMedium)
                    selected.flashSteps.forEachIndexed { idx, step ->
                        Text("${idx + 1}. $step", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = SignalAmber, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Critical Brick-Prevention Warnings", style = MaterialTheme.typography.titleSmall)
                    }
                    selected.criticalWarnings.forEach { warn ->
                        Text("• $warn", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Tailored Command Sheet", style = MaterialTheme.typography.titleSmall, color = SignalCyan)
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(generatedScript)) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("copy_runbook_script_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy command sheet", tint = SignalCyan, modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(
                        text = generatedScript.trimEnd(),
                        style = MonoTextStyle,
                        color = Color(0xFFE2E8F0)
                    )
                }
            }
        }

        // OEM Library Directory (USB VIDs, Protocols, Locked Bootloader Official OTA Rules)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, SignalCyan.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("OEM Protocol & Firmware Library", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Hardware vendor IDs, locked-bootloader official OTA eligibility, and portal sources.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = uiState.oemSearchQuery,
                        onValueChange = onOemSearchQueryChange,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        label = { Text("Search OEM, USB VID (e.g. 0x18D1), or protocol") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("oem_library_search_input")
                    )
                }
            }
        }

        items(uiState.oemLibraryProfiles, key = { it.id }) { profile ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("oem_library_card_${profile.id}")
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.oemName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "USB VID: ${profile.formattedVendorIds}",
                                style = MonoTextStyle,
                                color = SignalCyan
                            )
                        }
                        StatusBadge(
                            label = profile.primaryProtocol,
                            accentColor = if (profile.supportsStandardFastboot) SignalEmerald else SignalAmber
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Unlock Policy: ${profile.bootloaderUnlockPolicy}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Locked Bootloader Rule: ${
                            if (profile.supportsStockOtaSideloadOnLocked) {
                                "Accepts official OEM-signed full OTA packages in Stock Recovery; unsigned/custom images require unlocked bootloader."
                            } else {
                                "Requires vendor flashing utility or unlocked bootloader per OEM policy."
                            }
                        }",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Signing & Partitions: ${profile.signingKeyNotes} ${profile.partitionArchitectureNotes}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(profile.officialFirmwarePortal)) },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Portal URL")
                        }
                        OutlinedButton(
                            onClick = { onSelectRunbook(profile.runbookId) },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                        ) {
                            Text("Load Runbook")
                        }
                    }
                }
            }
        }

        // Built-In Public Verification Key Library
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = SignalEmerald, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Built-In OEM & AOSP Key Library", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Copy a reference SHA-256 public key fingerprint to pin in the Package Inspector, or import your OEM .pem / .cer file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    uiState.builtInOemKeys.forEachIndexed { index, key ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(key.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${key.vendorFamily} • ${key.verificationScope}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = key.sha256Fingerprint,
                                    style = MonoTextStyle,
                                    color = SignalCyan
                                )
                            }
                            IconButton(
                                onClick = { clipboard.setText(AnnotatedString(key.sha256Fingerprint)) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("copy_oem_key_${key.id}")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy key fingerprint", tint = SignalCyan)
                            }
                        }
                    }
                }
            }
        }
    }
}
