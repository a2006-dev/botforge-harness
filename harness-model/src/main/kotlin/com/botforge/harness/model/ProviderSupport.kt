package com.botforge.harness.model

import com.botforge.harness.core.HarnessJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull()

internal fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun parseArgumentsLenient(raw: String): JsonObject {
    if (raw.isBlank()) return JsonObject(emptyMap())
    val parsed = runCatching { HarnessJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    return parsed ?: JsonObject(mapOf("raw" to JsonPrimitive(raw)))
}
