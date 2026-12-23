package com.botforge.harness.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import com.botforge.harness.app.PluginMarketActivity
import com.botforge.harness.app.ApprovalActivity
import kotlin.math.roundToInt

@Composable
fun ThreadListPane(
    onOpenThread: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    var tab by remember { mutableStateOf(FolderTab.ALL) }
    var query by remember { mutableStateOf("") }
    var searchVisible by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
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
                .height(56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { store.drawerOpen.value = true }, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "Open navigation",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = "BotForge",
                color = colors.textPrimary,
                style = BotForgeType.title.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { searchVisible = !searchVisible }, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Search",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = { vm.createThread() }, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "New chat",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "More",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Settings") },
                        onClick = {
                            menuOpen = false
                            store.settingsOpen.value = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Command palette") },
                        onClick = {
                            menuOpen = false
                            store.commandPaletteOpen.value = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Plugin Market") },
                        onClick = {
                            menuOpen = false
                            runCatching { context.startActivity(Intent(context, PluginMarketActivity::class.java)) }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Approvals") },
                        onClick = {
                            menuOpen = false
                            runCatching { context.startActivity(Intent(context, ApprovalActivity::class.java)) }
                        },
                    )
                }
            }
        }
        val status = store.configuredModel.value
        if (status.isNullOrBlank() && !store.setupBannerDismissed.value) {
            SetupBanner()
        }
        val tabs = FolderTab.entries
        val selectedIndex = tabs.indexOf(tab).coerceAtLeast(0)
        var tabRowWidth by remember { mutableStateOf(0) }
        val density = LocalDensity.current
        val reduced = LocalReducedMotion.current
        val pillWidth = with(density) { 76.dp.toPx() }
        val indicatorOffset = remember { Animatable(0f) }
        LaunchedEffect(selectedIndex, tabRowWidth) {
            val target = pillWidth * selectedIndex
            if (reduced) {
                indicatorOffset.snapTo(target)
            } else {
                indicatorOffset.animateTo(target, animationSpec = Motion.panel(reduced))
            }
        }
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { tabRowWidth = it.width }
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(tabs, key = { it.name }) { entry ->
                val selected = entry == tab
                Box(
                    modifier = Modifier
                        .clickable { tab = entry }
                        .padding(vertical = 6.dp)
                        .border(
                            width = 1.dp,
                            color = if (selected) colors.accent else colors.borderSubtle,
                            shape = RoundedCornerShape(16.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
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
        Spacer(Modifier.height(2.dp))
        if (searchVisible || query.isNotEmpty()) {
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = BotForgeType.metric.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .height(38.dp)
                    .background(colors.surfaceElevated, RoundedCornerShape(19.dp))
                    .padding(horizontal = 12.dp),
                decorationBox = { innerTextField ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Search",
                                    color = colors.textMuted,
                                    style = BotForgeType.metric,
                                )
                            }
                            innerTextField()
                        }
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear search",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                },
            )
        }
        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "No matching chats",
                    color = colors.textSecondary,
                    style = BotForgeType.title,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Clear filter",
                    color = colors.accent,
                    style = BotForgeType.metric,
                    modifier = Modifier
                        .clickable {
                            query = ""
                            tab = FolderTab.ALL
                        }
                        .padding(6.dp),
                )
            }
        } else {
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
                        onDelete = {
                            store.sessionsById.remove(session.id)
                            store.sessionOrder.remove(session.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupBanner() {
    val colors = LocalBotForgeColors.current
    val store = LocalChatStore.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .background(colors.danger.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .border(1.dp, colors.danger.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "No model provider configured",
                color = colors.textPrimary,
                style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = "Tap to connect API key & model",
                color = colors.textSecondary,
                style = BotForgeType.timestamp,
            )
        }
        Text(
            text = "Configure",
            color = colors.accent,
            style = BotForgeType.metric.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier
                .clickable { store.settingsOpen.value = true }
                .padding(8.dp),
        )
        IconButton(onClick = { store.setupBannerDismissed.value = true }, modifier = Modifier.size(28.dp)) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss",
                tint = colors.textMuted,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ThreadRow(
    session: UiSession,
    active: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val running = store.activeRuns(session.id).isNotEmpty()
    var menuOpen by remember { mutableStateOf(false) }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> onTogglePin()
                SwipeToDismissBoxValue.EndToStart -> onToggleArchive()
                else -> Unit
            }
            false
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(
                    imageVector = Icons.Default.PushPin,
                    contentDescription = "Pin",
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Archive",
                    tint = colors.warning,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
    ) {
        Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (active) colors.surfaceElevated else colors.surface)
            .combinedClickable(onClick = onClick, onLongClick = { menuOpen = true })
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
            if (session.unread > 0) {
                UnreadBadge(session)
            }
        }
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "More",
                    tint = colors.textMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Pin") },
                    onClick = {
                        menuOpen = false
                        onTogglePin()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Mute") },
                    onClick = {
                        menuOpen = false
                        onToggleMute()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Archive") },
                    onClick = {
                        menuOpen = false
                        onToggleArchive()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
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
            color = colors.onAccent,
            style = BotForgeType.timestamp,
        )
    }
}

enum class FolderTab(val label: String) {
    ALL("All"),
    AGENTS("Agents"),
    TASKS("Tasks"),
    PINNED("Pinned"),
    ARCHIVED("Archived"),
}
