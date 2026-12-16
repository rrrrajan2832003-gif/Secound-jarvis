package com.example.ai

import android.content.Context
import com.example.BuildConfig

enum class ApiKeySource {
    APP_SETTINGS,
    BUILD_CONFIG,
    NONE
}

class ApiKeyManager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun getSavedKey(): String {
        return prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()
    }

    fun getBuildConfigKey(): String {
        val raw = BuildConfig.GEMINI_API_KEY.trim()
        if (raw.isBlank()) return ""
        if (raw in PLACEHOLDER_VALUES) return ""
        return raw
    }

    fun getActiveKey(): String {
        return getSavedKey().ifBlank { getBuildConfigKey() }
    }

    fun getKeySource(): ApiKeySource {
        return when {
            getSavedKey().isNotBlank() -> ApiKeySource.APP_SETTINGS
            getBuildConfigKey().isNotBlank() -> ApiKeySource.BUILD_CONFIG
            else -> ApiKeySource.NONE
        }
    }

    fun saveKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isBlank()) {
            clearSavedKey()
        } else {
            prefs.edit().putString(KEY_GEMINI_API_KEY, trimmed).commit()
        }
    }

    fun clearSavedKey() {
        prefs.edit().remove(KEY_GEMINI_API_KEY).commit()
    }

    companion object {
        private const val PREFS_NAME = "cadence_api_settings"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private val PLACEHOLDER_VALUES = setOf(
            "GEMINI_API_KEY_DEFAULT_VALUE",
            "your_api_key_here",
            "your_gemini_api_key_here",
            "null"
        )
    }
}
