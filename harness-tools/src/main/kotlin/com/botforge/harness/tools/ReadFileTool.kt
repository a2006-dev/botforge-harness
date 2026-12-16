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

class ReadFileTool(
    baseDir: File,
    override val maxResultChars: Int = DEFAULT_MAX_RESULT_CHARS,
) : ToolExecutor {

    private val reader = SafeFileReader(baseDir)

    override val spec: ToolSpec = ToolSpec(
        name = "read_file",
        description = "读取允许目录内的文本文件并返回其内容。",
        parameters = JsonSchema.objectOf(
            properties = mapOf("path" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string"))))),
            required = listOf("path"),
        ),
        effect = ToolEffect.READ,
        concurrencySafe = true,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(read(call))
    }

    private suspend fun read(call: ToolCall): ToolResult {
        val path = call.argumentString("path") ?: return ToolResult.Failure(call.callId, "缺少参数 path")
        return try {
            val result = withContext(Dispatchers.IO) { reader.read(path) }
            when (result) {
                is SafeFileReader.Result.Content -> ToolResult.Success(call.callId, result.text)
                is SafeFileReader.Result.Missing -> ToolResult.Failure(call.callId, result.message)
                is SafeFileReader.Result.Invalid -> ToolResult.Failure(call.callId, result.message)
                is SafeFileReader.Result.Error -> ToolResult.Failure(call.callId, result.message)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolResult.Failure(call.callId, error.message ?: "读取失败")
        }
    }
}
