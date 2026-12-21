package com.botforge.harness.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContextResultInjectedIdsTest {

    @Test
    fun injectedMemoryIdsDefaultsToEmpty() {
        val result = ContextResult(renderedPrompt = "prompt", contextUsage = 0.0)
        assertEquals(emptyList<String>(), result.injectedMemoryIds)
        assertTrue(result.injectedMemoryIds.isEmpty())
    }

    @Test
    fun injectedMemoryIdsArePreservedWhenProvided() {
        val ids = listOf("mem-1", "mem-2")
        val result = ContextResult(
            renderedPrompt = "prompt",
            contextUsage = 0.25,
            injectedMemoryIds = ids,
        )
        assertEquals(ids, result.injectedMemoryIds)
        assertEquals(result, result.copy())
    }
}
