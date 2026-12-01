package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.CheckState
import com.example.ui.components.StatusBadge
import com.example.ui.components.TelemetryMetricRow
import com.example.ui.components.formatByteSize
import com.example.ui.theme.MonoTextStyle
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.viewmodel.FlashForgeUiState

@Composable
fun PackageInspectorScreen(
    uiState: FlashForgeUiState,
    onInspectUri: (Uri) -> Unit,
    onImportExtractedFolder: (Uri) -> Unit,
    onExtractTgzArchive: () -> Unit,
    onExpectedChecksumChange: (String) -> Unit,
    onImportOemKeyUri: (Uri) -> Unit,
    onClearPinnedOemKey: () -> Unit,
    onPinnedKeyFingerprintChange: (String) -> Unit,
    onNavigateToFlasher: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onInspectUri(uri)
        }
    }
    val keyPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportOemKeyUri(uri)
        }
    }
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            onImportExtractedFolder(treeUri)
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
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("ROM & Firmware Package Inspector", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Select any .zip ROM, .tgz / .tar.gz Fastboot archive, payload.bin, boot/init_boot .img, or an already-extracted .tgz firmware folder.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            pickerLauncher.launch(arrayOf("*/*"))
                        },
                        enabled = !uiState.isInspectingPackage && !uiState.isExtractingTgz,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("pick_rom_button")
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(id = R.string.action_pick_rom))
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { folderPickerLauncher.launch(null) },
                        enabled = !uiState.isInspectingPackage && !uiState.isExtractingTgz,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("pick_extracted_folder_button")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import Extracted .tgz Firmware Folder")
                    }

                    if (uiState.isInspectingPackage) {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { uiState.inspectionProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Computing SHA-256 / MD5 & parsing binary headers (${(uiState.inspectionProgress * 100).toInt()}%)...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (uiState.isExtractingTgz) {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { uiState.tgzExtractionProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = uiState.tgzExtractionLabel.ifBlank { "Extracting Fastboot archive..." },
                            style = MonoTextStyle,
                            color = SignalCyan
                        )
                    }
                }
            }
        }

        val pkg = uiState.selectedPackage
        if (pkg == null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = SignalCyan,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(id = R.string.msg_no_package_selected),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            // Checksum & Digest Verification Card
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
                            Text(
                                text = pkg.fileName,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            StatusBadge(label = pkg.format.label, accentColor = SignalCyan)
                        }
                        Spacer(Modifier.height(8.dp))
                        TelemetryMetricRow("File Size", "${formatByteSize(pkg.fileSizeBytes)} (${pkg.fileSizeBytes} B)")

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("SHA-256", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(pkg.sha256, style = MonoTextStyle, color = MaterialTheme.colorScheme.onSurface)
                            }
                            IconButton(
                                onClick = { clipboard.setText(AnnotatedString(pkg.sha256)) },
                                modifier = Modifier.testTag("copy_sha256_button")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy SHA-256", modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("MD5", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(pkg.md5, style = MonoTextStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)

                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = uiState.expectedChecksumInput,
                            onValueChange = onExpectedChecksumChange,
                            label = { Text("Compare Expected SHA-256 or MD5") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("expected_checksum_input")
                        )

                        val expectedClean = uiState.expectedChecksumInput.trim().lowercase()
                        if (expectedClean.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            val matched = expectedClean == pkg.sha256.lowercase() || expectedClean == pkg.md5.lowercase()
                            StatusBadge(
                                label = if (matched) "CHECKSUM MATCH VERIFIED" else "CHECKSUM MISMATCH",
                                accentColor = if (matched) SignalEmerald else SignalCrimson
                            )
                        }
                    }
                }
            }

            // Cryptographic Signature & OEM Key Verification Card
            item {
                val sig = pkg.signatureReport
                val sigColor = when (sig?.status) {
                    com.example.engine.SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY -> SignalEmerald
                    com.example.engine.SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY -> SignalCyan
                    com.example.engine.SignatureVerificationStatus.UNSIGNED -> SignalAmber
                    com.example.engine.SignatureVerificationStatus.HASH_MISMATCH,
                    com.example.engine.SignatureVerificationStatus.INVALID_SIGNATURE,
                    com.example.engine.SignatureVerificationStatus.KEY_MISMATCH -> SignalCrimson
                    null -> SignalAmber
                }
                val sigLabel = when (sig?.status) {
                    com.example.engine.SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY -> "OEM / PINNED KEY VERIFIED"
                    com.example.engine.SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY -> "SIGNED (EMBEDDED CERT)"
                    com.example.engine.SignatureVerificationStatus.UNSIGNED -> "UNSIGNED"
                    com.example.engine.SignatureVerificationStatus.HASH_MISMATCH -> "HASH MISMATCH"
                    com.example.engine.SignatureVerificationStatus.INVALID_SIGNATURE -> "INVALID SIGNATURE"
                    com.example.engine.SignatureVerificationStatus.KEY_MISMATCH -> "OEM KEY MISMATCH"
                    null -> "NOT VERIFIED"
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, sigColor.copy(alpha = 0.45f)),
                    modifier = Modifier.testTag("signature_verification_card")
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Signature & OEM Key Verifier", style = MaterialTheme.typography.titleMedium)
                            StatusBadge(label = sigLabel, accentColor = sigColor)
                        }
                        Spacer(Modifier.height(8.dp))
                        if (sig != null) {
                            Text(
                                text = sig.details,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            TelemetryMetricRow("Scheme", sig.signatureScheme)
                            sig.algorithm?.let { TelemetryMetricRow("Algorithm", it) }
                            sig.matchedKeyLabel?.let { TelemetryMetricRow("Matched Key", it, valueColor = SignalEmerald) }
                            sig.signerSubject?.let { TelemetryMetricRow("Signer Subject", it) }
                            sig.publicKeyFingerprintSha256?.let { TelemetryMetricRow("Public Key SHA-256", it) }
                            if (sig.entriesVerifiedCount > 0) {
                                TelemetryMetricRow("Verified Entries", "${sig.entriesVerifiedCount} file(s)")
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(10.dp))

                        OutlinedTextField(
                            value = uiState.pinnedKeyFingerprintInput,
                            onValueChange = onPinnedKeyFingerprintChange,
                            label = { Text("Pin Expected OEM Public Key SHA-256") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pinned_oem_key_input")
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { keyPickerLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("import_oem_key_button")
                            ) {
                                Text("Import OEM .pem/.cer")
                            }
                            if (uiState.pinnedOemKey != null || uiState.pinnedKeyFingerprintInput.isNotBlank()) {
                                OutlinedButton(
                                    onClick = onClearPinnedOemKey,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("clear_oem_key_button")
                                ) {
                                    Text("Clear Pin")
                                }
                            }
                        }
                    }
                }
            }

            // Binary / Archive Header Details
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Binary & Archive Breakdown", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))

                        pkg.bootImageHeader?.let { boot ->
                            TelemetryMetricRow("Header Version", "Boot Image v${boot.headerVersion}")
                            TelemetryMetricRow("Page Size", "${boot.pageSize} bytes")
                            TelemetryMetricRow("Kernel Size", formatByteSize(boot.kernelSize))
                            TelemetryMetricRow("Ramdisk Size", formatByteSize(boot.ramdiskSize))
                            boot.osVersion?.let { TelemetryMetricRow("Embedded OS Ver", it) }
                            boot.securityPatchLevel?.let { TelemetryMetricRow("Security Patch", it) }
                            boot.boardName?.let { TelemetryMetricRow("Board Name", it) }
                            boot.cmdline?.let { TelemetryMetricRow("Cmdline", it) }
                        }

                        pkg.payloadHeader?.let { payload ->
                            TelemetryMetricRow("Payload Format", "CrAU v${payload.formatVersion}")
                            TelemetryMetricRow("Manifest Size", formatByteSize(payload.manifestSize))
                            TelemetryMetricRow("Metadata Sig Size", "${payload.metadataSignatureSize} B")
                        }

                        pkg.sparseHeader?.let { sparse ->
                            TelemetryMetricRow("Sparse Version", "v${sparse.majorVersion}.${sparse.minorVersion}")
                            TelemetryMetricRow("Block Size", "${sparse.blockSize} B")
                            TelemetryMetricRow("Total Chunks", "${sparse.totalChunks}")
                            TelemetryMetricRow("Expanded Raw Size", formatByteSize(sparse.expandedSizeBytes))
                        }

                        pkg.zipSummary?.let { zip ->
                            TelemetryMetricRow("ZIP Entries", "${zip.totalEntries} file(s)")
                            TelemetryMetricRow("payload.bin", if (zip.hasPayloadBin) "Present (A/B OTA)" else "Absent")
                            TelemetryMetricRow("updater-script", if (zip.hasUpdaterScript) "Present (Recovery)" else "Absent")
                            TelemetryMetricRow("AnyKernel3", if (zip.hasAnyKernelScript) "Present" else "Absent")
                            if (zip.imageFiles.isNotEmpty()) {
                                TelemetryMetricRow("Embedded Images", zip.imageFiles.joinToString(", "))
                            }
                        }

                        if (pkg.extractedMetadata.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Spacer(Modifier.height(8.dp))
                            Text("Extracted Package Metadata", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            pkg.extractedMetadata.entries.take(10).forEach { (k, v) ->
                                TelemetryMetricRow(k, v)
                            }
                        }
                    }
                }
            }

            pkg.fastbootBundlePlan?.let { plan ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(
                            1.dp,
                            if (plan.isExtractedOnDisk) SignalEmerald.copy(alpha = 0.5f) else SignalCyan.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier.testTag("tgz_bundle_plan_card")
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Fastboot .tgz Bundle Plan", style = MaterialTheme.typography.titleMedium)
                                StatusBadge(
                                    label = if (plan.isExtractedOnDisk) "EXTRACTED READY" else "NEEDS EXTRACTION",
                                    accentColor = if (plan.isExtractedOnDisk) SignalEmerald else SignalAmber
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            plan.scriptName?.let { TelemetryMetricRow("Flash Script", it) }
                            plan.targetCodename?.let { TelemetryMetricRow("Script Codename", it) }
                            TelemetryMetricRow("Partition Steps", "${plan.steps.size} image(s)")
                            if (plan.skippedUnsafeCommands.isNotEmpty()) {
                                Text(
                                    text = "Safety note: ${plan.skippedUnsafeCommands.size} bootloader-lock command(s) in script will be automatically skipped.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SignalAmber
                                )
                            }

                            if (!plan.isExtractedOnDisk) {
                                Spacer(Modifier.height(10.dp))
                                Button(
                                    onClick = onExtractTgzArchive,
                                    enabled = !uiState.isExtractingTgz,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("extract_tgz_button")
                                ) {
                                    Icon(Icons.Rounded.Unarchive, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Extract .tgz for Fastboot Flashing")
                                }
                            } else {
                                Spacer(Modifier.height(8.dp))
                                plan.steps.take(12).forEachIndexed { idx, step ->
                                    TelemetryMetricRow(
                                        label = "${idx + 1}. ${step.partitionName}",
                                        value = "${step.imageFileName} (${formatByteSize(step.sizeBytes)})"
                                    )
                                }
                                if (plan.steps.size > 12) {
                                    Text(
                                        text = "+ ${plan.steps.size - 12} more partition image(s)...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Package Compatibility Report
            uiState.packageCompatibility?.let { report ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(
                            1.dp,
                            if (report.overallPassed) SignalEmerald.copy(alpha = 0.45f) else SignalCrimson.copy(alpha = 0.45f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Package vs Target Matrix", style = MaterialTheme.typography.titleMedium)
                                StatusBadge(
                                    label = if (report.overallPassed) "COMPATIBLE" else "MISMATCH",
                                    accentColor = if (report.overallPassed) SignalEmerald else SignalCrimson
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            report.items.forEach { itemCheck ->
                                val color = when (itemCheck.state) {
                                    CheckState.PASS -> SignalEmerald
                                    CheckState.WARN -> SignalAmber
                                    CheckState.FAIL -> SignalCrimson
                                }
                                val icon = when (itemCheck.state) {
                                    CheckState.PASS -> Icons.Rounded.CheckCircle
                                    CheckState.WARN -> Icons.Rounded.Warning
                                    CheckState.FAIL -> Icons.Rounded.Error
                                }
                                Row(
                                    modifier = Modifier.padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(icon, contentDescription = itemCheck.title, tint = color, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(itemCheck.title, style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            itemCheck.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onNavigateToFlasher,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("proceed_to_flasher_button")
                            ) {
                                Text("Open in Flasher & Nandroid Workbench")
                            }
                        }
                    }
                }
            }
        }
    }
}
