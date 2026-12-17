package com.botforge.harness.tools.shell

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.DEFAULT_MAX_RESULT_CHARS
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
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

class ShellTool(
    private val gateway: ShellGateway,
    private val tier: PrivilegeTier,
    override val maxResultChars: Int = DEFAULT_MAX_RESULT_CHARS,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "run_shell",
        description = "在当前配置的权限档位下执行一条 shell 命令，返回标准输出、标准错误与退出码；" +
            "档位不可用或未获得授权时直接返回失败原因，不会降级到更低档位执行。",
        parameters = JsonSchema.objectOf(
            properties = mapOf(
                "command" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "identity" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
            ),
            required = listOf("command"),
        ),
        effect = ToolEffect.WRITE,
        approval = ApprovalMode.INHERIT,
        tier = tier,
        concurrencySafe = false,
        timeoutMs = 60_000,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(runCommand(call))
    }

    private suspend fun runCommand(call: ToolCall): ToolResult {
        val command = call.argumentString("command") ?: return ToolResult.Failure(call.callId, "缺少参数 command")
        val rawIdentity = call.argumentString("identity").orEmpty()
        val identity = ShellIdentity.entries.firstOrNull { it.name.equals(rawIdentity, ignoreCase = true) }
            ?: ShellIdentity.DEFAULT
        return try {
            val result = withContext(Dispatchers.IO) { gateway.run(command, identity) }
            if (result.success) {
                ToolResult.Success(call.callId, successContent(result))
            } else {
                ToolResult.Failure(call.callId, failureMessage(result))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val reason = error.message ?: error.javaClass.simpleName ?: error.javaClass.name
            ToolResult.Failure(call.callId, reason)
        }
    }

    private fun successContent(result: ShellResult): String =
        if (result.stderr.isBlank()) result.stdout
        else result.stdout + "\n\nstderr:\n" + result.stderr

    private fun failureMessage(result: ShellResult): String {
        val parts = mutableListOf<String>()
        parts.add("命令执行失败，退出码 " + result.exitCode)
        if (result.stderr.isNotBlank()) parts.add("stderr:\n" + result.stderr)
        if (result.stdout.isNotBlank()) parts.add("stdout:\n" + result.stdout)
        return parts.joinToString("\n")
    }
}
