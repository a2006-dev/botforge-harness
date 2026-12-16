package com.botforge.harness.tools

import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.TOOL_RESULT_TRUNCATED_MARKER
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DefaultToolRegistryTest {

    private class FakeExecutor(override val spec: ToolSpec) : ToolExecutor {
        override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> =
            flowOf(ToolResult.Success(call.callId, spec.name))
    }

    private fun spec(name: String) = ToolSpec(name = name, description = name, parameters = JsonSchema.empty)

    @Test
    fun registerLookupUnregisterAndListing() {
        val registry = DefaultToolRegistry()
        val first = FakeExecutor(spec("alpha"))
        val second = FakeExecutor(spec("alpha"))
        val zeta = FakeExecutor(spec("zeta"))
        assertNull(registry.get("missing"))
        registry.unregister("missing")
        assertTrue(registry.isEmpty())
        registry.register(first.spec, first)
        assertSame(first, registry.get("alpha"))
        registry.register(second.spec, second)
        assertSame(second, registry.get("alpha"))
        registry.register(zeta.spec, zeta)
        assertEquals(2, registry.size())
        assertEquals(listOf("alpha", "zeta"), registry.listNames())
        assertEquals(listOf("alpha", "zeta"), registry.list().map { it.name })
        registry.unregister("alpha")
        assertNull(registry.get("alpha"))
        assertEquals(listOf("zeta"), registry.listNames())
    }
}

class DefaultToolResultLimiterTest {

    private val limiter = DefaultToolResultLimiter()
    private val marker = TOOL_RESULT_TRUNCATED_MARKER
    private val text = "abcdefghij"

    @Test
    fun limitTextTruncatesOnlyWhenOverBudget() {
        assertEquals(text, limiter.limitText(text, text.length + marker.length))
        assertEquals("abcde" + marker, limiter.limitText(text, 5 + marker.length))
        assertEquals(marker, limiter.limitText(text, marker.length))
        assertEquals(marker.substring(0, 3), limiter.limitText(text, 3))
        assertEquals("", limiter.limitText(text, 0))
    }

    @Test
    fun limitRewritesTheFieldMatchingTheResultType() {
        val maxChars = 4 + marker.length
        val expected = "abcd" + marker
        assertEquals(ToolResult.Success("c1", expected), limiter.limit(ToolResult.Success("c1", text), maxChars))
        assertEquals(ToolResult.Failure("c2", expected), limiter.limit(ToolResult.Failure("c2", text), maxChars))
        assertEquals(ToolResult.Progress("c3", expected), limiter.limit(ToolResult.Progress("c3", text), maxChars))
        assertEquals(ToolResult.Denied("c4", expected), limiter.limit(ToolResult.Denied("c4", text), maxChars))
    }
}
