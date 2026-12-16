package com.botforge.harness.tools

import com.botforge.harness.core.DEFAULT_MAX_RESULT_CHARS
import com.botforge.harness.core.TOOL_RESULT_TRUNCATED_MARKER
import com.botforge.harness.core.ToolResult

interface ToolResultLimiter {
    fun limit(result: ToolResult): ToolResult
    fun limit(result: ToolResult, maxChars: Int): ToolResult
    fun limitText(text: String, maxChars: Int = DEFAULT_MAX_RESULT_CHARS): String
}

class DefaultToolResultLimiter(
    private val defaultMaxChars: Int = DEFAULT_MAX_RESULT_CHARS,
) : ToolResultLimiter {

    override fun limit(result: ToolResult): ToolResult = limit(result, defaultMaxChars)

    override fun limit(result: ToolResult, maxChars: Int): ToolResult = when (result) {
        is ToolResult.Success -> result.copy(content = limitText(result.content, maxChars))
        is ToolResult.Failure -> result.copy(error = limitText(result.error, maxChars))
        is ToolResult.Progress -> result.copy(note = limitText(result.note, maxChars))
        is ToolResult.Denied -> result.copy(reason = limitText(result.reason, maxChars))
    }

    override fun limitText(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        val marker = TOOL_RESULT_TRUNCATED_MARKER
        val chars = text.codePointCount(0, text.length)
        val markerChars = marker.length
        if (chars + markerChars <= maxChars) return text
        if (maxChars <= markerChars) return marker.substring(0, maxChars)
        val keep = maxChars - markerChars
        return takeCodePoints(text, keep) + marker
    }

    private fun takeCodePoints(text: String, count: Int): String {
        if (count <= 0) return ""
        val total = text.codePointCount(0, text.length)
        if (count >= total) return text
        val end = text.offsetByCodePoints(0, count)
        return text.substring(0, end)
    }
}
