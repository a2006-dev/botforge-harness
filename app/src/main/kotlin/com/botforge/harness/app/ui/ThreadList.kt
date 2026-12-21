package com.botforge.harness.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class FolderTab(val label: String) {
    ALL("All"),
    AGENTS("Agents"),
    TASKS("Tasks"),
    PINNED("Pinned"),
    ARCHIVED("Archived"),
}

@Composable
fun ThreadListPane(
    onOpenThread: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    var tab by remember { mutableStateOf(FolderTab.ALL) }
    var query by remember { mutableStateOf("") }
    val sessions = store.sessionOrder.mapNotNull { store.sessionsById[it] }
    val filtered = sessions
        .filter { session ->
            when (tab) {
                FolderTab.ALL -> !session.archived
                FolderTab.AGENTS -> !session.archived && session.kind == SessionKind.AGENT
                FolderTab.TASKS -> !session.archived && session.kind == SessionKind.TASK
                FolderTab.PINNED -> !session.archived && session.pinned
                FolderTab.ARCHIVED -> session.archived
            }
        }
        .filter { fuzzyMatch(it.title + " " + it.preview, query) }
        .sortedWith(compareByDescending<UiSession> { it.pinned }.thenByDescending { it.lastTimestamp })
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Chats",
                color = colors.textPrimary,
                style = BotForgeType.title.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.createThread() }, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "New thread",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        val tabs = FolderTab.entries
        val selectedIndex = tabs.indexOf(tab).coerceAtLeast(0)
        val indicatorOffset = remember { Animatable(0f) }
        var tabRowWidth by remember { mutableStateOf(0) }
        val reduced = LocalReducedMotion.current
        LaunchedEffect(selectedIndex, tabRowWidth) {
            if (tabRowWidth <= 0) return@LaunchedEffect
            val slot = tabRowWidth.toFloat() / tabs.size
            val target = slot * selectedIndex
            if (reduced) {
                indicatorOffset.snapTo(target)
            } else {
                indicatorOffset.animateTo(target, animationSpec = Motion.panel(reduced))
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .onSizeChanged { tabRowWidth = it.width },
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { entry ->
                        val selected = entry == tab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { tab = entry }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = entry.label,
                                color = if (selected) colors.accent else colors.textSecondary,
                                style = BotForgeType.metric.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    val slotWidth = if (tabRowWidth > 0) tabRowWidth.toFloat() / tabs.size else 0f
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(indicatorOffset.value.roundToInt(), 0) }
                            .width(with(LocalDensity.current) { slotWidth.toDp() })
                            .height(2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(2.dp)
                                .background(colors.accent, RoundedCornerShape(1.dp)),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        TextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Search", color = colors.textMuted, style = BotForgeType.metric) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier.size(16.dp),
                )
            },
            textStyle = BotForgeType.metric.copy(color = colors.textPrimary),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceElevated,
                unfocusedContainerColor = colors.surfaceElevated,
                focusedIndicatorColor = colors.surfaceElevated,
                unfocusedIndicatorColor = colors.surfaceElevated,
                cursorColor = colors.accent,
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(6.dp))
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(filtered, key = { it.id }) { session ->
                ThreadRow(
                    session = session,
                    active = session.id == store.activeSessionId.value,
                    onClick = {
                        vm.selectSession(session.id)
                        onOpenThread(session.id)
                    },
                    onTogglePin = {
                        store.sessionsById[session.id] = session.copy(pinned = !session.pinned)
                    },
                    onToggleMute = {
                        store.sessionsById[session.id] = session.copy(muted = !session.muted)
                    },
                    onToggleArchive = {
                        store.sessionsById[session.id] = session.copy(archived = !session.archived)
                    },
                )
            }
        }
    }
}

@Composable
private fun ThreadRow(
    session: UiSession,
    active: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleArchive: () -> Unit,
) {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val running = store.activeRuns(session.id).isNotEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (active) colors.surfaceElevated else colors.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(colors.accent.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = session.title.take(1).uppercase(),
                color = colors.accent,
                style = BotForgeType.title.copy(fontWeight = FontWeight.Bold),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = session.title,
                    color = colors.textPrimary,
                    style = BotForgeType.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (session.pinned) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = "Pinned",
                        tint = colors.textMuted,
                        modifier = Modifier.size(12.dp),
                    )
                }
                if (session.muted) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.VolumeOff,
                        contentDescription = "Muted",
                        tint = colors.textMuted,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = colors.accent,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = session.preview.ifBlank { "No messages" },
                    color = colors.textSecondary,
                    style = BotForgeType.metric,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = formatTime(session.lastTimestamp),
                color = colors.textMuted,
                style = BotForgeType.timestamp,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (session.unread > 0) {
                    UnreadBadge(session)
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onTogglePin, modifier = Modifier.size(20.dp)) {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = "Pin",
                        tint = if (session.pinned) colors.accent else colors.textMuted,
                        modifier = Modifier.size(12.dp),
                    )
                }
                IconButton(onClick = onToggleMute, modifier = Modifier.size(20.dp)) {
                    Icon(
                        imageVector = if (session.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = "Mute",
                        tint = colors.textMuted,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UnreadBadge(session: UiSession) {
    val colors = LocalBotForgeColors.current
    if (session.muted) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(colors.textMuted, CircleShape),
        )
        return
    }
    Box(
        modifier = Modifier
            .background(colors.accent, RoundedCornerShape(8.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = if (session.unread > 99) "99+" else session.unread.toString(),
            color = colors.canvas,
            style = BotForgeType.timestamp,
        )
    }
}
