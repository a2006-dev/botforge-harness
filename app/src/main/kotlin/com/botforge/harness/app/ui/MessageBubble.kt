package com.botforge.harness.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
fun MessageRow(
    message: UiMessage,
    groupedWithPrevious: Boolean,
    groupedWithNext: Boolean,
    expandedKey: String?,
    onTogglePill: (String) -> Unit,
    onOpenInspector: (String) -> Unit,
    onMemoryBadgeClick: (List<String>) -> Unit,
) {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val isUser = message.role == UiRole.USER
    val streamedText = store.streamingText[message.id]
    val displayText = if (message.streaming && streamedText != null) streamedText else message.text
    val bubbleColor = if (isUser) colors.bubbleUser else colors.bubbleAgent
    val topRadius = if (groupedWithPrevious) 6.dp else 16.dp
    val bottomRadius = if (groupedWithNext) 6.dp else 16.dp
    val shape = RoundedCornerShape(
        topStart = if (isUser) 16.dp else topRadius,
        topEnd = if (isUser) topRadius else 16.dp,
        bottomStart = if (isUser) 16.dp else bottomRadius,
        bottomEnd = if (isUser) bottomRadius else 16.dp,
    )
    val blocks = remember(displayText) { MdParser.parse(displayText) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (groupedWithPrevious) 2.dp else 8.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (message.toolCalls.isNotEmpty()) {
            Column(modifier = Modifier.widthIn(max = 520.dp)) {
                val calls = message.toolCalls.mapNotNull { store.toolCallsById[it] }
                groupToolCalls(calls).forEach { group ->
                    if (group.size == 1) {
                        val call = group.first()
                        ToolPillRow(
                            callId = call.callId,
                            expanded = expandedKey == call.callId,
                            onToggle = { onTogglePill(call.callId) },
                            onOpenInspector = { onOpenInspector(call.callId) },
                        )
                    } else {
                        val groupKey = group.first().callId
                        val childExpanded = group.firstOrNull { it.callId == expandedKey }?.callId
                        ToolGroupPillRow(
                            callIds = group.map { it.callId },
                            expanded = expandedKey == groupKey || childExpanded != null,
                            onToggle = { onTogglePill(groupKey) },
                            childExpandedId = childExpanded,
                            onToggleChild = onTogglePill,
                            onOpenInspector = onOpenInspector,
                        )
                    }
                }
            }
        }
        if (displayText.isNotBlank() || message.streaming) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .background(bubbleColor, shape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (displayText.isBlank()) {
                    StreamingCursor(color = colors.accent)
                } else {
                    SelectionContainer {
                        Column {
                            blocks.forEach { block ->
                                when (block) {
                                    is MdBlock.Paragraph -> InlineMarkdown(
                                        text = block.text,
                                        color = colors.textPrimary,
                                    )
                                    is MdBlock.Code -> CodeBlockView(
                                        language = block.language,
                                        code = block.code,
                                    )
                                }
                            }
                        }
                    }
                    if (message.streaming) StreamingCursor(color = colors.accent)
                }
            }
        }
        Row(
            modifier = Modifier.padding(top = 2.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (message.memoryInjectedIds.isNotEmpty()) {
                MemoryBadge(
                    count = message.memoryInjectedIds.size,
                    onClick = { onMemoryBadgeClick(message.memoryInjectedIds) },
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = formatTime(message.timestamp),
                color = colors.textMuted,
                style = BotForgeType.timestamp,
            )
        }
    }
}

private fun groupToolCalls(calls: List<UiToolCall>): List<List<UiToolCall>> {
    val result = ArrayList<List<UiToolCall>>()
    var current = ArrayList<UiToolCall>()
    fun flush() {
        if (current.isNotEmpty()) {
            result.add(current)
            current = ArrayList()
        }
    }
    calls.forEach { call ->
        val groupable = call.readOnly && call.status != ToolStatus.FAILURE
        if (groupable) {
            current.add(call)
        } else {
            flush()
            result.add(listOf(call))
        }
    }
    flush()
    return result
}

@Composable
fun MemoryBadge(count: Int, onClick: () -> Unit) {
    val colors = LocalBotForgeColors.current
    Row(
        modifier = Modifier
            .background(colors.surfaceElevated.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$count memories used",
            color = colors.textSecondary,
            style = BotForgeType.monoSmall,
        )
    }
}

@Composable
private fun StreamingCursor(color: Color) {
    val transition = rememberInfiniteTransition(label = "cursor")
    val cursorAlpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(600),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )
    Box(
        modifier = Modifier
            .padding(top = 4.dp)
            .size(width = 8.dp, height = 14.dp)
            .alpha(cursorAlpha)
            .background(color, RoundedCornerShape(2.dp)),
    )
}

@Composable
private fun CodeBlockView(language: String, code: String) {
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .background(colors.surfaceElevated, RoundedCornerShape(8.dp))
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "code" },
                color = colors.textMuted,
                style = BotForgeType.monoSmall,
            )
            IconButton(
                onClick = { copyToClipboard(context, "code", code) },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy code",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(
            text = code,
            color = colors.textPrimary,
            style = BotForgeType.mono,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun InlineMarkdown(text: String, color: Color) {
    val colors = LocalBotForgeColors.current
    val annotated: AnnotatedString = remember(text) {
        buildAnnotatedString {
            var index = 0
            while (index < text.length) {
                val next = text.indexOf('`', index)
                if (next < 0) {
                    append(text.substring(index))
                    break
                }
                append(text.substring(index, next))
                val close = text.indexOf('`', next + 1)
                if (close < 0) {
                    append(text.substring(next))
                    break
                }
                val inline = text.substring(next + 1, close)
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceElevated))
                append(inline)
                pop()
                index = close + 1
            }
        }
    }
    Text(
        text = annotated,
        color = color,
        style = BotForgeType.body,
    )
}

@Composable
fun MessageAppearAnimation(
    reduced: Boolean,
    content: @Composable () -> Unit,
) {
    if (reduced) {
        content()
        return
    }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(Motion.message(reduced)) +
            scaleIn(Motion.message(reduced), initialScale = 0.98f) +
            slideInVertically(Motion.message(reduced)) { height -> height / 10 },
    ) {
        content()
    }
}
