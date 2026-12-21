package com.botforge.harness.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    val errors = validateElement(schema, json, "\$")
    return if (errors.isEmpty()) Validation.OK else Validation.invalid(*errors.toTypedArray())
}

private val VALID_TYPES: Set<String> = setOf("string", "number", "integer", "boolean", "array", "object", "null")

private fun validateElement(schema: JsonSchema, value: JsonElement, path: String): List<String> {
    val raw = schema.raw
    if (raw.containsKey("\$ref")) {
        return listOf("path=$path constraint=\$ref actual=${raw["\$ref"]} error=ref-not-supported")
    }
    val errors = mutableListOf<String>()
    val declaredTypes = declaredTypes(raw)
    if (declaredTypes.isNotEmpty()) {
        val actualType = jsonTypeName(value)
        if (declaredTypes.none { matchesType(it, value) }) {
            errors.add("path=$path expected=${declaredTypes.joinToString("|")} actual=$actualType")
            return errors
        }
    }
    val enumValues = raw["enum"] as? JsonArray
    if (enumValues != null && enumValues.none { sameJsonValue(it, value) }) {
        errors.add(
            "path=$path expected=enum[${enumValues.joinToString(",") { HarnessJson.encode(it) }}] " +
                "actual=${HarnessJson.encode(value)}",
        )
        return errors
    }
    errors.addAll(validateNumber(raw, value, path))
    errors.addAll(validateString(raw, value, path))
    when (value) {
        is JsonArray -> errors.addAll(validateArray(raw, value, path))
        is JsonObject -> errors.addAll(validateObject(raw, value, path))
        else -> Unit
    }
    return errors
}

private fun declaredTypes(raw: JsonObject): List<String> {
    val element = raw["type"] ?: return emptyList()
    return when (element) {
        is JsonPrimitive -> if (element.isString) listOf(element.content) else emptyList()
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        else -> emptyList()
    }
}

private fun matchesType(type: String, value: JsonElement): Boolean {
    if (type !in VALID_TYPES) return true
    return when (type) {
        "string" -> value is JsonPrimitive && value !is JsonNull && value.isString
        "number" -> isNumber(value)
        "integer" -> isInteger(value)
        "boolean" -> primitiveContent(value)?.toBooleanStrictOrNull() != null
        "array" -> value is JsonArray
        "object" -> value is JsonObject
        "null" -> value is JsonNull
        else -> true
    }
}

private fun primitiveContent(value: JsonElement): String? {
    if (value !is JsonPrimitive) return null
    if (value is JsonNull) return null
    if (value.isString) return null
    return value.content
}

private fun isNumber(value: JsonElement): Boolean {
    val content = primitiveContent(value) ?: return false
    return content.toDoubleOrNull() != null
}

private fun isInteger(value: JsonElement): Boolean {
    val content = primitiveContent(value) ?: return false
    if (content.toLongOrNull() != null) return true
    val asDouble = content.toDoubleOrNull() ?: return false
    return asDouble.isFinite() && asDouble % 1.0 == 0.0
}

private fun jsonTypeName(value: JsonElement): String = when (value) {
    is JsonNull -> "null"
    is JsonObject -> "object"
    is JsonArray -> "array"
    is JsonPrimitive -> when {
        value.isString -> "string"
        value.content.toBooleanStrictOrNull() != null -> "boolean"
        value.content.toDoubleOrNull() != null -> "number"
        else -> "string"
    }
}

private fun sameJsonValue(expected: JsonElement, actual: JsonElement): Boolean {
    if (expected == actual) return true
    if (expected is JsonPrimitive && actual is JsonPrimitive) {
        if (expected.isString != actual.isString) return false
        return expected.content == actual.content
    }
    return false
}

private fun validateNumber(raw: JsonObject, value: JsonElement, path: String): List<String> {
    if (!isNumber(value)) return emptyList()
    val actual = (value as JsonPrimitive).content
    val number = actual.toDoubleOrNull() ?: return emptyList()
    val errors = mutableListOf<String>()
    numberBound(raw, "minimum")?.let { bound ->
        if (number < bound) errors.add("path=$path constraint=minimum:$bound actual=$actual")
    }
    numberBound(raw, "maximum")?.let { bound ->
        if (number > bound) errors.add("path=$path constraint=maximum:$bound actual=$actual")
    }
    return errors
}

private fun numberBound(raw: JsonObject, key: String): Double? =
    (raw[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()

private fun validateString(raw: JsonObject, value: JsonElement, path: String): List<String> {
    if (value !is JsonPrimitive || !value.isString) return emptyList()
    val length = value.content.length
    val errors = mutableListOf<String>()
    numberBound(raw, "minLength")?.let { bound ->
        if (length < bound) errors.add("path=$path constraint=minLength:${bound.toInt()} actual=length($length)")
    }
    numberBound(raw, "maxLength")?.let { bound ->
        if (length > bound) errors.add("path=$path constraint=maxLength:${bound.toInt()} actual=length($length)")
    }
    return errors
}

private fun validateArray(raw: JsonObject, value: JsonArray, path: String): List<String> {
    val errors = mutableListOf<String>()
    numberBound(raw, "minItems")?.let { bound ->
        if (value.size < bound) errors.add("path=$path constraint=minItems:${bound.toInt()} actual=size(${value.size})")
    }
    numberBound(raw, "maxItems")?.let { bound ->
        if (value.size > bound) errors.add("path=$path constraint=maxItems:${bound.toInt()} actual=size(${value.size})")
    }
    val itemsSchema = raw["items"] as? JsonObject
    if (itemsSchema != null) {
        val itemSchema = JsonSchema(itemsSchema)
        value.forEachIndexed { index, item ->
            errors.addAll(validateElement(itemSchema, item, "$path[$index]"))
        }
    }
    return errors
}

private fun declaredProperties(raw: JsonObject): Map<String, JsonSchema> {
    val properties = raw["properties"] as? JsonObject ?: return emptyMap()
    val result = LinkedHashMap<String, JsonSchema>()
    for ((name, element) in properties) {
        val child = element as? JsonObject ?: JsonObject(emptyMap())
        result[name] = JsonSchema(child)
    }
    return result
}

private fun validateObject(raw: JsonObject, value: JsonObject, path: String): List<String> {
    val errors = mutableListOf<String>()
    val declared = declaredProperties(raw)
    val required = (raw["required"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.content }
        ?: emptyList()
    for (name in required) {
        if (!value.containsKey(name)) {
            errors.add("path=$path.$name expected=required actual=missing")
        }
    }
    val additional = raw["additionalProperties"]
    val additionalSchema = (additional as? JsonObject)?.let { JsonSchema(it) }
    val allowAdditional = when {
        additional is JsonPrimitive -> !additional.isString && additional.content == "true"
        additionalSchema != null -> true
        else -> declared.isEmpty()
    }
    for ((name, child) in value) {
        val childSchema = declared[name]
        if (childSchema != null) {
            errors.addAll(validateElement(childSchema, child, "$path.$name"))
        } else if (additionalSchema != null) {
            errors.addAll(validateElement(additionalSchema, child, "$path.$name"))
        } else if (!allowAdditional) {
            errors.add("path=$path.$name expected=declared actual=unknown")
        }
    }
    return errors
}
