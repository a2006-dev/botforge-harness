package com.botforge.harness.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.botforge.harness.app.ModelSettings

@Composable
fun SettingsDialog(onDismiss: () -> Unit) {
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val initial = remember { vm.loadModelSettings() }
    var providerType by remember { mutableStateOf(initial.providerType) }
    var apiEndpoint by remember { mutableStateOf(initial.apiEndpoint) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var modelName by remember { mutableStateOf(initial.modelName) }
    var inputTokenText by remember { mutableStateOf(initial.maxInputTokensPerRun.toString()) }
    var outputTokenText by remember { mutableStateOf(initial.maxOutputTokensPerRun.toString()) }
    var costText by remember { mutableStateOf(initial.maxCostUsdPerRun.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Model settings", color = colors.textPrimary) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = providerType,
                    onValueChange = { providerType = it },
                    label = { Text("Provider type") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiEndpoint,
                    onValueChange = { apiEndpoint = it },
                    label = { Text("API endpoint") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("Model name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = inputTokenText,
                    onValueChange = { inputTokenText = it },
                    label = { Text("Max input tokens per run (0 = off)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = outputTokenText,
                    onValueChange = { outputTokenText = it },
                    label = { Text("Max output tokens per run (0 = off)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = costText,
                    onValueChange = { costText = it },
                    label = { Text("Max cost USD per run (0 = off)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Shell tiers: ${vm.shellTierSummary().ifBlank { "none" }}",
                        color = colors.textMuted,
                        style = BotForgeType.metric,
                    )
                }
                if (vm.store.serviceStatus.value.isNotBlank()) {
                    Text(
                        text = vm.store.serviceStatus.value,
                        color = colors.textSecondary,
                        style = BotForgeType.metric,
                    )
                }
                if (vm.store.shizukuStatus.value.isNotBlank()) {
                    Text(
                        text = vm.store.shizukuStatus.value,
                        color = colors.textSecondary,
                        style = BotForgeType.metric,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.saveModelSettings(
                    ModelSettings(
                        providerType = providerType.trim(),
                        apiEndpoint = apiEndpoint.trim(),
                        apiKey = apiKey.trim(),
                        modelName = modelName.trim(),
                        maxInputTokensPerRun = inputTokenText.trim().toIntOrNull() ?: 0,
                        maxOutputTokensPerRun = outputTokenText.trim().toIntOrNull() ?: 0,
                        maxCostUsdPerRun = costText.trim().toDoubleOrNull() ?: 0.0,
                    )
                )
                onDismiss()
            }) {
                Text("Save", color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary)
            }
        },
        containerColor = colors.surfaceElevated,
    )
}

@Composable
fun CommandPaletteDialog(onDismiss: () -> Unit) {
    val vm = LocalViewModel.current
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    var query by remember { mutableStateOf("") }
    val actions: List<Pair<String, () -> Unit>> = remember {
        listOf(
            "New thread" to { vm.createThread() },
            "Open settings" to { store.settingsOpen.value = true },
            "Toggle theme" to { vm.toggleTheme() },
            "Start Harness service" to { vm.startHarnessService() },
            "Request Shizuku permission" to { vm.requestShizukuPermission() },
            "Open Inspector · Tools" to { vm.openInspector(InspectorTab.TOOL_TRACE) },
            "Open Inspector · Memory" to { vm.openInspector(InspectorTab.MEMORY) },
            "Open Inspector · Artifacts" to { vm.openInspector(InspectorTab.ARTIFACTS) },
            "Compact memory context" to { vm.runSlashCommand("/compact") },
            "Open plugin market" to { vm.runSlashCommand("/market") },
        )
    }
    val filtered = actions.filter { fuzzyMatch(it.first, query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Command palette", color = colors.textPrimary) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("Search actions") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    filtered.forEach { action ->
                        TextButton(
                            onClick = {
                                action.second()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = action.first,
                                color = colors.textPrimary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = colors.accent)
            }
        },
        containerColor = colors.surfaceElevated,
    )
}

@Composable
fun SearchInChatDialog(sessionId: String, onDismiss: () -> Unit) {
    val store = LocalChatStore.current
    val colors = LocalBotForgeColors.current
    val query = store.searchQuery.value
    val messages = store.messageIds(sessionId)
        .mapNotNull { store.messagesById[it] }
        .filter { it.text.isNotBlank() && fuzzyMatch(it.text, query) }
        .takeLast(20)
    AlertDialog(
        onDismissRequest = {
            store.searchQuery.value = ""
            onDismiss()
        },
        title = { Text("Search in chat", color = colors.textPrimary) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { store.searchQuery.value = it },
                    singleLine = true,
                    label = { Text("Query") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${messages.size} matches",
                    color = colors.textSecondary,
                    style = BotForgeType.metric,
                )
                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    messages.forEach { message ->
                        Text(
                            text = truncateLines(message.text, 3),
                            color = colors.textSecondary,
                            style = BotForgeType.metric,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                store.searchQuery.value = ""
                onDismiss()
            }) {
                Text("Close", color = colors.accent)
            }
        },
        containerColor = colors.surfaceElevated,
    )
}
