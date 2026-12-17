package com.botforge.harness.plugins

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class PluginManifest(
    val id: String,
    val name: String = "",
    val version: String = "0.0.0",
    val apiVersion: Int = 1,
    val requires: List<String> = emptyList(),
    val tools: List<String> = emptyList(),
    val skills: List<String> = emptyList(),
    val enabled: Boolean = false,
    val config: JsonObject = JsonObject(emptyMap()),
    val declarativeTools: List<DeclarativeToolSpec> = emptyList(),
    val declarativeSkills: List<DeclarativeSkillSpec> = emptyList(),
) {
    companion object {
        val supportedApiVersion: Int = 1

        val json: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun parse(text: String): PluginManifest = json.decodeFromString(serializer(), text)

        fun parseOrNull(text: String): PluginManifest? =
            runCatching { parse(text) }.getOrNull()
    }
}
