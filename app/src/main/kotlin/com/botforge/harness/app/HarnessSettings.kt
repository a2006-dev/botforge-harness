package com.botforge.harness.app

import android.content.Context
import com.botforge.harness.model.ProviderKind
import com.botforge.harness.model.ResolvedModelConfig

data class ModelSettings(
    val providerType: String = ProviderKind.OPENAI.name,
    val apiEndpoint: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val modelName: String = "gpt-4o-mini",
    val maxInputTokensPerRun: Int = 0,
    val maxOutputTokensPerRun: Int = 0,
    val maxCostUsdPerRun: Double = 0.0,
)

class HarnessSettings(context: Context) {

    private val preferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun loadModel(): ModelSettings {
        val defaults = ModelSettings()
        return ModelSettings(
            providerType = preferences.getString(KEY_PROVIDER_TYPE, null) ?: defaults.providerType,
            apiEndpoint = preferences.getString(KEY_API_ENDPOINT, null) ?: defaults.apiEndpoint,
            apiKey = preferences.getString(KEY_API_KEY, null) ?: defaults.apiKey,
            modelName = preferences.getString(KEY_MODEL_NAME, null) ?: defaults.modelName,
            maxInputTokensPerRun = preferences.getInt(KEY_MAX_INPUT_TOKENS, 0),
            maxOutputTokensPerRun = preferences.getInt(KEY_MAX_OUTPUT_TOKENS, 0),
            maxCostUsdPerRun = preferences.getFloat(KEY_MAX_COST_USD, 0f).toDouble(),
        )
    }

    fun saveModel(settings: ModelSettings) {
        preferences.edit()
            .putString(KEY_PROVIDER_TYPE, settings.providerType)
            .putString(KEY_API_ENDPOINT, settings.apiEndpoint)
            .putString(KEY_API_KEY, settings.apiKey)
            .putString(KEY_MODEL_NAME, settings.modelName)
            .putInt(KEY_MAX_INPUT_TOKENS, settings.maxInputTokensPerRun)
            .putInt(KEY_MAX_OUTPUT_TOKENS, settings.maxOutputTokensPerRun)
            .putFloat(KEY_MAX_COST_USD, settings.maxCostUsdPerRun.toFloat())
            .apply()
    }

    fun toResolvedConfig(settings: ModelSettings): ResolvedModelConfig? {
        if (settings.apiKey.isBlank() || settings.apiEndpoint.isBlank() || settings.modelName.isBlank()) {
            return null
        }
        val kind = ProviderKind.entries
            .firstOrNull { it.name.equals(settings.providerType, ignoreCase = true) }
            ?: ProviderKind.OPENAI
        return ResolvedModelConfig(
            providerType = kind,
            apiEndpoint = settings.apiEndpoint.trim(),
            apiKey = settings.apiKey.trim(),
            modelName = settings.modelName.trim(),
        )
    }

    fun pluginMarketUrl(): String = preferences.getString(KEY_MARKET_URL, null) ?: ""

    fun savePluginMarketUrl(url: String) {
        preferences.edit().putString(KEY_MARKET_URL, url).apply()
    }

    private companion object {
        const val NAME = "harness_settings"
        const val KEY_PROVIDER_TYPE = "provider_type"
        const val KEY_API_ENDPOINT = "api_endpoint"
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_MAX_INPUT_TOKENS = "max_input_tokens_per_run"
        const val KEY_MAX_OUTPUT_TOKENS = "max_output_tokens_per_run"
        const val KEY_MAX_COST_USD = "max_cost_usd_per_run"
        const val KEY_MARKET_URL = "market_url"
    }
}
