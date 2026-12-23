package com.botforge.harness.app.ui

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class ListBlock(val ordered: Boolean, val items: List<String>) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
}

object MdParser {

    private const val CACHE_LIMIT = 64

    private val cache = object : LinkedHashMap<String, List<MdBlock>>(CACHE_LIMIT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MdBlock>>): Boolean =
            size > CACHE_LIMIT
    }

    fun cached(source: String): List<MdBlock> {
        synchronized(cache) {
            cache[source]?.let { return it }
        }
        val parsed = parse(source)
        synchronized(cache) { cache[source] = parsed }
        return parsed
    }

    fun parse(source: String): List<MdBlock> {
        val blocks = ArrayList<MdBlock>()
        val paragraph = StringBuilder()
        val code = StringBuilder()
        val quote = StringBuilder()
        val listItems = ArrayList<String>()
        val tableLines = ArrayList<String>()
        var inCode = false
        var language = ""
        var listOrdered = false

        fun flushParagraph() {
            if (paragraph.isNotBlank()) blocks.add(MdBlock.Paragraph(paragraph.toString().trim()))
            paragraph.setLength(0)
        }

        fun flushList() {
            if (listItems.isNotEmpty()) blocks.add(MdBlock.ListBlock(listOrdered, listItems.toList()))
            listItems.clear()
        }

        fun flushQuote() {
            if (quote.isNotBlank()) blocks.add(MdBlock.Quote(quote.toString().trim()))
            quote.setLength(0)
        }

        fun flushTable() {
            if (tableLines.isEmpty()) return
            val rows = tableLines.map { splitTableRow(it) }
            tableLines.clear()
            if (rows.isEmpty()) return
            val header = rows.first()
            val body = rows.drop(1).filterNot { isSeparatorRow(it) }
            blocks.add(MdBlock.Table(header, body))
        }

        source.split("\n").forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                if (inCode) {
                    blocks.add(MdBlock.Code(language, code.toString().trimEnd('\n')))
                    code.setLength(0)
                    language = ""
                    inCode = false
                } else {
                    flushParagraph()
                    flushList()
                    flushQuote()
                    flushTable()
                    language = trimmed.removePrefix("```").trim()
                    inCode = true
                }
                return@forEach
            }
            if (inCode) {
                code.append(line).append('\n')
                return@forEach
            }
            if (trimmed.isEmpty()) {
                flushParagraph()
                flushList()
                flushQuote()
                flushTable()
                return@forEach
            }
            val level = headingLevel(trimmed)
            if (level > 0) {
                flushParagraph()
                flushList()
                flushQuote()
                flushTable()
                blocks.add(MdBlock.Heading(level, trimmed.substring(level).trim()))
                return@forEach
            }
            if (trimmed.startsWith(">")) {
                flushParagraph()
                flushList()
                flushTable()
                if (quote.isNotEmpty()) quote.append('\n')
                quote.append(trimmed.removePrefix(">").trim())
                return@forEach
            }
            if (trimmed.startsWith("|") && trimmed.count { it == '|' } >= 2) {
                flushParagraph()
                flushList()
                flushQuote()
                tableLines.add(trimmed)
                return@forEach
            }
            val orderedPrefix = orderedPrefixLength(trimmed)
            val bullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")
            if (bullet || orderedPrefix > 0) {
                flushParagraph()
                flushQuote()
                flushTable()
                val ordered = orderedPrefix > 0
                if (listItems.isNotEmpty() && listOrdered != ordered) flushList()
                listOrdered = ordered
                listItems.add(if (ordered) trimmed.substring(orderedPrefix).trim() else trimmed.substring(2).trim())
                return@forEach
            }
            flushList()
            flushQuote()
            flushTable()
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(line)
        }
        if (inCode) blocks.add(MdBlock.Code(language, code.toString().trimEnd('\n')))
        flushParagraph()
        flushList()
        flushQuote()
        flushTable()
        return blocks
    }

    private fun headingLevel(line: String): Int {
        val level = line.takeWhile { it == '#' }.length
        if (level !in 1..6) return 0
        if (line.length <= level || line[level] != ' ') return 0
        return level
    }

    private fun orderedPrefixLength(line: String): Int {
        var index = 0
        while (index < line.length && line[index].isDigit()) index++
        if (index == 0 || index + 1 >= line.length) return 0
        val marker = line[index]
        if (marker != '.' && marker != ')') return 0
        if (line[index + 1] != ' ') return 0
        return index + 2
    }

    private fun splitTableRow(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }

    private fun isSeparatorRow(cells: List<String>): Boolean =
        cells.isNotEmpty() && cells.all { cell -> cell.isNotEmpty() && cell.all { it == '-' || it == ':' } }
}
