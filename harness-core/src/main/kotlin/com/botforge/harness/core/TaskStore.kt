package com.botforge.harness.core

interface TaskStore {
    suspend fun create(run: RunRecord)
    suspend fun update(run: RunRecord)
    suspend fun get(runId: String): RunRecord?
    suspend fun findIncomplete(): List<RunRecord>
    suspend fun delete(runId: String)
}

enum class RunState { PENDING, RUNNING, AWAITING_APPROVAL, COMPLETED, FAILED, CANCELLED }

data class RunRecord(
    val runId: String,
    val session: SessionKey,
    val state: RunState,
    val turns: Int,
    val lastMessage: String?,
    val pendingToolCalls: List<ToolCall>,
    val createdAt: Long,
    val updatedAt: Long,
)

enum class ShellIdentity { DEFAULT, APP, ROOT, SHELL }

interface ShellExecutor {
    val tier: PrivilegeTier
    suspend fun execute(cmd: String, identity: ShellIdentity = ShellIdentity.DEFAULT): ShellResult
    fun isAvailable(): Boolean
    fun hasPermission(): PermissionStatus
}

data class ShellResult(
    val success: Boolean,
    val stdout: String,
    val stderr: String = "",
    val exitCode: Int = -1,
)

data class PermissionStatus(val granted: Boolean, val reason: String)

interface ShellExecutorFactory {
    fun executorFor(tier: PrivilegeTier): ShellExecutor
}
