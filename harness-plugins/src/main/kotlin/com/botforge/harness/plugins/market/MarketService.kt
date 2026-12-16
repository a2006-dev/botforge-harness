package com.botforge.harness.plugins.market

class MarketService(
    private val indexUrl: String,
    private val indexClient: MarketIndexClient,
    private val installer: PluginInstaller,
    private val onInstalled: (MarketInstallResult.Installed) -> Unit = {},
) {

    fun refresh(): List<MarketEntry> = indexClient.fetchIndex(indexUrl).plugins

    fun install(entry: MarketEntry): MarketInstallResult =
        installer.install(entry).also { result ->
            if (result is MarketInstallResult.Installed) onInstalled(result)
        }
}
