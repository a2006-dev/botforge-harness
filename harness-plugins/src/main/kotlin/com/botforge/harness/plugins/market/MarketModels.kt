package com.botforge.harness.plugins.market

import kotlinx.serialization.Serializable

@Serializable
data class MarketIndex(
    val version: Int = 1,
    val plugins: List<MarketEntry> = emptyList(),
)

@Serializable
data class MarketEntry(
    val id: String,
    val name: String = id,
    val description: String = "",
    val version: String = "",
    val url: String,
    val sha256: String = "",
    val sizeBytes: Long? = null,
)

sealed interface MarketInstallResult {
    data class Installed(val id: String, val version: String, val path: String) : MarketInstallResult
    data class Failed(val id: String, val reason: String) : MarketInstallResult
    data class Rejected(val id: String, val reason: String) : MarketInstallResult
}
