package com.example.quicknote

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Maintains an active conversation prefix session for KV-cache token reuse across questions.
 * A new session starts only after 30 minutes of request inactivity (or when reset explicitly).
 * Past image payloads are stored as compact text turns so base64 blobs are never re-sent.
 */
object AiSessionCache {
    const val IDLE_TIMEOUT_MS = 30L * 60L * 1000L // 30 minutes
    private const val MAX_CACHED_TURNS = 12

    data class CachedTurn(
        val userText: String,
        val assistantJson: String
    )

    data class SessionSnapshot(
        val sessionId: String,
        val turns: List<CachedTurn>,
        val remainingIdleMinutes: Int,
        val totalCachedTokensSaved: Int,
        val totalPromptTokens: Int
    )

    private val lock = Any()
    private var sessionId: String = newSessionId()
    private var activeModelSignature: String = ""
    private var lastActivityWallClockMs: Long = 0L
    private val turns = ArrayDeque<CachedTurn>()
    private var cumulativeCachedTokens: Int = 0
    private var cumulativePromptTokens: Int = 0

    private fun newSessionId(): String = "qn_${UUID.randomUUID().toString().replace("-", "").take(16)}"

    fun prepareSession(modelSignature: String): Pair<String, List<CachedTurn>> {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val expired = lastActivityWallClockMs > 0L && (now - lastActivityWallClockMs) > IDLE_TIMEOUT_MS
            val signatureChanged = activeModelSignature.isNotEmpty() && activeModelSignature != modelSignature

            if (expired || signatureChanged) {
                sessionId = newSessionId()
                turns.clear()
                cumulativeCachedTokens = 0
                cumulativePromptTokens = 0
            }
            activeModelSignature = modelSignature
            lastActivityWallClockMs = now
            return sessionId to turns.toList()
        }
    }

    fun recordCompletedTurn(
        expectedSessionId: String,
        compactUserText: String,
        compactAssistantJson: String,
        promptTokens: Int,
        cachedTokens: Int
    ) {
        synchronized(lock) {
            if (sessionId != expectedSessionId) return
            lastActivityWallClockMs = System.currentTimeMillis()
            if (promptTokens > 0) cumulativePromptTokens += promptTokens
            if (cachedTokens > 0) cumulativeCachedTokens += cachedTokens

            turns.addLast(
                CachedTurn(
                    userText = compactUserText.take(1800),
                    assistantJson = compactAssistantJson.take(900)
                )
            )
            while (turns.size > MAX_CACHED_TURNS) {
                turns.removeFirst()
            }
        }
    }

    fun resetSession() {
        synchronized(lock) {
            sessionId = newSessionId()
            activeModelSignature = ""
            lastActivityWallClockMs = 0L
            turns.clear()
            cumulativeCachedTokens = 0
            cumulativePromptTokens = 0
        }
    }

    fun getStatusMap(): Map<String, Any> {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val expired = lastActivityWallClockMs == 0L || (now - lastActivityWallClockMs) > IDLE_TIMEOUT_MS
            if (expired && lastActivityWallClockMs > 0L) {
                sessionId = newSessionId()
                lastActivityWallClockMs = 0L
                turns.clear()
                cumulativeCachedTokens = 0
                cumulativePromptTokens = 0
            }

            val remainingMs = if (lastActivityWallClockMs == 0L) {
                0L
            } else {
                (IDLE_TIMEOUT_MS - (now - lastActivityWallClockMs)).coerceAtLeast(0L)
            }
            val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).toInt()

            return mapOf(
                "hasActiveSession" to (lastActivityWallClockMs > 0L && turns.isNotEmpty()),
                "sessionId" to sessionId,
                "turnCount" to turns.size,
                "remainingMinutes" to remainingMinutes,
                "cachedTokens" to cumulativeCachedTokens,
                "promptTokens" to cumulativePromptTokens
            )
        }
    }

    fun appendCachedTurnsToMessages(messages: JSONArray, cachedTurns: List<CachedTurn>) {
        for (turn in cachedTurns) {
            messages.put(
                JSONObject().apply {
                    put("role", "user")
                    put("content", turn.userText)
                }
            )
            messages.put(
                JSONObject().apply {
                    put("role", "assistant")
                    put("content", turn.assistantJson)
                }
            )
        }
    }
}
