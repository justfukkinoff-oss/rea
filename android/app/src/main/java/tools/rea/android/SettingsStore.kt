package tools.rea.android

import android.content.Context
import androidx.annotation.StringRes

data class ProviderPreset(
    val id: String,
    @StringRes val labelRes: Int,
    val baseUrl: String,
    val defaultModel: String,
)

object Providers {
    val all = listOf(
        ProviderPreset("openrouter", R.string.provider_openrouter, "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
        ProviderPreset("openai", R.string.provider_openai, "https://api.openai.com/v1", "gpt-4o-mini"),
        ProviderPreset("deepseek", R.string.provider_deepseek, "https://api.deepseek.com/v1", "deepseek-chat"),
        ProviderPreset("groq", R.string.provider_groq, "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
        ProviderPreset("xai", R.string.provider_xai, "https://api.x.ai/v1", "grok-3-mini"),
        ProviderPreset("ollama", R.string.provider_ollama, "http://127.0.0.1:11434/v1", "qwen2.5-coder:7b"),
        ProviderPreset("custom", R.string.provider_custom, "", ""),
    )

    fun byId(id: String): ProviderPreset = all.firstOrNull { it.id == id } ?: all.first()
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("rea_settings", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString("base_url", "") ?: ""
        private set(value) = prefs.edit().putString("base_url", value).apply()

    var model: String
        get() = prefs.getString("model", "") ?: ""
        private set(value) = prefs.edit().putString("model", value).apply()

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        private set(value) = prefs.edit().putString("api_key", value).apply()

    var providerId: String
        get() = prefs.getString("provider_id", "") ?: ""
        private set(value) = prefs.edit().putString("provider_id", value).apply()

    val hasConfig: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank()

    fun save(baseUrl: String, model: String, apiKey: String, providerId: String) {
        this.baseUrl = baseUrl.trim().trimEnd('/')
        this.model = model.trim()
        this.apiKey = apiKey.trim()
        this.providerId = providerId
    }
}
