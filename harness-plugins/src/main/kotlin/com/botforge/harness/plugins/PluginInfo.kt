package com.botforge.harness.plugins

data class PluginInfo(
    val id: String,
    val manifest: PluginManifest,
    val directory: String? = null,
    val state: PluginState = PluginState.DISCOVERED,
    val available: Boolean = true,
    val missingTools: List<String> = emptyList(),
    val missingSkills: List<String> = emptyList(),
    val missingServices: List<String> = emptyList(),
    val lastError: String? = null,
)

enum class PluginState {
    DISCOVERED,
    ENABLED,
    DISABLED,
    FAILED,
}

data class PluginScanIssue(
    val directory: String,
    val manifestPath: String?,
    val reason: String,
)
