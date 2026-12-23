package com.botforge.harness.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun Composer(sessionId: String) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val haptic = LocalHapticFeedback.current
    val text = store.composerText.value
    val activeRun = store.activeRuns(sessionId).firstOrNull()
    val running = activeRun != null
    val focusRequester = remember { FocusRequester() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.addAttachment(uri)
    }
    val popupItems = remember(text) {
        when {
            text.startsWith("/") && !text.contains(" ") -> slashItems
                .filter { it.first.startsWith(text.trim(), ignoreCase = true) }
            text.endsWith("@") || (text.contains("@") && !text.endsWith(" ")) -> {
                val query = text.substringAfterLast("@")
                vm.toolNames().filter { it.contains(query, ignoreCase = true) }.take(8).map { "@$it" to "tool" }
            }
            else -> emptyList()
        }
    }
    LaunchedEffect(store.composerFocusTick.value) {
        if (store.composerFocusTick.value > 0) runCatching { focusRequester.requestFocus() }
    }
    val sendScale by animateFloatAsState(
        targetValue = if (running) 1.06f else 1f,
        label = "sendScale",
    )
    val sendColor by animateColorAsState(
        targetValue = if (running) colors.danger.copy(alpha = 0.18f) else colors.accent,
        label = "sendColor",
    )
    val canSend = running || text.isNotBlank()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (store.attachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(store.attachments, key = { it.id }) { attachment ->
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)),
                    ) {
                        Text(
                            text = attachment.name,
                            color = colors.textSecondary,
                            style = BotForgeType.monoSmall,
                            maxLines = 2,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(6.dp),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(18.dp)
                                .background(colors.surface, CircleShape)
                                .clickable { vm.removeAttachment(attachment.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove attachment",
                                tint = colors.textMuted,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }
        if (popupItems.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                    .padding(4.dp),
            ) {
                popupItems.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (item.first.startsWith("/")) {
                                    store.composerText.value = ""
                                    vm.runSlashCommand(item.first.substringBefore(" "))
                                } else {
                                    val prefix = store.composerText.value.substringBeforeLast("@")
                                    store.composerText.value = "$prefix${item.first} "
                                    store.composerFocusTick.value = store.composerFocusTick.value + 1
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.first,
                            color = colors.accent,
                            style = BotForgeType.mono,
                        )
                        if (item.second.isNotBlank()) {
                            Box(Modifier.width(8.dp))
                            Text(
                                text = item.second,
                                color = colors.textMuted,
                                style = BotForgeType.metric,
                            )
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceElevated.copy(alpha = 0.94f), RoundedCornerShape(20.dp))
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(20.dp))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.AttachFile,
                    contentDescription = "Attach file",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp, max = 144.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "Message",
                        color = colors.textMuted,
                        style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = { value -> store.composerText.value = value },
                        textStyle = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        ),
                        cursorBrush = SolidColor(colors.accent),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                        keyboardActions = KeyboardActions(onSend = { vm.send() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                if (event.key == Key.Enter && !event.isShiftPressed) {
                                    vm.send()
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .scale(sendScale)
                    .alpha(if (canSend) 1f else 0.38f)
                    .background(sendColor, CircleShape)
                    .clickable(enabled = canSend) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (running) vm.cancelActiveRun(sessionId) else vm.send()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (running) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop",
                        tint = colors.danger,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Send,
                        contentDescription = "Send",
                        tint = colors.onAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

private val slashItems: List<Pair<String, String>> = listOf(
    "/clear" to "Clear local transcript",
    "/compact" to "Compact memory context",
    "/model" to "Model settings",
    "/market" to "Plugin market",
    "/approvals" to "Approvals screen",
)
