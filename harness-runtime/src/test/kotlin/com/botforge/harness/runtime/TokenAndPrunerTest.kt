package com.botforge.harness.runtime

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.MessageRole
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TokenEstimationTest {

    @Test
    fun estimateTextCountsCjkAndLatinCharacters() {
        assertEquals(0, estimateText(""))
        assertEquals(1, estimateText("abcd"))
        assertEquals(2, estimateText("abcdefgh"))
        assertEquals(3, estimateText("中文ab"))
        assertTrue(isCjkCodePoint(0x4E2D))
        assertFalse(isCjkCodePoint('a'.code))
    }

    @Test
    fun measureChargesOverheadForMessagesCallsAndTools() {
        val meter = DefaultTokenMeter()
        val call = ToolCall("c1", "abcd")
        val assistant = ChatMessage(MessageRole.ASSISTANT, "", toolCalls = listOf(call))
        val messageTokens = MESSAGE_OVERHEAD_TOKENS + estimateText("abcd") + estimateText(call.arguments.toString())
        assertEquals(messageTokens, meter.measure(listOf(assistant), emptyList()).inputTokens)
        val spec = ToolSpec(name = "t", description = "abcd", parameters = JsonSchema.empty)
        val toolTokens = TOOL_OVERHEAD_TOKENS + estimateText("t") + estimateText("abcd") +
            estimateText(spec.parameters.toJson().toString())
        assertEquals(messageTokens + toolTokens, meter.measure(listOf(assistant), listOf(spec)).inputTokens)
    }
}

class ToolResultPruningTest {

    @Test
    fun pruneKeepsHeadAndTailAroundOmissionMarker() {
        val pruner = DefaultToolResultPruner(defaultHeadChars = 2, defaultTailChars = 2)
        val content = "abcdefghijklmnopqrstuvwxyz0123"
        assertEquals(content, pruner.prune(content, 30))
        assertEquals(content, pruner.prune(content, 0))
        val trimmed = "ab[... 26 字符省略 ...]23"
        assertEquals(trimmed, pruner.prune(content, 25))
        assertEquals(trimmed, pruner.prune(content, 22))
    }

    @Test
    fun pruneAppliesDefaultBudgetsAndHeadOnlyFallback() {
        assertEquals(
            "a".repeat(512) + "[... 976 字符省略 ...]" + "a".repeat(512),
            DefaultToolResultPruner().prune("a".repeat(2000), 1200),
        )
        val content = "abcdefghijklmnopqrstuvwxyz0123"
        assertEquals("abcdefghijklmnop", DefaultToolResultPruner().prune(content, 16))
        assertEquals("abcde", DefaultToolResultPruner().prune(content, 5))
    }
}
