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
        if (budgetChars <= marker(0).length) return takeHeadCodePoints(content, budgetChars)

        var headCount = minOf(defaultHeadChars, (budgetChars - marker(chars).length) / 2)
        var tailCount = minOf(defaultTailChars, budgetChars - marker(chars).length - headCount)
        var placed = headCount + tailCount
        if (placed <= 0) return takeHeadCodePoints(content, budgetChars)

        var omitted = chars - placed
        var result = render(content, headCount, tailCount, omitted)
        var overflow = result.length - budgetChars

        while (overflow > 0 && placed > 0) {
            val reduce = minOf(overflow, placed)
            val fromTail = minOf(reduce, tailCount)
            tailCount -= fromTail
            val fromHead = reduce - fromTail
            headCount -= fromHead
            placed = headCount + tailCount
            if (placed <= 0) return takeHeadCodePoints(content, budgetChars)
            omitted = chars - placed
            result = render(content, headCount, tailCount, omitted)
            overflow = result.length - budgetChars
        }
        return result
    }

    fun marker(omitted: Int): String = "[... $omitted 字符省略 ...]"

    private fun render(content: String, headCount: Int, tailCount: Int, omitted: Int): String =
        takeHeadCodePoints(content, headCount) + marker(omitted) + takeTailCodePoints(content, tailCount)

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

    companion object {
        const val DEFAULT_HEAD_CHARS: Int = 512
        const val DEFAULT_TAIL_CHARS: Int = 512
    }
}
