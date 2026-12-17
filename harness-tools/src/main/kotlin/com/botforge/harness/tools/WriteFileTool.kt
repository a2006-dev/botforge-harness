package com.botforge.harness.tools

import com.botforge.harness.core.DEFAULT_MAX_RESULT_CHARS
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException

class WriteFileTool(
    private val baseDir: File,
    override val maxResultChars: Int = DEFAULT_MAX_RESULT_CHARS,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "write_file",
        description = "在允许目录内写入文本文件（会覆盖已有内容）。",
        parameters = JsonSchema.objectOf(
            properties = mapOf(
                "path" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "content" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "append" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("boolean")))),
            ),
            required = listOf("path", "content"),
        ),
        effect = ToolEffect.WRITE,
        concurrencySafe = false,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(write(call))
    }

    private suspend fun write(call: ToolCall): ToolResult {
        val path = call.argumentString("path") ?: return ToolResult.Failure(call.callId, "缺少参数 path")
        val content = call.argumentString("content") ?: return ToolResult.Failure(call.callId, "缺少参数 content")
        val append = call.argumentBoolean("append") ?: false
        return try {
            withContext(Dispatchers.IO) {
                val target = resolve(path)
                if (target == null) {
                    ToolResult.Failure(call.callId, "path 越出允许的目录")
                } else {
                    target.parentFile?.mkdirs()
                    if (append) {
                        target.appendText(content, Charsets.UTF_8)
                    } else {
                        target.writeText(content, Charsets.UTF_8)
                    }
                    ToolResult.Success(call.callId, "已写入 ${target.path}")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolResult.Failure(call.callId, error.message ?: "写入失败")
        }
    }

    private fun resolve(path: String): File? {
        if (path.isBlank()) return null
        if (path.indexOf('\u0000') >= 0) return null
        val base = try {
            baseDir.canonicalFile
        } catch (_: IOException) {
            return null
        }
        val candidate = File(base, path)
        return try {
            val canonical = candidate.canonicalFile
            val basePath = base.path + File.separator
            val canonicalPath = canonical.path
            if (canonicalPath == base.path || canonicalPath.startsWith(basePath)) canonical else null
        } catch (_: IOException) {
            null
        }
    }
}
