package com.botforge.harness.runtime

import com.botforge.harness.core.ToolResultPruner

class DefaultToolResultPruner(
    private val defaultHeadChars: Int = DEFAULT_HEAD_CHARS,
    private val defaultTailChars: Int = DEFAULT_TAIL_CHARS,
) : ToolResultPruner {

    override fun prune(content: String, budgetChars: Int): String {
        val chars = content.codePointCount(0, content.length)
        if (budgetChars <= 0 || chars <= budgetChars) return content
        if (chars <= 1) return content

        val markerLength = marker(0).length
        if (budgetChars <= markerLength) return takeHeadCodePoints(content, budgetChars)

        val available = budgetChars - markerLength
        val headCount = minOf(defaultHeadChars, available / 2)
        val tailCount = minOf(defaultTailChars, available - headCount)
        val head = takeHeadCodePoints(content, headCount)
        val tail = takeTailCodePoints(content, tailCount)
        val omitted = chars - head.codePointCount(0, head.length) - tail.codePointCount(0, tail.length)
        if (omitted <= 0) return content
        val markerText = marker(omitted)
        if (head.length + markerText.length + tail.length > budgetChars) {
            val overflow = head.length + markerText.length + tail.length - budgetChars
            val trimmedTail = dropLastCodePoints(tail, overflow)
            val trimmedOmitted = omitted + (tail.codePointCount(0, tail.length) - trimmedTail.codePointCount(0, trimmedTail.length))
            return head + marker(trimmedOmitted) + trimmedTail
        }
        return head + markerText + tail
    }

    fun marker(omitted: Int): String = "[... $omitted 字符省略 ...]"

    private fun takeHeadCodePoints(text: String, count: Int): String {
        if (count <= 0) return ""
        val chars = text.codePointCount(0, text.length)
        if (count >= chars) return text
        val end = text.offsetByCodePoints(0, count)
        return text.substring(0, end)
    }

    private fun takeTailCodePoints(text: String, count: Int): String {
        if (count <= 0) return ""
        val chars = text.codePointCount(0, text.length)
        if (count >= chars) return text
        val start = text.offsetByCodePoints(text.length, -count)
        return text.substring(start)
    }

    private fun dropLastCodePoints(text: String, count: Int): String {
        if (count <= 0 || text.isEmpty()) return text
        val chars = text.codePointCount(0, text.length)
        val drop = minOf(count, chars)
        val end = text.offsetByCodePoints(text.length, -drop)
        return text.substring(0, end)
    }

    companion object {
        const val DEFAULT_HEAD_CHARS: Int = 512
        const val DEFAULT_TAIL_CHARS: Int = 512
    }
}
