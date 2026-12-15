package com.example.quicknote

import android.content.Context

data class AiConfig(
    val baseUrl: String,
    val apiKey: String,
    val textModel: String,
    val visionModel: String,
    val visionRouting: String,   // "hybrid" | "always_vision" | "text_only"
    val actionMode: String,      // "copy" | "ask_ai" | "auto_answer"
    val systemPrompt: String,
    val reasoningEffort: String  // "low" | "medium" | "high"
) {
    fun toMap(): Map<String, Any> = mapOf(
        "baseUrl" to baseUrl,
        "apiKey" to apiKey,
        "textModel" to textModel,
        "visionModel" to visionModel,
        "visionRouting" to visionRouting,
        "actionMode" to actionMode,
        "systemPrompt" to systemPrompt,
        "reasoningEffort" to reasoningEffort
    )
}

object AiConfigStore {
    private const val PREFS_NAME = "quicknote_ai_config"

    const val DEFAULT_SYSTEM_PROMPT =
        "Kamu adalah asisten akademik berbahasa Indonesia yang teliti. " +
            "Analisis setiap soal secara objektif berdasarkan fakta, rumus, atau konteks bacaan yang tersedia. " +
            "Untuk soal uraian, tulis jawaban alami seperti tulisan manusia tanpa pembuka atau penutup gaya chatbot."

    fun load(context: Context): AiConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedPrompt = prefs.getString("systemPrompt", null)
        return AiConfig(
            baseUrl = prefs.getString("baseUrl", "https://openrouter.ai/api/v1")
                ?: "https://openrouter.ai/api/v1",
            apiKey = prefs.getString("apiKey", "") ?: "",
            textModel = prefs.getString("textModel", "deepseek/deepseek-chat")
                ?: "deepseek/deepseek-chat",
            visionModel = prefs.getString("visionModel", "google/gemini-2.5-flash")
                ?: "google/gemini-2.5-flash",
            visionRouting = prefs.getString("visionRouting", "hybrid") ?: "hybrid",
            actionMode = prefs.getString("actionMode", "ask_ai") ?: "ask_ai",
            systemPrompt = if (savedPrompt.isNullOrBlank()) DEFAULT_SYSTEM_PROMPT else savedPrompt,
            reasoningEffort = prefs.getString("reasoningEffort", "medium") ?: "medium"
        )
    }

    fun save(context: Context, map: Map<*, *>) {
        val current = load(context)
        val newPrompt = (map["systemPrompt"] as? String)?.trim()
        val resolvedPrompt = when {
            newPrompt == null -> current.systemPrompt
            newPrompt.isEmpty() -> DEFAULT_SYSTEM_PROMPT
            else -> newPrompt
        }
        val newTextModel = (map["textModel"] as? String)?.trim() ?: current.textModel
        val newVisionModel = (map["visionModel"] as? String)?.trim() ?: current.visionModel
        val newBaseUrl = (map["baseUrl"] as? String)?.trim() ?: current.baseUrl

        // Reset cached prefix session when model, endpoint, or system prompt changes.
        if (resolvedPrompt != current.systemPrompt ||
            newTextModel != current.textModel ||
            newVisionModel != current.visionModel ||
            newBaseUrl != current.baseUrl
        ) {
            AiSessionCache.resetSession()
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString("baseUrl", newBaseUrl)
            putString("apiKey", (map["apiKey"] as? String)?.trim() ?: current.apiKey)
            putString("textModel", newTextModel)
            putString("visionModel", newVisionModel)
            putString("visionRouting", (map["visionRouting"] as? String)?.trim() ?: current.visionRouting)
            putString("actionMode", (map["actionMode"] as? String)?.trim() ?: current.actionMode)
            putString("systemPrompt", resolvedPrompt)
            putString(
                "reasoningEffort",
                (map["reasoningEffort"] as? String)?.trim()?.lowercase() ?: current.reasoningEffort
            )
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

    fun getActivationStatus(context: Context): ActivationResult {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedToken = prefs.getString(ActivationVerifier.storageKey(), null)
        if (savedToken.isNullOrBlank()) {
            return ActivationResult(valid = false, error = "")
        }
        return ActivationVerifier.verify(savedToken)
    }

    fun isActivated(context: Context): Boolean = getActivationStatus(context).valid

    fun activateWithToken(context: Context, rawToken: String): ActivationResult {
        val check = ActivationVerifier.verify(rawToken)
        if (check.valid) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(ActivationVerifier.storageKey(), ActivationVerifier.normalizeToken(rawToken))
                .apply()
        }
        return check
    }

    fun clearActivation(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(ActivationVerifier.storageKey()).apply()
    }
}
