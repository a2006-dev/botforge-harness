package com.botforge.harness.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale

@Composable
fun InspectorPane(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Inspector",
                color = colors.textPrimary,
                style = BotForgeType.title.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close inspector",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            InspectorTab.entries.forEach { tab ->
                val selected = store.inspectorTab.value == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (selected) colors.surfaceElevated else colors.surface,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { store.inspectorTab.value = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when (tab) {
                            InspectorTab.TOOL_TRACE -> "Tools"
                            InspectorTab.MEMORY -> "Memory"
                            InspectorTab.ARTIFACTS -> "Artifacts"
                        },
                        color = if (selected) colors.accent else colors.textSecondary,
                        style = BotForgeType.metric.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(modifier = Modifier.weight(1f)) {
            when (store.inspectorTab.value) {
                InspectorTab.TOOL_TRACE -> ToolTraceTab()
                InspectorTab.MEMORY -> MemoryTab()
                InspectorTab.ARTIFACTS -> ArtifactsTab()
            }
        }
    }
}

@Composable
private fun ToolTraceTab() {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val calls = store.toolCallsById.values.sortedBy { it.startedAt }
    if (calls.isEmpty()) {
        EmptyState("No tool calls yet")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(calls, key = { it.callId }) { call ->
            val focused = store.focusedToolCallId.value == call.callId
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                    .border(
                        1.dp,
                        if (focused) colors.accent else colors.borderSubtle,
                        RoundedCornerShape(10.dp),
                    )
                    .padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = call.name,
                        color = colors.textPrimary,
                        style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = call.status.name.lowercase(),
                        color = when (call.status) {
                            ToolStatus.RUNNING -> colors.accent
                            ToolStatus.SUCCESS -> colors.success
                            ToolStatus.FAILURE -> colors.danger
                            ToolStatus.DENIED -> colors.warning
                        },
                        style = BotForgeType.metric,
                    )
                }
                if (call.durationMs != null) {
                    Text(
                        text = formatDuration(call.durationMs),
                        color = colors.textMuted,
                        style = BotForgeType.timestamp,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = truncateLines(call.inputSummary, 4),
                    color = colors.textSecondary,
                    style = BotForgeType.mono,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = truncateLines(call.output.ifBlank { "…" }, 12),
                    color = colors.textPrimary,
                    style = BotForgeType.mono,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Composable
private fun MemoryTab() {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    var editingId by remember { mutableStateOf<String?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editContent by remember { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = store.memoryStatus.value.ifBlank { "${store.memories.size} memories" },
                color = colors.textMuted,
                style = BotForgeType.metric,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.refreshMemories() }, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refresh memories",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (store.memories.isEmpty()) {
            EmptyState("No memories stored for this session")
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(store.memories, key = { it.id }) { memory ->
                val highlighted = store.highlightedMemoryIds.contains(memory.id)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                        .border(
                            1.dp,
                            if (highlighted) colors.accent else colors.borderSubtle,
                            RoundedCornerShape(10.dp),
                        )
                        .padding(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = memory.title,
                            color = colors.textPrimary,
                            style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = memory.status,
                            color = colors.textMuted,
                            style = BotForgeType.timestamp,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = memory.content,
                        color = colors.textSecondary,
                        style = BotForgeType.body,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${memory.category} · ${memory.sourceType} · score ${"%.2f".format(memory.confidence)}",
                        color = colors.textMuted,
                        style = BotForgeType.timestamp,
                    )
                    if (editingId == memory.id) {
                        Spacer(Modifier.height(6.dp))
                        ComposerInput(value = editTitle, onValueChange = { editTitle = it }, placeholder = "Title")
                        Spacer(Modifier.height(4.dp))
                        ComposerInput(value = editContent, onValueChange = { editContent = it }, placeholder = "Content")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { editingId = null }) {
                                Text("Cancel", color = colors.textSecondary)
                            }
                            TextButton(onClick = {
                                vm.updateMemory(memory.id, editTitle, editContent, memory.category)
                                editingId = null
                            }) {
                                Text("Save", color = colors.accent)
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = {
                                editingId = memory.id
                                editTitle = memory.title
                                editContent = memory.content
                            }) {
                                Text("Edit", color = colors.accent)
                            }
                            TextButton(onClick = { vm.forgetMemory(memory.id) }) {
                                Text("Forget", color = colors.danger)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtifactsTab() {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val messages = store.messageIds(store.activeSessionId.value).mapNotNull { store.messagesById[it] }
    val codeBlocks = messages.flatMap { message ->
        MdParser.parse(message.text).filterIsInstance<MdBlock.Code>().map { message.id to it }
    }
    val attachments = store.attachments
    val spillArtifacts = messages
        .flatMap { message -> message.toolCalls }
        .mapNotNull { callId -> store.toolCallsById[callId] }
        .mapNotNull { call ->
            val path = parseSpillPath(call.output) ?: return@mapNotNull null
            SpillArtifact(
                path = path,
                toolName = call.name,
                status = call.status,
                preview = spillPreview(call.output),
            )
        }
        .distinctBy { it.path }
    if (codeBlocks.isEmpty() && attachments.isEmpty() && spillArtifacts.isEmpty()) {
        EmptyState("No artifacts in this thread")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(attachments, key = { it.id }) { attachment ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text(
                    text = attachment.name,
                    color = colors.textPrimary,
                    style = BotForgeType.metric,
                )
                Text(
                    text = attachment.mimeType ?: "unknown",
                    color = colors.textMuted,
                    style = BotForgeType.timestamp,
                )
            }
        }
        items(codeBlocks.size) { index ->
            val entry = codeBlocks[index]
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text(
                    text = entry.second.language.ifBlank { "code" },
                    color = colors.textMuted,
                    style = BotForgeType.monoSmall,
                )
                Text(
                    text = truncateLines(entry.second.code, 12),
                    color = colors.textPrimary,
                    style = BotForgeType.mono,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
            }
        }
        items(spillArtifacts.size) { index ->
            val artifact = spillArtifacts[index]
            val sizeBytes = File(artifact.path).let { if (it.exists()) it.length() else null }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated, RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = artifact.toolName,
                        color = colors.textPrimary,
                        style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = artifact.status.name.lowercase(),
                        color = when (artifact.status) {
                            ToolStatus.RUNNING -> colors.accent
                            ToolStatus.SUCCESS -> colors.success
                            ToolStatus.FAILURE -> colors.danger
                            ToolStatus.DENIED -> colors.warning
                        },
                        style = BotForgeType.metric,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = artifact.path,
                    color = colors.textMuted,
                    style = BotForgeType.monoSmall,
                )
                Spacer(Modifier.height(2.dp))
                if (sizeBytes == null) {
                    Text(
                        text = "file missing",
                        color = colors.danger,
                        style = BotForgeType.timestamp,
                    )
                } else {
                    Text(
                        text = formatFileSize(sizeBytes),
                        color = colors.textSecondary,
                        style = BotForgeType.timestamp,
                    )
                }
                if (artifact.preview.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = truncateLines(artifact.preview, 3),
                        color = colors.textPrimary,
                        style = BotForgeType.mono,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    )
                }
            }
        }
    }
}

private data class SpillArtifact(
    val path: String,
    val toolName: String,
    val status: ToolStatus,
    val preview: String,
)

private const val SPILL_MARKER = "[工具结果已落盘: "

private fun parseSpillPath(output: String): String? {
    val markerIndex = output.indexOf(SPILL_MARKER)
    if (markerIndex < 0) return null
    val pathStart = markerIndex + SPILL_MARKER.length
    val pathEnd = output.indexOf(']', pathStart)
    if (pathEnd < 0) return null
    return output.substring(pathStart, pathEnd).trim().ifBlank { null }
}

private fun spillPreview(output: String): String {
    val markerIndex = output.indexOf(SPILL_MARKER)
    if (markerIndex < 0) return output
    return output.substring(0, markerIndex).trimEnd()
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun EmptyState(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = LocalBotForgeColors.current.textMuted,
            style = BotForgeType.body,
        )
    }
}

@Composable
private fun ComposerInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    val colors = LocalBotForgeColors.current
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onValueChange,
        textStyle = BotForgeType.mono.copy(color = colors.textPrimary),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvas, RoundedCornerShape(8.dp))
            .padding(8.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) {
                    Text(placeholder, color = colors.textMuted, style = BotForgeType.mono)
                }
                inner()
            }
        },
    )
}
