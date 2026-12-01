package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.FastbootErrorInfo
import com.example.model.FlashSessionProgress
import com.example.model.FlashStage
import com.example.model.PartitionFlashTask
import com.example.model.PartitionTaskStatus
import com.example.ui.theme.MonoTextStyle
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import kotlin.math.roundToInt

@Composable
fun MultiStageFlashTrackerCard(
    session: FlashSessionProgress,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderAccent = when {
        !session.isFinished -> SignalCyan
        session.sessionSucceeded -> SignalEmerald
        else -> SignalCrimson
    }
    val sessionBadgeLabel = when {
        !session.isFinished -> "ACTIVE"
        session.sessionSucceeded -> "COMPLETED"
        else -> "FAILED"
    }

    val focusedTask = session.tasks.getOrNull(session.activeTaskIndex)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("multi_stage_flash_tracker"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.5.dp, borderAccent.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Session Header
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
                        imageVector = when {
                            !session.isFinished -> Icons.Rounded.Bolt
                            session.sessionSucceeded -> Icons.Rounded.CheckCircle
                            else -> Icons.Rounded.Error
                        },
                        contentDescription = "Flash session status",
                        tint = borderAccent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session.sessionTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = session.transportLabel,
                                style = MonoTextStyle,
                                color = SignalCyan
                            )
                            Text(
                                text = "• ${session.completedCount}/${session.tasks.size} partition(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(
                        label = sessionBadgeLabel,
                        accentColor = borderAccent
                    )
                    if (session.isFinished) {
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("dismiss_flash_tracker_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss flash session tracker",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Overall Progress Bar
            val overallPct = (session.overallProgress.coerceIn(0f, 1f) * 100f).roundToInt()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Overall Pipeline Progress",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "$overallPct%",
                    style = MonoTextStyle,
                    color = borderAccent
                )
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { session.overallProgress.coerceIn(0f, 1f) },
                color = borderAccent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )

            // 6-Stage Horizontal Pipeline for Focused Partition Task
            if (focusedTask != null) {
                Spacer(Modifier.height(14.dp))
                StagePipelineStrip(task = focusedTask)
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))

            Text(
                text = "Partition Flash Tasks",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                session.tasks.forEach { task ->
                    PartitionTaskRow(task = task)
                }
            }
        }
    }
}

@Composable
private fun StagePipelineStrip(task: PartitionFlashTask) {
    val stages = FlashStage.entries
    val activeIdx = task.currentStage.stepIndex
    val isFailed = task.status == PartitionTaskStatus.FAILED
    val isSucceeded = task.status == PartitionTaskStatus.SUCCEEDED

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                stages.forEachIndexed { idx, stage ->
                    val stageCompleted = isSucceeded || idx < activeIdx
                    val stageFailed = isFailed && idx == activeIdx
                    val stageActive = !isFailed && !isSucceeded && idx == activeIdx

                    val nodeColor = when {
                        stageFailed -> SignalCrimson
                        stageCompleted -> SignalEmerald
                        stageActive -> SignalCyan
                        else -> MaterialTheme.colorScheme.outline
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(62.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(nodeColor.copy(alpha = if (stageActive || stageFailed || stageCompleted) 0.22f else 0.08f))
                                .border(1.5.dp, nodeColor, CircleShape)
                        ) {
                            when {
                                stageFailed -> Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Failed at ${stage.shortLabel}",
                                    tint = SignalCrimson,
                                    modifier = Modifier.size(14.dp)
                                )
                                stageCompleted -> Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Completed ${stage.shortLabel}",
                                    tint = SignalEmerald,
                                    modifier = Modifier.size(14.dp)
                                )
                                else -> Text(
                                    text = "${idx + 1}",
                                    style = MonoTextStyle,
                                    color = nodeColor
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stage.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (stageActive || stageFailed || stageCompleted) nodeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (stageActive) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }

                    if (idx < stages.lastIndex) {
                        val connectorColor = if (stageCompleted) SignalEmerald else MaterialTheme.colorScheme.outlineVariant
                        Box(
                            modifier = Modifier
                                .padding(bottom = 16.dp)
                                .width(14.dp)
                                .height(2.dp)
                                .background(connectorColor)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "[${task.partitionName}] ${task.currentStage.description}",
                style = MaterialTheme.typography.bodySmall,
                color = if (isFailed) SignalCrimson else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PartitionTaskRow(task: PartitionFlashTask) {
    val accent = when (task.status) {
        PartitionTaskStatus.SUCCEEDED -> SignalEmerald
        PartitionTaskStatus.ACTIVE -> SignalCyan
        PartitionTaskStatus.FAILED -> SignalCrimson
        PartitionTaskStatus.PENDING -> MaterialTheme.colorScheme.outline
    }
    val statusText = when (task.status) {
        PartitionTaskStatus.SUCCEEDED -> "OKAY"
        PartitionTaskStatus.ACTIVE -> task.currentStage.shortLabel.uppercase()
        PartitionTaskStatus.FAILED -> "FAILED"
        PartitionTaskStatus.PENDING -> "QUEUED"
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (task.status == PartitionTaskStatus.ACTIVE || task.status == PartitionTaskStatus.FAILED) 1.2.dp else 1.dp,
            color = accent.copy(alpha = if (task.status == PartitionTaskStatus.PENDING) 0.4f else 0.7f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("flash_task_row_${task.partitionName}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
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
                        imageVector = when (task.status) {
                            PartitionTaskStatus.SUCCEEDED -> Icons.Rounded.CheckCircle
                            PartitionTaskStatus.ACTIVE -> Icons.Rounded.Bolt
                            PartitionTaskStatus.FAILED -> Icons.Rounded.Error
                            PartitionTaskStatus.PENDING -> Icons.Rounded.Schedule
                        },
                        contentDescription = "Task status $statusText",
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.partitionName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = task.sourceFileName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    task.fastbootWireCode?.takeIf { it.isNotBlank() }?.let { wire ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalBorder)
                        ) {
                            Text(
                                text = wire,
                                style = MonoTextStyle,
                                color = if (task.status == PartitionTaskStatus.FAILED) SignalCrimson else SignalAmber,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    StatusBadge(label = statusText, accentColor = accent)
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val byteText = if (task.totalBytes > 0L) {
                    "${formatByteSize(task.transferredBytes)} / ${formatByteSize(task.totalBytes)}"
                } else {
                    "Pending"
                }
                Text(
                    text = byteText,
                    style = MonoTextStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (task.throughputLabel.isNotBlank()) {
                    Text(
                        text = task.throughputLabel,
                        style = MonoTextStyle,
                        color = accent
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { task.progressFraction.coerceIn(0f, 1f) },
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
            )

            AnimatedVisibility(visible = task.status == PartitionTaskStatus.FAILED && task.errorInfo != null) {
                task.errorInfo?.let { err ->
                    FastbootErrorDiagnosticsBox(
                        partitionName = task.partitionName,
                        errorInfo = err
                    )
                }
            }
        }
    }
}

@Composable
private fun FastbootErrorDiagnosticsBox(
    partitionName: String,
    errorInfo: FastbootErrorInfo
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = SignalCrimson.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, SignalCrimson.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .testTag("fastboot_error_box_$partitionName")
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Fastboot Error Diagnostic",
                    style = MaterialTheme.typography.labelLarge,
                    color = SignalCrimson
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = SignalCrimson.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, SignalCrimson.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = errorInfo.code,
                        style = MonoTextStyle,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Interface: ${errorInfo.rawMessage}",
                style = MonoTextStyle,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Fix: ${errorInfo.remediation}",
                style = MaterialTheme.typography.bodySmall,
                color = SignalAmber
            )
        }
    }
}
