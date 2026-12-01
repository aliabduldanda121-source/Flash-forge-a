package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.NandroidBackupEntity
import com.example.domain.EligibilityStatus
import com.example.model.PackageFormat
import com.example.model.TargetMode
import com.example.ui.components.DangerConfirmDialog
import com.example.ui.components.EligibilityGateCard
import com.example.ui.components.FlashingSafetyCheckCard
import com.example.ui.components.MultiStageFlashTrackerCard
import com.example.ui.components.ProtocolConsoleCard
import com.example.ui.components.StatusBadge
import com.example.ui.components.formatByteSize
import com.example.ui.theme.MonoTextStyle
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.viewmodel.FlashForgeUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val COMMON_PARTITIONS = listOf(
    "boot", "init_boot", "vendor_boot", "recovery", "dtbo", "vbmeta", "super"
)

private val BACKUP_PARTITIONS = listOf(
    "boot", "init_boot", "dtbo", "vendor_boot", "vbmeta", "recovery"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlasherScreen(
    uiState: FlashForgeUiState,
    backups: List<NandroidBackupEntity>,
    onSelectPartition: (String) -> Unit,
    onAutoBackupChange: (Boolean) -> Unit,
    onToggleBackupPartition: (String) -> Unit,
    onRequireVerifiedSignatureChange: (Boolean) -> Unit,
    onCreateManualNandroidBackup: () -> Unit,
    onQueueTwrpAutoBackup: (String?) -> Unit,
    onInitiateFlash: () -> Unit,
    onVerifyBackup: (NandroidBackupEntity) -> Unit,
    onRestoreBackup: (NandroidBackupEntity) -> Unit,
    onDeleteBackup: (Int) -> Unit,
    onFastbootCommand: (String) -> Unit,
    onClearLogs: () -> Unit,
    onDismissFlashSession: () -> Unit,
    onRunSafetyCheck: () -> Unit,
    onExtractTgzArchive: () -> Unit,
    onOpenSupportedDb: () -> Unit,
    onNavigateToInspector: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingFlashConfirm by remember { mutableStateOf(false) }
    var pendingRestoreBackup by remember { mutableStateOf<NandroidBackupEntity?>(null) }
    var pendingFastbootCmd by remember { mutableStateOf<String?>(null) }
    var twrpRomPathInput by remember { mutableStateOf("/sdcard/Download/custom_rom.zip") }

    val eligibility = uiState.eligibilityResult
    val gatePassed = eligibility?.status == EligibilityStatus.ELIGIBLE && eligibility.canInitiateFlash
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.US) }

    if (pendingFlashConfirm) {
        val pkgName = uiState.selectedPackage?.fileName ?: "Selected Image"
        val backupNotice = if (uiState.autoBackupBeforeFlash && uiState.targetMode == TargetMode.LOCAL_DEVICE) {
            "FlashForge will automatically create & SHA-256 verify a Nandroid backup (${uiState.backupPartitionsSelection.joinToString(", ")}) BEFORE flashing."
        } else {
            "Ensure you have an existing Nandroid or stock boot backup before writing to '${uiState.selectedPartition}'."
        }
        DangerConfirmDialog(
            title = "Confirm Partition Flash",
            description = "Target: ${eligibility?.matchedDevice?.marketingName ?: "Target Device"}\n" +
                "Partition: ${uiState.selectedPartition}\n" +
                "File: $pkgName\n\n$backupNotice",
            confirmLabel = "Flash Partition",
            onConfirm = {
                pendingFlashConfirm = false
                onInitiateFlash()
            },
            onDismiss = { pendingFlashConfirm = false }
        )
    }

    pendingRestoreBackup?.let { backup ->
        DangerConfirmDialog(
            title = "Restore Nandroid Backup",
            description = "Boot-Failure Rescue will verify SHA-256 checksums and restore:\n" +
                "${backup.partitionsCsv}\nfrom '${backup.backupName}' onto ${
                    if (uiState.targetMode == TargetMode.USB_OTG_FASTBOOT) "the connected USB Fastboot device"
                    else "this smartphone"
                }.",
            confirmLabel = "Restore Now",
            onConfirm = {
                val target = backup
                pendingRestoreBackup = null
                onRestoreBackup(target)
            },
            onDismiss = { pendingRestoreBackup = null }
        )
    }

    pendingFastbootCmd?.let { cmd ->
        DangerConfirmDialog(
            title = "Execute Fastboot Command",
            description = "Send raw Fastboot command '$cmd' to connected USB target?",
            confirmLabel = "Execute",
            onConfirm = {
                val targetCmd = cmd
                pendingFastbootCmd = null
                onFastbootCommand(targetCmd)
            },
            onDismiss = { pendingFastbootCmd = null }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Multi-Stage Partition Flash & Fastboot Diagnostics Tracker
        uiState.flashSession?.let { session ->
            item {
                MultiStageFlashTrackerCard(
                    session = session,
                    onDismiss = onDismissFlashSession
                )
            }
        } ?: run {
            if (uiState.isOperationRunning) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        border = BorderStroke(1.dp, SignalCyan)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(uiState.operationLabel, style = MaterialTheme.typography.titleSmall)
                                if (uiState.operationThroughput.isNotBlank()) {
                                    Text(uiState.operationThroughput, style = MonoTextStyle, color = SignalCyan)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { uiState.operationProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        // 1. Pre-Flash Device Model & Android Version Gate
        item {
            EligibilityGateCard(
                eligibility = eligibility,
                onOpenSupportedDb = onOpenSupportedDb
            )
        }

        // 1b. Pre-Flash Safety Check (Battery, Storage, Lock Policy, Signature & Format)
        item {
            FlashingSafetyCheckCard(
                report = uiState.safetyReport,
                onRerunCheck = onRunSafetyCheck
            )
        }

        // 2. Automatic Pre-Flash Nandroid Backup Policy Card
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Backup,
                                contentDescription = "Nandroid Backup",
                                tint = SignalEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("Pre-Flash Nandroid Backup", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Auto-snapshot partitions before ROM flash",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = uiState.autoBackupBeforeFlash,
                            onCheckedChange = onAutoBackupChange,
                            modifier = Modifier.testTag("auto_nandroid_switch")
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Partitions included in Nandroid snapshot:",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        BACKUP_PARTITIONS.forEach { part ->
                            FilterChip(
                                selected = uiState.backupPartitionsSelection.contains(part),
                                onClick = { onToggleBackupPartition(part) },
                                label = { Text(part) }
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    val isRooted = uiState.localDevice?.isRootAvailable == true
                    if (isRooted) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onCreateManualNandroidBackup,
                                enabled = !uiState.isOperationRunning,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("create_nandroid_now_button")
                            ) {
                                Text("Snapshot Partitions Now")
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("TWRP / OrangeFox Full Nandroid + ZIP Script", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = twrpRomPathInput,
                            onValueChange = { twrpRomPathInput = it },
                            label = { Text("ROM ZIP path for Recovery") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = { onQueueTwrpAutoBackup(twrpRomPathInput.takeIf { it.isNotBlank() }) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("queue_twrp_script_button")
                        ) {
                            Text("Queue Auto-Backup + Flash OpenRecoveryScript")
                        }
                    } else {
                        Text(
                            text = "Note: Direct on-device block backup requires root (su). In USB OTG Fastboot mode, Fastboot is write-only—keep a saved boot/init_boot snapshot or stock image below for instant bootloop rescue.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 3. Partition Flash Workbench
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
                        Text("Partition Flashing Workbench", style = MaterialTheme.typography.titleMedium)
                        StatusBadge(
                            label = if (uiState.targetMode == TargetMode.USB_OTG_FASTBOOT) "USB OTG" else "LOCAL",
                            accentColor = SignalCyan
                        )
                    }
                    Spacer(Modifier.height(8.dp))

                    val pkg = uiState.selectedPackage
                    if (pkg == null) {
                        Text(
                            text = "No ROM or partition image selected yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onNavigateToInspector,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                        ) {
                            Text("Select Image in Inspector")
                        }
                    } else {
                        Text("Selected Image: ${pkg.fileName} (${formatByteSize(pkg.fileSizeBytes)})", style = MaterialTheme.typography.bodyMedium)

                        val tgzPlan = pkg.fastbootBundlePlan
                        if (pkg.format == PackageFormat.FASTBOOT_TGZ_ARCHIVE && tgzPlan != null) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (tgzPlan.isExtractedOnDisk) SignalEmerald.copy(alpha = 0.5f) else SignalAmber.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = if (tgzPlan.isExtractedOnDisk) {
                                            "Extracted .tgz Bundle Ready: ${tgzPlan.steps.size} partition(s) (${tgzPlan.scriptName ?: "auto"})"
                                        } else {
                                            "Archive contains ${tgzPlan.steps.size} Fastboot partition(s). Extract before flashing."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (tgzPlan.isExtractedOnDisk) SignalEmerald else SignalAmber
                                    )
                                    if (!tgzPlan.isExtractedOnDisk) {
                                        Spacer(Modifier.height(8.dp))
                                        if (uiState.isExtractingTgz) {
                                            LinearProgressIndicator(
                                                progress = { uiState.tgzExtractionProgress },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(uiState.tgzExtractionLabel, style = MonoTextStyle, color = SignalCyan)
                                        } else {
                                            OutlinedButton(
                                                onClick = onExtractTgzArchive,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("flasher_extract_tgz_button")
                                            ) {
                                                Icon(Icons.Rounded.Unarchive, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Extract .tgz for Fastboot")
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(Modifier.height(8.dp))
                            Text("Target Partition", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                COMMON_PARTITIONS.forEach { part ->
                                    FilterChip(
                                        selected = uiState.selectedPartition == part,
                                        onClick = { onSelectPartition(part) },
                                        label = { Text(part) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = uiState.selectedPartition,
                                onValueChange = onSelectPartition,
                                label = { Text("Custom Partition Name (e.g. boot_a, vbmeta)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("partition_name_input")
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        val sigReport = pkg.signatureReport
                        val sigPassed = uiState.isSignatureGateSatisfied
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Strict OEM Signature Gate", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = sigReport?.details ?: "Verify package signature & hash before flash",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (sigPassed) SignalEmerald else SignalCrimson
                                )
                            }
                            Switch(
                                checked = uiState.requireVerifiedSignature,
                                onCheckedChange = onRequireVerifiedSignatureChange,
                                modifier = Modifier.testTag("strict_signature_switch")
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    val safetyPassed = uiState.safetyReport?.canProceed != false
                    val canStartFlash = gatePassed && pkg != null && uiState.isSignatureGateSatisfied && safetyPassed && !uiState.isOperationRunning && !uiState.isExtractingTgz
                    val tgzStepsCount = pkg?.fastbootBundlePlan?.takeIf { it.isExtractedOnDisk }?.steps?.size
                    Button(
                        onClick = { pendingFlashConfirm = true },
                        enabled = canStartFlash,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (canStartFlash) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("initiate_flash_button")
                    ) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                !gatePassed -> "Blocked by Device Compatibility Gate"
                                pkg != null && !uiState.isSignatureGateSatisfied -> "Blocked by Signature / Hash Gate"
                                !safetyPassed -> "Blocked by Pre-Flash Safety Check"
                                tgzStepsCount != null -> "Flash Fastboot .tgz ($tgzStepsCount Partitions)"
                                else -> "Initiate Verified Flash"
                            }
                        )
                    }

                    if (uiState.targetMode == TargetMode.USB_OTG_FASTBOOT && uiState.activeUsbDevice != null) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { pendingFastbootCmd = "set_active:a" },
                                enabled = !uiState.isOperationRunning,
                                modifier = Modifier.weight(1f)
                            ) { Text("Slot A") }
                            OutlinedButton(
                                onClick = { pendingFastbootCmd = "set_active:b" },
                                enabled = !uiState.isOperationRunning,
                                modifier = Modifier.weight(1f)
                            ) { Text("Slot B") }
                            OutlinedButton(
                                onClick = { pendingFastbootCmd = "reboot" },
                                enabled = !uiState.isOperationRunning,
                                modifier = Modifier.weight(1f)
                            ) { Text("Reboot") }
                        }
                    }
                }
            }
        }

        // 4. Boot-Failure Rescue & Nandroid Restoration Vault
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Restore,
                            contentDescription = "Boot-Failure Rescue & Restoration",
                            tint = SignalAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Boot-Failure Rescue & Nandroid Restore", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Restore pre-flash partitions via Root or USB OTG Fastboot if a new ROM fails to boot.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    if (backups.isEmpty()) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = SignalAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "No Nandroid snapshots stored yet. Enable Pre-Flash Backup above or take a snapshot on a rooted device before flashing.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        backups.forEach { backup ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = backup.backupName,
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusBadge(
                                            label = if (backup.isVerified) "SHA-256 OK" else "UNVERIFIED",
                                            accentColor = if (backup.isVerified) SignalEmerald else SignalAmber
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "${backup.deviceModel} (${backup.deviceCodename}) • Android ${backup.androidVersion} • ${dateFormat.format(Date(backup.createdAtMillis))}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "Partitions: ${backup.partitionsCsv} (${formatByteSize(backup.totalSizeBytes)})",
                                        style = MonoTextStyle,
                                        color = SignalCyan
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedButton(
                                            onClick = { onVerifyBackup(backup) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .testTag("verify_backup_${backup.id}")
                                        ) {
                                            Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Verify")
                                        }
                                        Button(
                                            onClick = { pendingRestoreBackup = backup },
                                            enabled = gatePassed && !uiState.isOperationRunning,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = SignalAmber,
                                                contentColor = Color.Black
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .testTag("restore_backup_${backup.id}")
                                        ) {
                                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Restore")
                                        }
                                        IconButton(
                                            onClick = { onDeleteBackup(backup.id) },
                                            modifier = Modifier.testTag("delete_backup_${backup.id}")
                                        ) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Delete backup",
                                                tint = SignalCrimson
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Live Protocol Console
        item {
            ProtocolConsoleCard(
                logs = uiState.consoleLogs,
                onClear = onClearLogs
            )
        }
    }
}
