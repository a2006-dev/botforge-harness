package com.botforge.harness.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class IdempotencyKeyTest {

    private fun args(vararg pairs: Pair<String, JsonPrimitive>) = JsonObject(pairs.toMap())

    @Test
    fun canonicalArgsHashIsStableAcrossKeyOrdering() {
        val first = args("a" to JsonPrimitive(1), "b" to JsonPrimitive("x"))
        val second = args("b" to JsonPrimitive("x"), "a" to JsonPrimitive(1))
        assertEquals(canonicalArgsHash("tool", first), canonicalArgsHash("tool", second))
        assertEquals(64, canonicalArgsHash("tool", first).length)
    }

    @Test
    fun canonicalArgsHashIsStableForNestedObjectKeyOrdering() {
        val first = HarnessJson.parseToJsonElement("""{"outer":{"b":2,"a":{"y":true,"x":[1,2]}}}""")
        val second = HarnessJson.parseToJsonElement("""{"outer":{"a":{"x":[1,2],"y":true},"b":2}}""")
        assertEquals(canonicalArgsHash("tool", first), canonicalArgsHash("tool", second))
    }

    @Test
    fun canonicalArgsHashChangesWhenValueChanges() {
        val first = args("a" to JsonPrimitive(1), "b" to JsonPrimitive("x"))
        val changedValue = args("a" to JsonPrimitive(2), "b" to JsonPrimitive("x"))
        val changedType = args("a" to JsonPrimitive("1"), "b" to JsonPrimitive("x"))
        assertNotEquals(canonicalArgsHash("tool", first), canonicalArgsHash("tool", changedValue))
        assertNotEquals(canonicalArgsHash("tool", first), canonicalArgsHash("tool", changedType))
        assertNotEquals(canonicalArgsHash("tool", first), canonicalArgsHash("other-tool", first))
    }

    @Test
    fun canonicalArgsHashHandlesNullArgs() {
        val hash = canonicalArgsHash("tool", null)
        assertEquals(64, hash.length)
        assertEquals(hash, canonicalArgsHash("tool", null))
        assertNotEquals(hash, canonicalArgsHash("tool", JsonObject(emptyMap())))
    }

    @Test
    fun idempotencyKeyIsDeterministicForIdenticalInputs() {
        val hash = canonicalArgsHash("read_file", args("path" to JsonPrimitive("/a.txt")))
        val first = idempotencyKey("run-1", 3, "read_file", hash)
        val second = idempotencyKey("run-1", 3, "read_file", hash)
        assertEquals(first, second)
        assertEquals(64, first.length)
        assertTrue(first.all { it in "0123456789abcdef" })
    }

    @Test
    fun idempotencyKeyDiffersWhenAnyInputPartDiffers() {
        val hash = canonicalArgsHash("read_file", args("path" to JsonPrimitive("/a.txt")))
        val base = idempotencyKey("run-1", 3, "read_file", hash)
        assertNotEquals(base, idempotencyKey("run-2", 3, "read_file", hash))
        assertNotEquals(base, idempotencyKey("run-1", 4, "read_file", hash))
        assertNotEquals(base, idempotencyKey("run-1", 3, "write_file", hash))
        assertNotEquals(base, idempotencyKey("run-1", 3, "read_file", "other-hash"))
    }

    @Test
    fun ledgerEntryKeepsDefaultedIdempotencyFields() {
        val entry = ToolLedgerEntry(
            runId = "run-1",
            callId = "call-1",
            toolName = "read_file",
            state = ToolLedgerState.PENDING,
            updatedAt = 10L,
        )
        assertEquals("", entry.argsHash)
        assertEquals("", entry.idempotencyKey)
        val filled = entry.copy(argsHash = "h", idempotencyKey = "k")
        assertEquals("h", filled.argsHash)
        assertEquals("k", filled.idempotencyKey)
    }
}
