package com.botforge.harness.runtime

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.TokenMeasurement
import com.botforge.harness.core.TokenMeter
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.Usage
import java.util.concurrent.ConcurrentHashMap

class DefaultTokenMeter : TokenMeter {

    private val measured = ConcurrentHashMap<String, TokenMeasurement>()
    private val anchorRunIds = ConcurrentHashMap<String, Boolean>()

    override fun measure(messages: List<ChatMessage>, tools: List<ToolSpec>): TokenMeasurement {
        val input = estimatePrompt(messages, tools)
        return TokenMeasurement(
            inputTokens = input,
            outputTokens = 0,
            totalTokens = input,
            estimated = true,
        )
    }

    override fun recordUsage(runId: String, usage: Usage) {
        anchorRunIds[runId] = true
        measured[runId] = TokenMeasurement(
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            totalTokens = usage.inputTokens + usage.outputTokens,
            estimated = false,
        )
    }

    override fun snapshot(runId: String): TokenMeasurement =
        measured[runId] ?: TokenMeasurement(
            inputTokens = 0,
            outputTokens = 0,
            totalTokens = 0,
            estimated = true,
        )

    fun recordMeasurement(runId: String, measurement: TokenMeasurement) {
        if (anchorRunIds[runId] == true) return
        measured[runId] = measurement
    }

    fun overwriteMeasurement(runId: String, measurement: TokenMeasurement) {
        measured[runId] = measurement
        if (!measurement.estimated) anchorRunIds[runId] = true
    }

    fun forget(runId: String) {
        measured.remove(runId)
        anchorRunIds.remove(runId)
    }

    private fun estimatePrompt(messages: List<ChatMessage>, tools: List<ToolSpec>): Int {
        var total = 0
        for (message in messages) {
            total += MESSAGE_OVERHEAD_TOKENS
            total += estimateText(message.content)
            message.name?.let { total += estimateText(it) }
            for (call in message.toolCalls) {
                total += estimateText(call.name)
                total += estimateText(call.arguments.toString())
            }
        }
        for (tool in tools) {
            total += TOOL_OVERHEAD_TOKENS
            total += estimateText(tool.name)
            total += estimateText(tool.description)
            total += estimateText(tool.parameters.toJson().toString())
            tool.outputSchema?.let { total += estimateText(it.toJson().toString()) }
        }
        return total
    }
}

const val MESSAGE_OVERHEAD_TOKENS: Int = 4
const val TOOL_OVERHEAD_TOKENS: Int = 12
const val LATIN_TOKENS_PER_CHAR: Double = 0.25

fun estimateText(text: String): Int {
    if (text.isEmpty()) return 0
    var cjk = 0
    var other = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (isCjkCodePoint(cp)) cjk++ else other++
        i += Character.charCount(cp)
    }
    val latin = (other * LATIN_TOKENS_PER_CHAR).toInt()
    val latinRemainder = if (other % 4 == 0) 0 else 1
    return cjk + latin + latinRemainder
}

fun isCjkCodePoint(cp: Int): Boolean = when {
    cp in 0x4E00..0x9FFF -> true
    cp in 0x3400..0x4DBF -> true
    cp in 0xF900..0xFAFF -> true
    cp in 0x20000..0x2A6DF -> true
    cp in 0x2A700..0x2B73F -> true
    cp in 0x2B740..0x2B81F -> true
    cp in 0x2B820..0x2CEAF -> true
    cp in 0x2CEB0..0x2EBEF -> true
    cp in 0x30000..0x3134F -> true
    cp in 0x3000..0x303F -> true
    cp in 0xFF00..0xFFEF -> true
    cp in 0x3040..0x30FF -> true
    cp in 0xAC00..0xD7AF -> true
    else -> false
}
