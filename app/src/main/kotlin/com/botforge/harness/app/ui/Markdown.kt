package com.botforge.harness.app.ui

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
}

object MdParser {

    fun parse(source: String): List<MdBlock> {
        val blocks = ArrayList<MdBlock>()
        val paragraph = StringBuilder()
        val code = StringBuilder()
        var inCode = false
        var language = ""
        fun flushParagraph() {
            if (paragraph.isBlank()) {
                paragraph.clear()
                return
            }
            blocks.add(MdBlock.Paragraph(paragraph.toString().trim()))
            paragraph.clear()
        }
        source.split("\n").forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                if (inCode) {
                    blocks.add(MdBlock.Code(language, code.toString().trimEnd('\n')))
                    code.clear()
                    language = ""
                    inCode = false
                } else {
                    flushParagraph()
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
            } else {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line)
            }
        }
        if (inCode) blocks.add(MdBlock.Code(language, code.toString().trimEnd('\n')))
        flushParagraph()
        return blocks
    }
}
