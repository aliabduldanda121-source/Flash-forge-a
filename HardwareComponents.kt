package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.SupportedDeviceEntity
import com.example.domain.CheckState
import com.example.domain.EligibilityStatus
import com.example.domain.FlashingEligibilityResult
import com.example.model.ConsoleLogEntry
import com.example.model.LocalDeviceTelemetry
import com.example.model.LogLevel
import com.example.ui.theme.MonoTextStyle
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import java.util.Locale

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return String.format(Locale.US, if (idx <= 1) "%.0f %s" else "%.2f %s", value, units[idx])
}

@Composable
fun StatusBadge(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = accentColor.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun TelemetryMetricRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    monospace: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = if (monospace) MonoTextStyle else MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
fun EligibilityGateCard(
    eligibility: FlashingEligibilityResult?,
    onOpenSupportedDb: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = when (eligibility?.status) {
        EligibilityStatus.ELIGIBLE -> SignalEmerald
        EligibilityStatus.BLOCKED -> SignalCrimson
        null -> SignalAmber
    }
    val statusLabel = when (eligibility?.status) {
        EligibilityStatus.ELIGIBLE -> "VERIFIED ELIGIBLE"
        EligibilityStatus.BLOCKED -> "FLASHING BLOCKED"
        null -> "AWAITING TARGET"
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("eligibility_gate_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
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
                        imageVector = when (eligibility?.status) {
                            EligibilityStatus.ELIGIBLE -> Icons.Rounded.VerifiedUser
                            EligibilityStatus.BLOCKED -> Icons.Rounded.Error
                            null -> Icons.Rounded.Shield
                        },
                        contentDescription = "Compatibility Gate Status",
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Device Compatibility Gate",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                StatusBadge(label = statusLabel, accentColor = accent)
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = eligibility?.summaryMessage
                    ?: "Connect a Fastboot USB OTG device or switch to Local Device mode to verify model number and Android version against the Supported Devices Database.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (eligibility != null) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                eligibility.checks.forEach { check ->
                    val checkColor = when (check.state) {
                        CheckState.PASS -> SignalEmerald
                        CheckState.WARN -> SignalAmber
                        CheckState.FAIL -> SignalCrimson
                    }
                    val icon = when (check.state) {
                        CheckState.PASS -> Icons.Rounded.CheckCircle
                        CheckState.WARN -> Icons.Rounded.Warning
                        CheckState.FAIL -> Icons.Rounded.Error
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = check.title,
                            tint = checkColor,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = check.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = check.actual,
                                    style = MonoTextStyle,
                                    color = checkColor
                                )
                            }
                            Text(
                                text = check.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onOpenSupportedDb,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("open_supported_db_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Browse Supported Devices",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Supported Devices DB")
                }
            }
        }
    }
}

@Composable
fun ProtocolConsoleCard(
    logs: List<ConsoleLogEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var selectedFilter by remember { mutableStateOf<LogLevel?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }

    val filteredLogs = remember(logs, selectedFilter, searchQuery) {
        logs.filter { entry ->
            val matchesLevel = selectedFilter == null || entry.level == selectedFilter
            val matchesQuery = searchQuery.isBlank() ||
                entry.message.contains(searchQuery, ignoreCase = true) ||
                entry.tag.contains(searchQuery, ignoreCase = true)
            matchesLevel && matchesQuery
        }
    }

    val protocolCount = remember(logs) { logs.count { it.level == LogLevel.PROTOCOL } }
    val successCount = remember(logs) { logs.count { it.level == LogLevel.SUCCESS } }
    val errorCount = remember(logs) { logs.count { it.level == LogLevel.ERROR || it.level == LogLevel.WARN } }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("protocol_console_card"),
        colors = CardDefaults.cardColors(containerColor = TerminalSurface),
        border = BorderStroke(1.dp, TerminalBorder)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(SignalEmerald, androidx.compose.foundation.shape.CircleShape)
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = "Live Protocol Console",
                        tint = SignalCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text(
                            text = "Diagnostic & Protocol Log",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White
                        )
                        Text(
                            text = "${logs.size} events • $protocolCount pkt • $successCount ok • $errorCount alert",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF7D93AC)
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = { showSearch = !showSearch },
                        modifier = Modifier.testTag("toggle_log_search_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Search logs",
                            tint = if (showSearch) SignalCyan else Color(0xFF94A8BE),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            val text = filteredLogs.joinToString("\n") {
                                "[${it.timestamp}] [${it.level.name}] [${it.tag}] ${it.message}"
                            }
                            clipboard.setText(AnnotatedString(text))
                        },
                        modifier = Modifier.testTag("copy_console_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy console logs",
                            tint = Color(0xFF94A8BE),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            val report = buildString {
                                appendLine("=== FlashForge Diagnostic Session Log ===")
                                appendLine("Total Events: ${logs.size}")
                                appendLine()
                                logs.forEach {
                                    appendLine("[${it.timestamp}] [${it.level.name}] [${it.tag}] ${it.message}")
                                }
                            }
                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_SUBJECT, "FlashForge Diagnostic Log")
                                putExtra(android.content.Intent.EXTRA_TEXT, report)
                            }
                            context.startActivity(
                                android.content.Intent.createChooser(shareIntent, "Export FlashForge Log")
                            )
                        },
                        modifier = Modifier.testTag("export_console_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = "Export diagnostic log",
                            tint = SignalCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.testTag("clear_console_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Clear console logs",
                            tint = Color(0xFF94A8BE),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Filter log messages or tags...", color = Color(0xFF64748B)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("log_search_input")
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val filters: List<Pair<String, LogLevel?>> = listOf(
                    "ALL (${logs.size})" to null,
                    "FASTBOOT ($protocolCount)" to LogLevel.PROTOCOL,
                    "OK ($successCount)" to LogLevel.SUCCESS,
                    "WARN" to LogLevel.WARN,
                    "ERR" to LogLevel.ERROR
                )
                filters.forEach { (label, level) ->
                    val active = selectedFilter == level
                    val chipColor = when (level) {
                        null -> SignalCyan
                        LogLevel.PROTOCOL -> SignalCyan
                        LogLevel.SUCCESS -> SignalEmerald
                        LogLevel.WARN -> SignalAmber
                        LogLevel.ERROR -> SignalCrimson
                        LogLevel.INFO -> Color(0xFFCBD5E1)
                    }
                    Surface(
                        onClick = { selectedFilter = level },
                        shape = RoundedCornerShape(6.dp),
                        color = if (active) chipColor.copy(alpha = 0.22f) else Color(0xFF0E1722),
                        border = BorderStroke(
                            1.dp,
                            if (active) chipColor else TerminalBorder
                        )
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) chipColor else Color(0xFF94A8BE),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = TerminalBorder)
            Spacer(Modifier.height(8.dp))

            if (filteredLogs.isEmpty()) {
                Text(
                    text = if (logs.isEmpty()) "No protocol events recorded yet." else "No log entries match the active filter.",
                    style = MonoTextStyle,
                    color = Color(0xFF64748B)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = 280.dp)
                ) {
                    items(filteredLogs.asReversed(), key = { it.id }) { entry ->
                        val lineColor = when (entry.level) {
                            LogLevel.INFO -> Color(0xFFCBD5E1)
                            LogLevel.SUCCESS -> SignalEmerald
                            LogLevel.WARN -> SignalAmber
                            LogLevel.ERROR -> SignalCrimson
                            LogLevel.PROTOCOL -> SignalCyan
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF0B1119),
                            border = BorderStroke(0.5.dp, lineColor.copy(alpha = 0.25f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(18.dp)
                                        .background(lineColor, RoundedCornerShape(2.dp))
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "[${entry.tag}]",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = lineColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = entry.timestamp,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF64748B)
                                        )
                                    }
                                    Text(
                                        text = entry.message,
                                        style = MonoTextStyle,
                                        color = Color(0xFFE2E8F0)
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

@Composable
fun DangerConfirmDialog(
    title: String,
    description: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = "Warning",
                tint = SignalAmber
            )
        },
        title = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Text(text = description, style = MaterialTheme.typography.bodyMedium)
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SignalCrimson,
                    contentColor = Color.White
                ),
                modifier = Modifier.testTag("confirm_danger_action_button")
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_danger_action_button")
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun SupportedDevicesDialog(
    devices: List<SupportedDeviceEntity>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    localDevice: LocalDeviceTelemetry?,
    onRegisterCustomDevice: (String, String, String, Int, Int, String) -> Unit,
    onDismiss: () -> Unit
) {
    var showRegisterForm by remember { mutableStateOf(false) }
    var customName by remember(localDevice) {
        mutableStateOf("${localDevice?.manufacturer.orEmpty()} ${localDevice?.modelNumber.orEmpty()}".trim())
    }
    var customModel by remember(localDevice) { mutableStateOf(localDevice?.modelNumber.orEmpty()) }
    var customCodename by remember(localDevice) { mutableStateOf(localDevice?.deviceCodename.orEmpty()) }
    var customMinSdk by remember { mutableStateOf((localDevice?.sdkInt ?: 30).coerceAtMost(35).toString()) }
    var customMaxSdk by remember { mutableStateOf("36") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Supported Devices Database",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "${devices.size} verified profile(s) in Room SQLite",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close Supported Devices Dialog")
                    }
                }

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search model, codename, OEM...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_supported_devices_input")
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = { showRegisterForm = !showRegisterForm },
                        modifier = Modifier.testTag("toggle_register_device_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (showRegisterForm) "Hide Registration Form" else "Register Custom Profile")
                    }
                }

                AnimatedVisibility(visible = showRegisterForm) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Add Verified Device Profile", style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = customName,
                                onValueChange = { customName = it },
                                label = { Text("Marketing Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = customModel,
                                    onValueChange = { customModel = it },
                                    label = { Text("Model Number") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = customCodename,
                                    onValueChange = { customCodename = it },
                                    label = { Text("Codename") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = customMinSdk,
                                    onValueChange = { customMinSdk = it },
                                    label = { Text("Min API") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = customMaxSdk,
                                    onValueChange = { customMaxSdk = it },
                                    label = { Text("Max API") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Button(
                                onClick = {
                                    val minS = customMinSdk.toIntOrNull() ?: 30
                                    val maxS = customMaxSdk.toIntOrNull() ?: 36
                                    if (customModel.isNotBlank() && customCodename.isNotBlank()) {
                                        onRegisterCustomDevice(
                                            customName,
                                            customModel,
                                            customCodename,
                                            minS,
                                            maxS,
                                            "FASTBOOT"
                                        )
                                        showRegisterForm = false
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("save_custom_device_button")
                            ) {
                                Text("Save to Supported Devices DB")
                            }
                        }
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    items(devices, key = { it.id }) { dev ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = dev.marketingName,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StatusBadge(
                                        label = dev.flashProtocol,
                                        accentColor = if (dev.flashProtocol == "ODIN_HEIMDALL") SignalAmber else SignalCyan
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Model: ${dev.modelNumber}  |  Codename: ${dev.codename}",
                                    style = MonoTextStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Android ${dev.minAndroidVersion}–${dev.maxAndroidVersion} (API ${dev.minAndroidSdk}–${dev.maxAndroidSdk}) • ${if (dev.supportsAbUpdates) "A/B" else "A-only"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
