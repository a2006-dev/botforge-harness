package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.JsonSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SubagentListTool(
    private val manager: SubagentManager,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "list_subagents",
        description = "列出当前所有子代理及其状态和任务摘要。",
        parameters = JsonSchema.objectOf(),
        effect = ToolEffect.READ,
        approval = ApprovalMode.INHERIT,
        concurrencySafe = true,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(listSubagents(call))
    }

    private fun listSubagents(call: ToolCall): ToolResult = try {
        val infos = manager.list()
        val content = if (infos.isEmpty()) {
            "没有子代理"
        } else {
            infos.joinToString("\n") { "${it.handle} | ${it.state} | ${it.task.take(80)}" }
        }
        ToolResult.Success(call.callId, content)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        ToolResult.Failure(call.callId, error.message ?: "列出子代理失败")
    }
}

class SubagentCancelTool(
    private val manager: SubagentManager,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "cancel_subagent",
        description = "取消一个运行中的子代理，需要提供子代理句柄 handle。",
        parameters = JsonSchema.objectOf(
            properties = mapOf(
                "handle" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
            ),
            required = listOf("handle"),
        ),
        effect = ToolEffect.WRITE,
        approval = ApprovalMode.INHERIT,
        concurrencySafe = false,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(cancel(call))
    }

    private suspend fun cancel(call: ToolCall): ToolResult {
        val handle = call.argumentString("handle")
        if (handle.isNullOrBlank()) return ToolResult.Failure(call.callId, "缺少参数 handle")
        return try {
            if (manager.cancel(handle)) {
                ToolResult.Success(call.callId, "已取消子代理 $handle")
            } else {
                ToolResult.Failure(call.callId, "未找到运行中的子代理 $handle")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolResult.Failure(call.callId, error.message ?: "取消子代理失败")
        }
    }
}
