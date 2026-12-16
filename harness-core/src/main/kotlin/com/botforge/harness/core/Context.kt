package com.botforge.harness.core

interface TokenMeter {
    fun measure(messages: List<ChatMessage>, tools: List<ToolSpec>): TokenMeasurement
    fun recordUsage(runId: String, usage: Usage)
    fun snapshot(runId: String): TokenMeasurement
}

data class TokenMeasurement(
    val inputTokens: Int,
    val outputTokens: Int,
    val totalTokens: Int,
    val estimated: Boolean,
)
