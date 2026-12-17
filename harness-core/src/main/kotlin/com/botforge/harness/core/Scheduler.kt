package com.botforge.harness.core

interface Scheduler {
    suspend fun recover(): RecoveryReport
    fun schedule(runId: String)
    suspend fun cancelScheduled(runId: String): Boolean
}

data class RecoveryReport(
    val recovered: List<String>,
    val awaitingApproval: List<String>,
    val skipped: List<String>,
    val decidedResumed: Int = 0,
)
