package com.botforge.harness.runtime

import com.botforge.harness.core.SpillStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class FilesSpillStore(
    private val directory: File,
) : SpillStore {

    constructor(directoryPath: String) : this(File(directoryPath))

    override suspend fun spill(callId: String, content: String): String = withContext(Dispatchers.IO) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("无法创建 spill 目录: ${directory.path}")
        }
        val target = File(directory, safeFileName(callId))
        target.writeText(content, Charsets.UTF_8)
        target.absolutePath
    }

    fun pathFor(callId: String): String = File(directory, safeFileName(callId)).absolutePath

    private fun safeFileName(callId: String): String {
        val cleaned = callId.map { ch ->
            if (ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?' ||
                ch == '"' || ch == '<' || ch == '>' || ch == '|' || ch.code < 0x20
            ) '_' else ch
        }.joinToString("")
        val usable = cleaned.trim().trim('.').ifEmpty { "call" }.take(MAX_CALL_ID_CHARS)
        return "$usable.txt"
    }

    companion object {
        const val MAX_CALL_ID_CHARS: Int = 120
    }
}
