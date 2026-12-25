package com.tendchen.cleantestpicture.processing

import android.content.Context
import androidx.core.content.edit

/**
 * Persists [AiCleanerConfig] (Gemini API key, selected model, and custom prompt)
 * in app-private [android.content.SharedPreferences].
 */
class AiConfigStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): AiCleanerConfig {
        val defaultConfig = AiCleanerConfig()
        return AiCleanerConfig(
            providerName = defaultConfig.providerName,
            apiKey = prefs.getString(KEY_API_KEY, defaultConfig.apiKey).orEmpty(),
            endpointUrl = prefs.getString(KEY_ENDPOINT, defaultConfig.endpointUrl)
                .orEmpty()
                .ifBlank { defaultConfig.endpointUrl },
            modelName = prefs.getString(KEY_MODEL, defaultConfig.modelName)
                .orEmpty()
                .ifBlank { defaultConfig.modelName },
            promptInstruction = prefs.getString(KEY_PROMPT, defaultConfig.promptInstruction)
                .orEmpty()
                .ifBlank { defaultConfig.promptInstruction }
        )
    }

    fun save(config: AiCleanerConfig) {
        prefs.edit {
            putString(KEY_API_KEY, config.apiKey.trim())
            putString(KEY_ENDPOINT, config.endpointUrl.trim())
            putString(KEY_MODEL, config.modelName.trim())
            putString(KEY_PROMPT, config.promptInstruction.trim())
        }
    }

    companion object {
        private const val PREFS_NAME = "clean_exam_ai_config"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_ENDPOINT = "gemini_endpoint"
        private const val KEY_MODEL = "gemini_model"
        private const val KEY_PROMPT = "gemini_prompt"
    }
}
