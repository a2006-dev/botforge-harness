package com.botforge.harness.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ChatThread(
    sessionId: String,
    onOpenToolInspector: (String) -> Unit,
    onOpenMemoryInspector: (List<String>) -> Unit,
    topInset: Dp = 0.dp,
) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val reduced = LocalReducedMotion.current
    val session = store.sessionsById[sessionId]
    val messageIds = store.messageIds(sessionId)
    val messages = messageIds.mapNotNull { store.messagesById[it] }
    val rows = vm.displayRows(sessionId)
    val reversedRows = remember(rows) { rows.reversed() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var expandedKey by remember(sessionId) { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val jumpThresholdPx = remember(density) { with(density) { 160.dp.toPx() } }
    val streamingCount = messages.count { it.streaming }
    val nearBottom by remember(jumpThresholdPx) {
        derivedStateOf {
            val info = listState.layoutInfo
            val newest = info.visibleItemsInfo.firstOrNull()
            newest == null || (newest.index == 0 && newest.offset >= -jumpThresholdPx)
        }
    }
    val showJumpFab = !nearBottom && messages.isNotEmpty()
    LaunchedEffect(messages.size, streamingCount, nearBottom) {
        if (nearBottom && messages.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }
    val approvals = store.approvals.filter { it.sessionId == sessionId }
    val topVisibleIndex by remember {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
    }
    val dateTimestamp = reversedRows.getOrNull(topVisibleIndex)?.message?.timestamp
        ?: rows.lastOrNull()?.message?.timestamp
    val dateKey = dateTimestamp?.let { formatDate(it) }
    var pillVisible by remember(sessionId) { mutableStateOf(false) }
    var lastPillDate by remember(sessionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(sessionId, dateKey) {
        if (dateKey == null) {
            lastPillDate = null
            pillVisible = false
            return@LaunchedEffect
        }
        val previous = lastPillDate
        lastPillDate = dateKey
        if (previous == null || previous == dateKey) {
            pillVisible = false
            return@LaunchedEffect
        }
        pillVisible = true
        delay(PILL_IDLE_MS)
        pillVisible = false
    }
    val pillAlpha by animateFloatAsState(
        targetValue = if (pillVisible) 1f else 0f,
        animationSpec = Motion.fade(reduced),
        label = "datePillAlpha",
    )
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .background(colors.accent.copy(alpha = 0.22f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "BF",
                            color = colors.accent,
                            style = BotForgeType.title.copy(fontWeight = FontWeight.Bold),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = session?.title ?: "BotForge",
                        color = colors.textPrimary,
                        style = BotForgeType.headerTitle,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = when (val status = vm.connectionStatus(sessionId)) {
                            is ConnectionStatus.OfflineUnconfigured -> "No provider configured"
                            is ConnectionStatus.Ready -> status.modelName
                            else -> "Online"
                        },
                        color = colors.textSecondary,
                        style = BotForgeType.metric,
                    )
                    Spacer(Modifier.height(16.dp))
                    val starterPrompts = listOf(
                        "Summarize what you can do",
                        "List my recent tasks",
                        "Search the web for latest news",
                    )
                    starterPrompts.forEach { prompt ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                                .clickable {
                                    store.composerText.value = prompt
                                    store.composerFocusTick.value = store.composerFocusTick.value + 1
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = prompt,
                                color = colors.textPrimary,
                                style = BotForgeType.threadPreview,
                            )
                        }
                    }
                    if (vm.connectionStatus(sessionId) is ConnectionStatus.OfflineUnconfigured) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .background(colors.accent, RoundedCornerShape(16.dp))
                                .clickable { store.settingsOpen.value = true }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "Configure Model",
                                color = colors.onAccent,
                                style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, top = topInset + 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    items(reversedRows, key = { it.message.id }) { row ->
                        val message = row.message
                        val groupedWithPrevious = !row.isFirstInGroup
                        val groupedWithNext = !row.isLastInGroup
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = if (message.role == UiRole.USER) Alignment.CenterEnd else Alignment.CenterStart,
                        ) {
                            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                                MessageAppearAnimation(reduced = reduced) {
                                    MessageRow(
                                        message = message,
                                        groupedWithPrevious = groupedWithPrevious,
                                        groupedWithNext = groupedWithNext,
                                        expandedKey = expandedKey,
                                        onTogglePill = { callId ->
                                            expandedKey = if (expandedKey == callId) null else callId
                                        },
                                        onOpenInspector = { callId -> onOpenToolInspector(callId) },
                                        onMemoryBadgeClick = { ids -> onOpenMemoryInspector(ids) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val fabScale by animateFloatAsState(
                targetValue = if (showJumpFab) 1f else 0f,
                animationSpec = Motion.fab(reduced),
                label = "fabScale",
            )
            if (fabScale > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .scale(fabScale)
                        .size(44.dp)
                        .shadow(4.dp, CircleShape)
                        .background(colors.surfaceElevated, CircleShape)
                        .border(1.dp, colors.borderSubtle, CircleShape)
                        .clickable {
                            scope.launch { listState.animateScrollToItem(0) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowDownward,
                        contentDescription = "Scroll to bottom",
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    if (streamingCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .background(colors.accent, RoundedCornerShape(8.dp))
                                .padding(horizontal = 4.dp),
                        ) {
                            Text(
                                text = streamingCount.toString(),
                                color = colors.onAccent,
                                style = BotForgeType.timestamp,
                            )
                        }
                    }
                }
            }
            if (dateTimestamp != null && pillAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .graphicsLayer { alpha = pillAlpha }
                        .background(colors.surfaceElevated.copy(alpha = 0.9f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = formatDate(dateTimestamp),
                        color = colors.textSecondary,
                        style = BotForgeType.timestamp,
                    )
                }
            }
        }
        store.snackbarMessage.value?.let { message ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Snackbar(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .clickable { vm.consumeSnackbar() },
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                ) {
                    Text(
                        text = message,
                        color = colors.textPrimary,
                        style = BotForgeType.threadPreview,
                    )
                }
            }
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            store.budgetWarning.value?.let { warning ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .background(colors.warning.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
                        .border(1.dp, colors.warning, RoundedCornerShape(10.dp))
                        .clickable { vm.clearBudgetWarning() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = warning,
                        color = colors.warning,
                        style = BotForgeType.metric,
                    )
                }
            }
            approvals.forEach { approval ->
                ApprovalCard(approval = approval, onDecide = { result -> vm.decideApproval(approval, result) })
            }
            Composer(sessionId = sessionId)
        }
    }
}

private const val PILL_IDLE_MS = 900L
