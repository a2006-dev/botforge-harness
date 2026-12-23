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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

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
    val haptic = LocalHapticFeedback.current
    val isUser = message.role == UiRole.USER
    val streamedText = store.streamingText[message.id]
    val displayText = if (message.streaming && streamedText != null) streamedText else message.text
    val bubbleColor = if (isUser) colors.bubbleUser else colors.bubbleAgent
    val streaming = message.streaming
    val isLastInGroup = !groupedWithNext
    val topCorner = if (groupedWithPrevious) 6.dp else 16.dp
    val shape = RoundedCornerShape(
        topStart = if (isUser) 16.dp else topCorner,
        topEnd = if (isUser) topCorner else 16.dp,
        bottomStart = if (isUser) 16.dp else if (groupedWithNext) 6.dp else 4.dp,
        bottomEnd = if (isUser) if (groupedWithNext) 6.dp else 4.dp else 16.dp,
    )
    val blocks = MdParser.cached(displayText)
    val showBubble = displayText.isNotBlank() || streaming
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (groupedWithPrevious) 3.dp else 10.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (!isUser) {
                if (isLastInGroup) {
                    MessageAvatar(sessionId = message.sessionId)
                } else {
                    Spacer(Modifier.size(40.dp))
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            ) {
                if (message.toolCalls.isNotEmpty()) {
                    Column(modifier = Modifier.widthIn(max = 600.dp)) {
                        val calls = message.toolCalls.mapNotNull { store.toolCallsById[it] }
                        val toggleWithHaptic: (String) -> Unit = { key ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onTogglePill(key)
                        }
                        groupToolCalls(calls).forEach { group ->
                            if (group.size == 1) {
                                val call = group.first()
                                ToolPillRow(
                                    callId = call.callId,
                                    expanded = expandedKey == call.callId,
                                    onToggle = { toggleWithHaptic(call.callId) },
                                    onOpenInspector = { onOpenInspector(call.callId) },
                                )
                            } else {
                                val groupKey = group.first().callId
                                val childExpanded = group.firstOrNull { it.callId == expandedKey }?.callId
                                ToolGroupPillRow(
                                    callIds = group.map { it.callId },
                                    expanded = expandedKey == groupKey || childExpanded != null,
                                    onToggle = { toggleWithHaptic(groupKey) },
                                    childExpandedId = childExpanded,
                                    onToggleChild = toggleWithHaptic,
                                    onOpenInspector = onOpenInspector,
                                )
                            }
                        }
                    }
                }
                if (showBubble) {
                    Box(
                        modifier = Modifier.fillMaxWidth(0.82f),
                        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
                    ) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            if (!isUser && isLastInGroup) BubbleTail(color = bubbleColor, isUser = false)
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 600.dp)
                                    .background(bubbleColor, shape)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                SelectionContainer {
                                    Column {
                                        if (blocks.isEmpty()) {
                                            if (streaming) {
                                                InlineMarkdown(
                                                    text = "",
                                                    color = colors.textPrimary,
                                                    showCursor = true,
                                                )
                                            }
                                        } else {
                                            blocks.forEachIndexed { index, block ->
                                                val lastBlock = index == blocks.lastIndex
                                                when (block) {
                                                    is MdBlock.Paragraph -> InlineMarkdown(
                                                        text = block.text,
                                                        color = colors.textPrimary,
                                                        showCursor = streaming && lastBlock,
                                                    )
                                                    is MdBlock.Heading -> HeadingView(
                                                        level = block.level,
                                                        text = block.text,
                                                    )
                                                    is MdBlock.Code -> CodeBlockView(
                                                        language = block.language,
                                                        code = block.code,
                                                    )
                                                    is MdBlock.Quote -> QuoteView(text = block.text)
                                                    is MdBlock.ListBlock -> ListBlockView(block = block)
                                                    is MdBlock.Table -> TableBlockView(block = block)
                                                }
                                                if (lastBlock && streaming && block !is MdBlock.Paragraph) {
                                                    InlineMarkdown(
                                                        text = "",
                                                        color = colors.textPrimary,
                                                        showCursor = true,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .padding(top = 2.dp),
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    Text(
                                        text = formatTime(message.timestamp),
                                        color = colors.textMuted,
                                        style = BotForgeType.metaTime,
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Icon(
                                        imageVector = if (streaming) {
                                            Icons.Default.Schedule
                                        } else {
                                            Icons.Default.CheckCircle
                                        },
                                        contentDescription = null,
                                        tint = colors.textMuted,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                            if (isUser && isLastInGroup) BubbleTail(color = bubbleColor, isUser = true)
                        }
                    }
                }
            }
        }
        if (message.memoryInjectedIds.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, start = 2.dp),
            ) {
                MemoryBadge(
                    count = message.memoryInjectedIds.size,
                    onClick = { onMemoryBadgeClick(message.memoryInjectedIds) },
                )
            }
        }
    }
}

private val avatarPalette: List<Pair<Color, Color>> = listOf(
    Color(0xFF4A90E2) to Color(0xFF2B5278),
    Color(0xFF46C47E) to Color(0xFF1F7A4D),
    Color(0xFFE5A93C) to Color(0xFFB5761E),
    Color(0xFFE05D5D) to Color(0xFF9E2F2F),
    Color(0xFF9B6BDF) to Color(0xFF5B3A9E),
    Color(0xFF4FC3C7) to Color(0xFF22757A),
    Color(0xFFE07BA8) to Color(0xFFA03F6A),
    Color(0xFF7A8FA6) to Color(0xFF44566B),
)

fun avatarBrush(sessionId: String): Brush {
    val pair = avatarPalette[(sessionId.hashCode() and Int.MAX_VALUE) % avatarPalette.size]
    return Brush.linearGradient(listOf(pair.first, pair.second))
}

@Composable
private fun MessageAvatar(sessionId: String) {
    val brush = remember(sessionId) { avatarBrush(sessionId) }
    Box(
        modifier = Modifier
            .size(40.dp)
            .background(brush, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "B",
            color = Color.White,
            style = BotForgeType.metric.copy(fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun BubbleTail(color: Color, isUser: Boolean) {
    Canvas(modifier = Modifier.size(width = 8.dp, height = 12.dp)) {
        val path = Path()
        if (isUser) {
            path.moveTo(0f, 0f)
            path.lineTo(size.width, size.height)
            path.lineTo(0f, size.height)
        } else {
            path.moveTo(size.width, 0f)
            path.lineTo(0f, size.height)
            path.lineTo(size.width, size.height)
        }
        path.close()
        drawPath(path = path, color = color)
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
        Icon(
            imageVector = Icons.Default.Security,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = if (count == 1) "1 memory" else "$count memories",
            color = colors.textSecondary,
            style = BotForgeType.metric,
        )
    }
}

@Composable
private fun InlineMarkdown(
    text: String,
    color: Color,
    showCursor: Boolean = false,
    style: TextStyle = BotForgeType.messageBody,
) {
    val colors = LocalBotForgeColors.current
    val base = remember(text, colors) { inlineAnnotated(text, colors) }
    val transition = rememberInfiniteTransition(label = "cursor")
    val animatedAlpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )
    val cursorAlpha = if (showCursor) animatedAlpha else 1f
    val shown: AnnotatedString = if (showCursor) {
        remember(base, cursorAlpha, colors) {
            buildAnnotatedString {
                append(base)
                pushStyle(
                    SpanStyle(
                        color = colors.accent.copy(alpha = cursorAlpha),
                        fontWeight = FontWeight.Bold,
                    ),
                )
                append("▌")
                pop()
            }
        }
    } else {
        base
    }
    Text(
        text = shown,
        color = color,
        style = style,
    )
}

private fun inlineAnnotated(text: String, colors: BotForgeColors): AnnotatedString =
    buildAnnotatedString { appendInlineMarkdown(text, colors) }

private fun AnnotatedString.Builder.appendInlineMarkdown(source: String, colors: BotForgeColors) {
    var index = 0
    val length = source.length
    while (index < length) {
        val ch = source[index]
        when {
            ch == '`' -> {
                val close = source.indexOf('`', index + 1)
                if (close > index) {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = colors.surfaceElevated,
                        ),
                    )
                    append(source.substring(index + 1, close))
                    pop()
                    index = close + 1
                } else {
                    append(ch)
                    index++
                }
            }
            ch == '*' && index + 1 < length && source[index + 1] == '*' -> {
                val close = source.indexOf("**", index + 2)
                if (close > index) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    appendInlineMarkdown(source.substring(index + 2, close), colors)
                    pop()
                    index = close + 2
                } else {
                    append(ch)
                    index++
                }
            }
            ch == '~' && index + 1 < length && source[index + 1] == '~' -> {
                val close = source.indexOf("~~", index + 2)
                if (close > index) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    appendInlineMarkdown(source.substring(index + 2, close), colors)
                    pop()
                    index = close + 2
                } else {
                    append(ch)
                    index++
                }
            }
            ch == '*' -> {
                val close = source.indexOf('*', index + 1)
                if (close > index) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    appendInlineMarkdown(source.substring(index + 1, close), colors)
                    pop()
                    index = close + 1
                } else {
                    append(ch)
                    index++
                }
            }
            ch == '[' -> {
                val closeBracket = source.indexOf(']', index + 1)
                if (closeBracket > index && closeBracket + 1 < length && source[closeBracket + 1] == '(') {
                    val closeParen = source.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket) {
                        pushStyle(
                            SpanStyle(
                                color = colors.accent,
                                textDecoration = TextDecoration.Underline,
                            ),
                        )
                        appendInlineMarkdown(source.substring(index + 1, closeBracket), colors)
                        pop()
                        index = closeParen + 1
                    } else {
                        append(ch)
                        index++
                    }
                } else {
                    append(ch)
                    index++
                }
            }
            else -> {
                append(ch)
                index++
            }
        }
    }
}

@Composable
private fun HeadingView(level: Int, text: String) {
    val colors = LocalBotForgeColors.current
    val fontSize = when {
        level <= 1 -> 16.sp
        level == 2 -> 15.sp
        else -> 14.sp
    }
    val lineHeight = when {
        level <= 1 -> 22.sp
        level == 2 -> 20.sp
        else -> 19.sp
    }
    Column(modifier = Modifier.padding(top = 2.dp, bottom = 1.dp)) {
        InlineMarkdown(
            text = text,
            color = colors.textPrimary,
            style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

@Composable
private fun QuoteView(text: String) {
    val colors = LocalBotForgeColors.current
    val annotated = remember(text, colors) { inlineAnnotated(text, colors) }
    Row(
        modifier = Modifier
            .padding(vertical = 3.dp)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(colors.accent.copy(alpha = 0.7f), RoundedCornerShape(2.dp)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = annotated,
            color = colors.textSecondary,
            style = BotForgeType.messageBody.copy(fontStyle = FontStyle.Italic),
        )
    }
}

@Composable
private fun ListBlockView(block: MdBlock.ListBlock) {
    val colors = LocalBotForgeColors.current
    Column(modifier = Modifier.padding(vertical = 1.dp)) {
        block.items.forEachIndexed { index, item ->
            val prefix = if (block.ordered) "${index + 1}. " else "• "
            InlineMarkdown(
                text = prefix + item,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun TableBlockView(block: MdBlock.Table) {
    val colors = LocalBotForgeColors.current
    val columnCount = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
    if (columnCount == 0) return
    Column(
        modifier = Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp)),
    ) {
        TableRowView(cells = block.header, columnCount = columnCount, header = true)
        block.rows.forEach { row ->
            TableRowView(cells = row, columnCount = columnCount, header = false)
        }
    }
}

@Composable
private fun TableRowView(cells: List<String>, columnCount: Int, header: Boolean) {
    val colors = LocalBotForgeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (header) colors.surfaceElevated else Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        for (index in 0 until columnCount) {
            val cell = cells.getOrNull(index) ?: ""
            Text(
                text = inlineAnnotated(cell, colors),
                color = if (header) colors.textPrimary else colors.textSecondary,
                style = BotForgeType.messageBody.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (header) FontWeight.Bold else FontWeight.Normal,
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
            )
        }
    }
}

@Composable
private fun CodeBlockView(language: String, code: String) {
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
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
                .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "code" },
                color = colors.textMuted,
                style = BotForgeType.monoSmall,
            )
            if (copied) {
                Text(
                    text = "Copied ✓",
                    color = colors.success,
                    style = BotForgeType.monoSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                )
            } else {
                IconButton(
                    onClick = {
                        copyToClipboard(context, "code", code)
                        copied = true
                    },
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
        }
        Text(
            text = code,
            color = colors.textPrimary,
            style = BotForgeType.codeBody,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
        )
    }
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
