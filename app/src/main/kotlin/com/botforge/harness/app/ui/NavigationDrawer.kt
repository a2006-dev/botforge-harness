package com.botforge.harness.app.ui

import android.content.Intent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.botforge.harness.app.ApprovalActivity
import com.botforge.harness.app.PluginMarketActivity

@Composable
fun NavigationDrawerContent(onClose: () -> Unit) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val context = LocalContext.current
    val pendingApprovals = store.approvals.size
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(colors.accent, androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "BF",
                    color = colors.onAccent,
                    style = BotForgeType.title.copy(fontWeight = FontWeight.Bold),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = "BotForge",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                val model = store.configuredModel.value
                Text(
                    text = if (model.isNullOrBlank()) "No provider configured" else model,
                    color = if (model.isNullOrBlank()) colors.danger else colors.textSecondary,
                    style = BotForgeType.metric,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        DrawerItem(
            icon = Icons.Default.List,
            label = "New Chat",
            onClick = {
                vm.createThread()
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.Settings,
            label = "Settings",
            onClick = {
                store.settingsOpen.value = true
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.CheckCircle,
            label = "Model Providers",
            onClick = {
                store.settingsOpen.value = true
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.Extension,
            label = "Plugin Market",
            onClick = {
                runCatching { context.startActivity(Intent(context, PluginMarketActivity::class.java)) }
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.Shield,
            label = "Approvals",
            badge = pendingApprovals,
            onClick = {
                runCatching { context.startActivity(Intent(context, ApprovalActivity::class.java)) }
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.DarkMode,
            label = "Theme · ${store.themeMode.value.name.lowercase()}",
            onClick = {
                vm.toggleTheme()
                onClose()
            },
        )
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = colors.borderSubtle)
        Text(
            text = "DEVELOPER",
            color = colors.textMuted,
            style = BotForgeType.timestamp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        DrawerItem(
            icon = Icons.Default.PlayArrow,
            label = "Start Harness Service",
            onClick = {
                vm.startHarnessService()
                onClose()
            },
        )
        DrawerItem(
            icon = Icons.Default.Security,
            label = "Request Shizuku permission",
            onClick = {
                vm.requestShizukuPermission()
                onClose()
            },
        )
    }
}

@Composable
private fun DrawerItem(
    icon: ImageVector,
    label: String,
    badge: Int = 0,
    onClick: () -> Unit,
) {
    val colors = LocalBotForgeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            color = colors.textPrimary,
            style = BotForgeType.title,
            modifier = Modifier.weight(1f),
        )
        if (badge > 0) {
            Box(
                modifier = Modifier
                    .background(colors.accent, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = if (badge > 99) "99+" else badge.toString(),
                    color = colors.onAccent,
                    style = BotForgeType.timestamp,
                )
            }
        }
    }
}
