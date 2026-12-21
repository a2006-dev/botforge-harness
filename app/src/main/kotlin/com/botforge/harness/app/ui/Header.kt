package com.botforge.harness.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.botforge.harness.app.ApprovalActivity
import com.botforge.harness.app.PluginMarketActivity
import kotlinx.coroutines.delay

@Composable
fun TopHeader(
    sessionId: String,
    showBack: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    val session = store.sessionsById[sessionId]
    val run = store.activeRuns(sessionId).firstOrNull()
    val approval = store.approvals.firstOrNull { it.sessionId == sessionId }
    val streaming = store.messagesById.values.any { it.streaming && it.sessionId == sessionId }
    var menuOpen by remember { mutableStateOf(false) }
    var memoryFlash by remember { mutableStateOf(false) }
    LaunchedEffect(store.memoryUpdatedAt.value) {
        if (store.memoryUpdatedAt.value > 0L) {
            memoryFlash = true
            delay(MEMORY_FLASH_MS)
            memoryFlash = false
        }
    }
    val subtitle = when {
        approval != null -> "Awaiting approval"
        run != null && run.activeToolName != null ->
            "Running ${run.activeToolName} (${run.toolIndex}/${run.toolTotal})"
        run != null || streaming -> "Thinking…"
        memoryFlash -> "Memory updated"
        else -> "Online"
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(colors.surfaceTranslucent)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(colors.surface.copy(alpha = 0.22f), Color.Transparent),
                    ),
                )
            }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(colors.accent.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = (session?.title ?: "A").take(1).uppercase(),
                color = colors.accent,
                style = BotForgeType.title.copy(fontWeight = FontWeight.Bold),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session?.title ?: "BotForge",
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Text(
                text = subtitle,
                color = when (subtitle) {
                    "Awaiting approval" -> colors.warning
                    "Online" -> colors.textSecondary
                    else -> colors.accent
                },
                style = BotForgeType.metric,
                maxLines = 1,
            )
        }
        IconButton(onClick = onSearch, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search in chat",
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = {
                if (store.inspectorOpen.value) vm.closeInspector() else vm.openInspector(InspectorTab.TOOL_TRACE)
            },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Menu,
                contentDescription = "Toggle inspector",
                tint = if (store.inspectorOpen.value) colors.accent else colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Menu",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Settings") },
                    onClick = {
                        menuOpen = false
                        onOpenSettings()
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
                DropdownMenuItem(
                    text = { Text("Start Harness Service") },
                    onClick = {
                        menuOpen = false
                        vm.startHarnessService()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Request Shizuku permission") },
                    onClick = {
                        menuOpen = false
                        vm.requestShizukuPermission()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Theme: ${store.themeMode.value.name.lowercase()}") },
                    onClick = {
                        menuOpen = false
                        vm.toggleTheme()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Inspector") },
                    onClick = {
                        menuOpen = false
                        if (store.inspectorOpen.value) vm.closeInspector() else vm.openInspector(InspectorTab.TOOL_TRACE)
                    },
                )
            }
        }
    }
}

private const val MEMORY_FLASH_MS = 2500L
