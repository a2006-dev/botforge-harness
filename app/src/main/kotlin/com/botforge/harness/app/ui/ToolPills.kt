package com.botforge.harness.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun ToolPillRow(
    callId: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenInspector: () -> Unit,
) {
    val store = LocalChatStore.current
    val call = store.toolCallsById[callId] ?: return
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .widthIn(max = 420.dp)
                .background(colors.surfaceElevated, RoundedCornerShape(16.dp))
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(16.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolStatusIcon(call.status)
            Spacer(Modifier.width(8.dp))
            Text(
                text = pillLabel(call),
                color = colors.textSecondary,
                style = BotForgeType.metric,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .widthIn(max = 460.dp)
                    .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                    .padding(10.dp),
            ) {
                Text("input", color = colors.textMuted, style = BotForgeType.monoSmall)
                Text(
                    text = truncateLines(call.inputSummary, 6),
                    color = colors.textSecondary,
                    style = BotForgeType.mono,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(8.dp))
                Text("output", color = colors.textMuted, style = BotForgeType.monoSmall)
                Text(
                    text = if (call.output.isBlank()) "…" else truncateLines(call.output, 12),
                    color = colors.textPrimary,
                    style = BotForgeType.mono,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { copyToClipboard(context, call.name, call.output) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy output",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    TextButton(onClick = onOpenInspector) {
                        Text("Open in Inspector", color = colors.accent)
                    }
                }
            }
        }
    }
}

@Composable
fun ToolGroupPillRow(
    callIds: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    childExpandedId: String?,
    onToggleChild: (String) -> Unit,
    onOpenInspector: (String) -> Unit,
) {
    val store = LocalChatStore.current
    val calls = callIds.mapNotNull { store.toolCallsById[it] }
    if (calls.isEmpty()) return
    val colors = LocalBotForgeColors.current
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    val running = calls.any { it.status == ToolStatus.RUNNING }
    val totalMs = calls.sumOf { it.durationMs ?: 0L }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .widthIn(max = 420.dp)
                .background(colors.surfaceElevated, RoundedCornerShape(16.dp))
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(16.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                )
            } else {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = colors.success,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Used ${calls.size} tools · ${formatDuration(totalMs)}",
                color = colors.textSecondary,
                style = BotForgeType.metric,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.padding(start = 12.dp, top = 4.dp)) {
                calls.forEach { call ->
                    ToolPillRow(
                        callId = call.callId,
                        expanded = childExpandedId == call.callId,
                        onToggle = { onToggleChild(call.callId) },
                        onOpenInspector = { onOpenInspector(call.callId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolStatusIcon(status: ToolStatus) {
    val colors = LocalBotForgeColors.current
    when (status) {
        ToolStatus.RUNNING -> CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = colors.accent,
        )
        ToolStatus.SUCCESS -> Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = colors.success,
            modifier = Modifier.size(16.dp),
        )
        ToolStatus.FAILURE -> Icon(
            imageVector = Icons.Default.Error,
            contentDescription = null,
            tint = colors.danger,
            modifier = Modifier.size(16.dp),
        )
        ToolStatus.DENIED -> Icon(
            imageVector = Icons.Default.Error,
            contentDescription = null,
            tint = colors.warning,
            modifier = Modifier.size(16.dp),
        )
    }
}

private fun pillLabel(call: UiToolCall): String {
    val duration = call.durationMs?.let { " · ${formatDuration(it)}" } ?: ""
    val prefix = if (call.readOnly) "Used read-only tool " else "Used tool "
    return prefix + call.name + duration
}
