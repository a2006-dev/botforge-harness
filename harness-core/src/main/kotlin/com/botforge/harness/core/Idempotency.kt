package com.botforge.harness.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

fun canonicalArgsHash(toolName: String, args: JsonElement?): String {
    val canonical = canonicalJson(args ?: JsonNull)
    return sha256Hex(toolName + "\u0000" + canonical)
}

fun idempotencyKey(runId: String, step: Int, toolName: String, argsHash: String): String =
    sha256Hex("$runId|$step|$toolName|$argsHash")

private fun canonicalJson(element: JsonElement): String = when (element) {
    is JsonObject -> element.keys.sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { key ->
        JsonPrimitive(key).toString() + ":" + canonicalJson(element.getValue(key))
    }
    is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJson(it) }
    is JsonNull -> "null"
    is JsonPrimitive -> element.toString()
}

private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()

private fun sha256Hex(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    val builder = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val value = byte.toInt() and 0xFF
        builder.append(HEX_DIGITS[value ushr 4])
        builder.append(HEX_DIGITS[value and 0x0F])
    }
    return builder.toString()
}
