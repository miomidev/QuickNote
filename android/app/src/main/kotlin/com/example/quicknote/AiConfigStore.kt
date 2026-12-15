package com.example.quicknote

import android.content.Context

data class AiConfig(
    val baseUrl: String,
    val apiKey: String,
    val textModel: String,
    val visionModel: String,
    val visionRouting: String, // "hybrid" | "always_vision" | "text_only"
    val actionMode: String     // "copy" | "ask_ai" | "auto_answer"
) {
    fun toMap(): Map<String, Any> = mapOf(
        "baseUrl" to baseUrl,
        "apiKey" to apiKey,
        "textModel" to textModel,
        "visionModel" to visionModel,
        "visionRouting" to visionRouting,
        "actionMode" to actionMode
    )
}

object AiConfigStore {
    private const val PREFS_NAME = "quicknote_ai_config"

    fun load(context: Context): AiConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AiConfig(
            baseUrl = prefs.getString("baseUrl", "https://openrouter.ai/api/v1")
                ?: "https://openrouter.ai/api/v1",
            apiKey = prefs.getString("apiKey", "") ?: "",
            textModel = prefs.getString("textModel", "deepseek/deepseek-chat")
                ?: "deepseek/deepseek-chat",
            visionModel = prefs.getString("visionModel", "google/gemini-2.5-flash")
                ?: "google/gemini-2.5-flash",
            visionRouting = prefs.getString("visionRouting", "hybrid") ?: "hybrid",
            actionMode = prefs.getString("actionMode", "ask_ai") ?: "ask_ai"
        )
    }

    fun save(context: Context, map: Map<*, *>) {
        val current = load(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString("baseUrl", (map["baseUrl"] as? String)?.trim() ?: current.baseUrl)
            putString("apiKey", (map["apiKey"] as? String)?.trim() ?: current.apiKey)
            putString("textModel", (map["textModel"] as? String)?.trim() ?: current.textModel)
            putString("visionModel", (map["visionModel"] as? String)?.trim() ?: current.visionModel)
            putString("visionRouting", (map["visionRouting"] as? String)?.trim() ?: current.visionRouting)
            putString("actionMode", (map["actionMode"] as? String)?.trim() ?: current.actionMode)
        }.apply()
    }

    fun saveActionMode(context: Context, actionMode: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("actionMode", actionMode).apply()
    }

    fun loadThemeMode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString("themeMode", "light") ?: "light"
    }

    fun saveThemeMode(context: Context, mode: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("themeMode", mode).apply()
    }
}
