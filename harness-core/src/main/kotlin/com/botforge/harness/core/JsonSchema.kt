package com.botforge.harness.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class JsonSchema(val raw: JsonObject) {
    val type: String? get() = raw["type"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    val properties: Map<String, JsonSchema>
        get() = (raw["properties"] as? JsonObject)?.mapValues { JsonSchema(it.value as JsonObject) } ?: emptyMap()
    val required: Set<String>
        get() = (raw["required"] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.toSet() ?: emptySet()

    fun toJson(): JsonObject = raw

    companion object {
        fun parse(json: String): JsonSchema =
            JsonSchema(HarnessJson.parseToJsonElement(json) as JsonObject)

        fun objectOf(properties: Map<String, JsonSchema> = emptyMap(), required: List<String> = emptyList()): JsonSchema {
            val map = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            map["type"] = kotlinx.serialization.json.JsonPrimitive("object")
            if (properties.isNotEmpty()) {
                map["properties"] = JsonObject(properties.mapValues { it.value.raw })
            }
            if (required.isNotEmpty()) {
                map["required"] = kotlinx.serialization.json.JsonArray(
                    required.map { kotlinx.serialization.json.JsonPrimitive(it) }
                )
            }
            return JsonSchema(JsonObject(map))
        }

        val empty: JsonSchema = objectOf()
    }
}

object HarnessJson {
    val default: kotlinx.serialization.json.Json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun parseToJsonElement(text: String): kotlinx.serialization.json.JsonElement = default.parseToJsonElement(text)

    fun encode(element: kotlinx.serialization.json.JsonElement): String =
        default.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), element)

    fun encodeSchema(schema: JsonSchema): String = encode(schema.raw)
}

enum class ValidationStatus { OK, INVALID, MISSING }

data class Validation(
    val status: ValidationStatus = ValidationStatus.OK,
    val errors: List<String> = emptyList(),
) {
    val isOk: Boolean get() = status == ValidationStatus.OK

    companion object {
        val OK: Validation = Validation()
        fun invalid(vararg errors: String): Validation =
            Validation(ValidationStatus.INVALID, errors.toList())
        fun of(ok: Boolean, vararg errors: String): Validation =
            if (ok) OK else invalid(*errors)
    }
}

internal fun validateRequiredFields(json: JsonObject, fields: List<String>): Validation {
    val missing = fields.filter { !json.containsKey(it) }
    return if (missing.isEmpty()) Validation.OK
    else Validation.invalid("missing fields: ${missing.joinToString(", ")}")
}

internal fun validateAgainstSchema(schema: JsonSchema, json: JsonObject): Validation {
    val declared = schema.properties
    if (declared.isEmpty()) return Validation.OK
    val missing = schema.required.filter { !json.containsKey(it) }
    val unknown = json.keys.filter { it !in declared }
    val errors = buildList {
        if (missing.isNotEmpty()) add("missing required fields: ${missing.joinToString(", ")}")
        if (unknown.isNotEmpty()) add("unknown fields: ${unknown.joinToString(", ")}")
    }
    return if (errors.isEmpty()) Validation.OK else Validation.invalid(*errors.toTypedArray())
}
