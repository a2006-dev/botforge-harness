package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.SubagentRequest
import com.botforge.harness.core.SubagentResult
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SubagentTool(
    private val manager: SubagentManager,
    private val delivery: SubagentDelivery? = null,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "spawn_subagent",
        description = "为指定任务启动一个子代理，子代理在独立的子会话中执行并可后台运行，不阻塞当前对话。",
        parameters = JsonSchema.objectOf(
            properties = mapOf(
                "task" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "background" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("boolean")))),
                "max_turns" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("integer")))),
            ),
            required = listOf("task"),
        ),
        effect = ToolEffect.WRITE,
        approval = ApprovalMode.INHERIT,
        concurrencySafe = false,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(spawn(call, ctx))
    }

    private suspend fun spawn(call: ToolCall, ctx: ToolContext): ToolResult {
        val task = call.argumentString("task")?.trim()
        if (task.isNullOrEmpty()) return ToolResult.Failure(call.callId, "缺少参数 task")
        val request = SubagentRequest(
            task = task,
            background = call.argumentBoolean("background") ?: true,
            maxTurns = call.argumentInt("max_turns") ?: 8,
        )
        return try {
            when (val result = manager.spawn(request, ctx.session, ctx)) {
                is SubagentResult.Completed -> ToolResult.Success(call.callId, result.output)
                is SubagentResult.Failed -> ToolResult.Failure(call.callId, result.reason)
                is SubagentResult.Running -> {
                    delivery?.start(listOf(result.handle))
                    ToolResult.Success(call.callId, "subagent started: ${result.handle}")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolResult.Failure(call.callId, error.message ?: "子代理启动失败")
        }
    }
}
