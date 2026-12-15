package com.example.quicknote

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class AiSolveResult(
    val success: Boolean,
    val questionType: String,     // "pg" | "essay"
    val answerOption: String,     // "A".."E" or ""
    val essayAnswer: String,
    val explanation: String,
    val reasoning: String,
    val usedModel: String,
    val usedVision: Boolean,
    val cachedTokens: Int = 0,
    val promptTokens: Int = 0,
    val errorMessage: String = ""
)

object AiSolverClient {
    fun buildChatCompletionsUrl(rawBaseUrl: String): String {
        val cleaned = rawBaseUrl.trim().trimEnd('/')
        if (cleaned.isEmpty()) return "https://openrouter.ai/api/v1/chat/completions"
        return when {
            cleaned.endsWith("/chat/completions", ignoreCase = true) -> cleaned
            cleaned.endsWith("/v1", ignoreCase = true) ||
                cleaned.endsWith("/openai", ignoreCase = true) ||
                cleaned.contains("/api/v", ignoreCase = true) -> "$cleaned/chat/completions"
            else -> "$cleaned/v1/chat/completions"
        }
    }

    fun encodeFrameToBase64Jpeg(bitmap: Bitmap, maxWidth: Int = 860, quality: Int = 76): String {
        val scaled = if (bitmap.width > maxWidth && bitmap.width > 0) {
            val ratio = maxWidth.toFloat() / bitmap.width.toFloat()
            val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, maxWidth, targetH, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun testConnection(config: AiConfig): Pair<Boolean, String> {
        if (config.apiKey.isBlank()) {
            return false to "Kunci API masih kosong"
        }
        val model = config.textModel.ifBlank { config.visionModel }
        if (model.isBlank()) {
            return false to "Nama model belum diisi"
        }

        return try {
            val endpoint = buildChatCompletionsUrl(config.baseUrl)
            val messages = JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", "Balas hanya dengan kata: OK")
                    }
                )
            }
            val payload = JSONObject().apply {
                put("model", model)
                put("messages", messages)
                put("max_tokens", 16)
                put("temperature", 0.0)
            }
            val rawResponse = postJson(endpoint, config.apiKey, payload.toString(), timeoutMs = 20000)
            val json = JSONObject(rawResponse)
            val content = json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "")
                .trim()
            true to "Terhubung ke $model (${content.take(24)})"
        } catch (e: Exception) {
            false to (e.message ?: "Sambungan gagal")
        }
    }

    fun solveQuestion(
        config: AiConfig,
        extracted: ExtractedQuestion,
        requestedMode: String,
        hasVisualDiagram: Boolean,
        frameBase64Jpegs: List<String>
    ): AiSolveResult {
        if (config.apiKey.isBlank()) {
            return AiSolveResult(
                success = false,
                questionType = "",
                answerOption = "",
                essayAnswer = "",
                explanation = "",
                reasoning = "",
                usedModel = "",
                usedVision = false,
                errorMessage = "Kunci API belum diisi di halaman Setelan"
            )
        }

        val shouldUseVision = when (config.visionRouting.lowercase()) {
            "always_vision" -> config.visionModel.isNotBlank() && frameBase64Jpegs.isNotEmpty()
            "text_only" -> false
            else -> {
                val textTooSparse = extracted.question.length < 12 && extracted.options.isEmpty()
                (hasVisualDiagram || textTooSparse) &&
                    config.visionModel.isNotBlank() &&
                    frameBase64Jpegs.isNotEmpty()
            }
        }

        val chosenModel = if (shouldUseVision) {
            config.visionModel.ifBlank { config.textModel }
        } else {
            config.textModel.ifBlank { config.visionModel }
        }

        if (chosenModel.isBlank()) {
            return AiSolveResult(
                success = false,
                questionType = "",
                answerOption = "",
                essayAnswer = "",
                explanation = "",
                reasoning = "",
                usedModel = "",
                usedVision = shouldUseVision,
                errorMessage = "Model belum dikonfigurasi"
            )
        }

        val effort = when (config.reasoningEffort.lowercase()) {
            "low" -> "low"
            "high" -> "high"
            else -> "medium"
        }

        // Static byte-identical system prompt across the 30-minute session maximizes KV-cache hits.
        val customDirective = config.systemPrompt.trim().ifEmpty { AiConfigStore.DEFAULT_SYSTEM_PROMPT }
        val systemPrompt = """
$customDirective

Aturan wajib gaya tulisan untuk "essay_answer" (adaptasi humanizer-id):
1. Langsung jawab inti pertanyaan secara faktual dan ringkas. Dilarang menulis pembuka atau penutup chatbot ("Tentu", "Berikut adalah", "Mari kita bahas", "Semoga membantu", "Pertanyaan bagus") maupun penutup satu baris yang mengulang poin.
2. Dilarang memakai kontras palsu ("bukan X, melainkan Y", "tidak hanya X, tetapi juga Y"), tiga serangkai yang dipaksakan, pembuka kalimat berulang, atau kalimat puitis kosong ("pada hakikatnya", "sejatinya", "cermin dari").
3. Dilarang memakai kosakata AI berlebihan ("krusial", "esensial", "signifikan" non-statistik, "lanskap", "holistik", "komprehensif", "transformatif", "sinergi", "mulus", "tak terbantahkan") dan frasa birokratis ("dalam rangka", "guna memastikan", "perlu diketahui bahwa", "tidak dapat dipungkiri bahwa").
4. Gunakan kata kerja lugas seperti "adalah", "merupakan", "ada", dan "punya" alih-alih "berperan sebagai", "hadir sebagai", atau "mengusung". Jangan menerjemahkan istilah umum dalam kurung.
5. Dilarang memakai tanda pisah panjang (em/en dash atau "--"), tanda kutip lengkung, emoji, atau format tebal Markdown (**...**); pakai tanda kutip lurus ("...") dan variasikan panjang kalimat secara alami.

Kontrak keluaran wajib (balas HANYA dalam JSON valid tanpa teks di luar kurung kurawal):
{
  "question_type": "pg" atau "essay",
  "answer_option": "A" atau "B" atau "C" atau "D" atau "E" (kosongkan "" jika essay),
  "essay_answer": "jawaban uraian alami siap tempel sesuai aturan humanizer-id di atas (kosongkan "" jika pg)",
  "reasoning": "langkah penalaran analisis soal secara jelas dalam Bahasa Indonesia",
  "short_explanation": "ringkasan 1 kalimat inti jawaban"
}
""".trimIndent()

        val forcedTypeHint = when (requestedMode.lowercase()) {
            "pg" -> "Tipe soal: Pilihan Ganda (pilih satu huruf A sampai E)."
            "essay" -> "Tipe soal: Uraian/Essay."
            else -> if (extracted.options.size >= 2) {
                "Tipe soal: Pilihan Ganda (pilih satu huruf dari opsi A sampai E)."
            } else {
                "Tentukan apakah soal Pilihan Ganda atau Uraian dari isi soal."
            }
        }

        val reasoningDepthHint = when (effort) {
            "low" -> "Kedalaman penalaran: ringkas (1-2 langkah inti saja, hemat token)."
            "high" -> "Kedalaman penalaran: mendalam (jabarkan langkah analisis, rumus/logika, dan verifikasi pengecoh)."
            else -> "Kedalaman penalaran: sedang (jabarkan 2-4 langkah penalaran yang jelas dan terstruktur)."
        }

        val textPrompt = buildString {
            appendLine(forcedTypeHint)
            appendLine(reasoningDepthHint)
            if (extracted.formattedText.isNotBlank()) {
                appendLine()
                appendLine("Soal saat ini:")
                appendLine(extracted.formattedText)
            } else {
                appendLine("Baca soal beserta opsi langsung dari tangkapan gambar terlampir.")
            }
        }.trim()

        val endpoint = buildChatCompletionsUrl(config.baseUrl)
        val modelSignature = "${endpoint}|${chosenModel}|${customDirective.hashCode()}"
        val (sessionId, cachedTurns) = AiSessionCache.prepareSession(modelSignature)

        return try {
            val messages = JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    }
                )
                AiSessionCache.appendCachedTurnsToMessages(this, cachedTurns)

                if (shouldUseVision && frameBase64Jpegs.isNotEmpty()) {
                    val contentParts = JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("type", "text")
                                put("text", textPrompt)
                            }
                        )
                        for (b64 in frameBase64Jpegs.take(3)) {
                            put(
                                JSONObject().apply {
                                    put("type", "image_url")
                                    put(
                                        "image_url",
                                        JSONObject().apply {
                                            put("url", "data:image/jpeg;base64,$b64")
                                        }
                                    )
                                }
                            )
                        }
                    }
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", contentParts)
                        }
                    )
                } else {
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", textPrompt)
                        }
                    )
                }
            }

            val maxTokens = when (effort) {
                "low" -> 650
                "high" -> 2400
                else -> 1250
            }

            val basePayload = JSONObject().apply {
                put("model", chosenModel)
                put("messages", messages)
                put("temperature", 0.1)
                put("max_tokens", maxTokens)
                // Sticky user/session identifier aids upstream router affinity for KV-cache hits.
                put("user", sessionId)
            }

            val rawHttp = executeWithReasoningEffort(
                endpoint = endpoint,
                apiKey = config.apiKey,
                sessionId = sessionId,
                basePayload = basePayload,
                chosenModel = chosenModel,
                effort = effort
            )

            val root = JSONObject(rawHttp)
            val usageObj = root.optJSONObject("usage")
            val promptTokens = usageObj?.optInt("prompt_tokens", 0) ?: 0
            val cachedTokens = extractCachedTokenCount(usageObj)

            val messageObj = root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
            val rawContent = messageObj.optString("content", "").trim()
            val apiNativeReasoning = extractNativeReasoningField(messageObj)

            val parsed = parseAiContent(
                rawContent = rawContent,
                apiNativeReasoning = apiNativeReasoning,
                defaultPg = extracted.options.size >= 2 && !requestedMode.equals("essay", true),
                usedModel = chosenModel,
                usedVision = shouldUseVision,
                cachedTokens = cachedTokens,
                promptTokens = promptTokens
            )

            if (parsed.success) {
                val compactUser = if (shouldUseVision && extracted.formattedText.isBlank()) {
                    "$forcedTypeHint\n[Soal bergambar sebelumnya]"
                } else {
                    textPrompt
                }
                val compactAssistant = JSONObject().apply {
                    put("question_type", parsed.questionType)
                    put("answer_option", parsed.answerOption)
                    put("essay_answer", parsed.essayAnswer)
                    put("short_explanation", parsed.explanation)
                }.toString()

                AiSessionCache.recordCompletedTurn(
                    expectedSessionId = sessionId,
                    compactUserText = compactUser,
                    compactAssistantJson = compactAssistant,
                    promptTokens = promptTokens,
                    cachedTokens = cachedTokens
                )
            }

            parsed
        } catch (e: Exception) {
            AiSolveResult(
                success = false,
                questionType = "",
                answerOption = "",
                essayAnswer = "",
                explanation = "",
                reasoning = "",
                usedModel = chosenModel,
                usedVision = shouldUseVision,
                errorMessage = e.message ?: "Gagal memanggil API model"
            )
        }
    }

    private fun executeWithReasoningEffort(
        endpoint: String,
        apiKey: String,
        sessionId: String,
        basePayload: JSONObject,
        chosenModel: String,
        effort: String
    ): String {
        val isOpenRouter = endpoint.contains("openrouter.ai", ignoreCase = true)
        val looksLikeReasoningModel = Regex(
            """(?:reasoner|\br1\b|thinking|\bo1\b|\bo3\b|\bo4\b|qwq|gemini-2\.5)""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(chosenModel)

        val payloadWithEffort = JSONObject(basePayload.toString())
        var attachedReasoningParam = false
        if (isOpenRouter) {
            payloadWithEffort.put(
                "reasoning",
                JSONObject().apply { put("effort", effort) }
            )
            attachedReasoningParam = true
        } else if (looksLikeReasoningModel) {
            payloadWithEffort.put("reasoning_effort", effort)
            attachedReasoningParam = true
        }

        return try {
            postJson(
                endpoint = endpoint,
                apiKey = apiKey,
                jsonBody = payloadWithEffort.toString(),
                timeoutMs = 55000,
                sessionId = sessionId
            )
        } catch (e: IllegalStateException) {
            val msg = e.message ?: ""
            // Fallback cleanly if a strict proxy rejects reasoning / reasoning_effort on a plain model.
            if (attachedReasoningParam && msg.startsWith("HTTP 400", ignoreCase = true)) {
                postJson(
                    endpoint = endpoint,
                    apiKey = apiKey,
                    jsonBody = basePayload.toString(),
                    timeoutMs = 55000,
                    sessionId = sessionId
                )
            } else {
                throw e
            }
        }
    }

    private fun extractCachedTokenCount(usage: JSONObject?): Int {
        if (usage == null) return 0
        // DeepSeek native field: prompt_cache_hit_tokens; OpenAI/OpenRouter field: prompt_tokens_details.cached_tokens
        val directHit = usage.optInt("prompt_cache_hit_tokens", 0)
        if (directHit > 0) return directHit
        val details = usage.optJSONObject("prompt_tokens_details")
        return details?.optInt("cached_tokens", 0) ?: 0
    }

    private fun extractNativeReasoningField(messageObj: JSONObject): String {
        val rContent = messageObj.optString("reasoning_content", "").trim()
        if (rContent.isNotEmpty() && rContent != "null") return rContent
        val rDirect = messageObj.optString("reasoning", "").trim()
        if (rDirect.isNotEmpty() && rDirect != "null") return rDirect
        return ""
    }

    private fun parseAiContent(
        rawContent: String,
        apiNativeReasoning: String,
        defaultPg: Boolean,
        usedModel: String,
        usedVision: Boolean,
        cachedTokens: Int,
        promptTokens: Int
    ): AiSolveResult {
        val thinkRegex = Regex("""<think>([\s\S]*?)</think>""", RegexOption.IGNORE_CASE)
        val extractedThinkBlocks = thinkRegex.findAll(rawContent)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
        val withoutThink = rawContent.replace(thinkRegex, "").trim()

        val nativeThought = apiNativeReasoning.ifEmpty { extractedThinkBlocks }

        val firstBrace = withoutThink.indexOf('{')
        val lastBrace = withoutThink.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            val jsonCandidate = withoutThink.substring(firstBrace, lastBrace + 1)
            try {
                val obj = JSONObject(jsonCandidate)
                val qTypeRaw = obj.optString("question_type", if (defaultPg) "pg" else "essay").lowercase()
                val optRaw = obj.optString("answer_option", "").trim().uppercase()
                val validOpt = Regex("""^[A-E]""").find(optRaw)?.value ?: ""
                val essayAns = obj.optString("essay_answer", "").trim()
                val jsonReasoning = obj.optString("reasoning", "").trim()
                val shortExp = obj.optString("short_explanation", "").trim()

                val combinedReasoning = when {
                    nativeThought.isNotEmpty() && jsonReasoning.isNotEmpty() &&
                        !nativeThought.contains(jsonReasoning.take(30)) -> "$jsonReasoning\n\nProses berpikir model:\n$nativeThought"
                    nativeThought.isNotEmpty() -> nativeThought
                    jsonReasoning.isNotEmpty() -> jsonReasoning
                    else -> shortExp
                }
                val finalExplanation = shortExp.ifEmpty { jsonReasoning.lines().firstOrNull()?.trim() ?: "" }
                val finalType = if (validOpt.isNotEmpty() && qTypeRaw != "essay") "pg" else "essay"
                val rawEssay = if (finalType == "essay" && essayAns.isEmpty()) finalExplanation else essayAns
                val finalEssay = if (finalType == "essay") humanizeEssayPostProcess(rawEssay) else ""

                return AiSolveResult(
                    success = true,
                    questionType = finalType,
                    answerOption = validOpt,
                    essayAnswer = finalEssay,
                    explanation = finalExplanation,
                    reasoning = combinedReasoning,
                    usedModel = usedModel,
                    usedVision = usedVision,
                    cachedTokens = cachedTokens,
                    promptTokens = promptTokens
                )
            } catch (_: Exception) {
                // Fall through to plain-text parser
            }
        }

        val optionMatch = Regex(
            """(?:jawaban|answer|opsi|pilihan)\s*[:=-]?\s*\**([A-E])\b""",
            RegexOption.IGNORE_CASE
        ).find(withoutThink) ?: Regex("""^\s*\**([A-E])[.)\s]""").find(withoutThink)

        return if (defaultPg && optionMatch != null) {
            val fullReason = nativeThought.ifEmpty { withoutThink }
            AiSolveResult(
                success = true,
                questionType = "pg",
                answerOption = optionMatch.groupValues[1].uppercase(),
                essayAnswer = "",
                explanation = withoutThink.take(240),
                reasoning = fullReason,
                usedModel = usedModel,
                usedVision = usedVision,
                cachedTokens = cachedTokens,
                promptTokens = promptTokens
            )
        } else {
            val cleanedEssay = humanizeEssayPostProcess(withoutThink)
            AiSolveResult(
                success = cleanedEssay.isNotBlank(),
                questionType = "essay",
                answerOption = "",
                essayAnswer = cleanedEssay,
                explanation = "",
                reasoning = nativeThought.ifEmpty { withoutThink },
                usedModel = usedModel,
                usedVision = usedVision,
                cachedTokens = cachedTokens,
                promptTokens = promptTokens,
                errorMessage = if (cleanedEssay.isBlank()) "Respons model kosong" else ""
            )
        }
    }

    /**
     * Strips residual chatbot wrappers, decorative markdown, curly quotes, and em/en dashes
     * per humanizer-id SKILL.md without changing factual content.
     */
    private fun humanizeEssayPostProcess(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""

        val leadingChatRegex = Regex(
            """^(?:(?:tentu(?:\s+saja)?|baik|siap|pertanyaan\s+bagus|kamu\s+benar\s+sekali)[!.,:\s]*)?(?:berikut(?:\s+adalah)?(?:\s+jawaban(?:nya)?)?|jawaban(?:\s+(?:uraian|singkat|lengkap))?)\s*[:\-]\s*""",
            RegexOption.IGNORE_CASE
        )
        text = text.replace(leadingChatRegex, "").trim()

        val trailingChatRegex = Regex(
            """(?:\n+\s*(?:semoga\s+(?:membantu|bermanfaat)|beri\s+tahu\s+saya\s+jika|apakah\s+kamu\s+ingin|mau\s+saya\s+lanjutkan|jangan\s+ragu\s+untuk\s+bertanya)[^\n]*)$""",
            RegexOption.IGNORE_CASE
        )
        text = text.replace(trailingChatRegex, "").trim()

        text = text
            .replace("\u2014", ", ")
            .replace("\u2013", ", ")
            .replace(" -- ", ", ")
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace(Regex("""\*\*([^*\n]+)\*\*"""), "$1")
            .replace(Regex("""^[ \t]*[-*]\s+""", RegexOption.MULTILINE), "")
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\s+,"""), ",")
            .trim()

        return text
    }

    private fun postJson(
        endpoint: String,
        apiKey: String,
        jsonBody: String,
        timeoutMs: Int,
        sessionId: String = ""
    ): String {
        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("HTTP-Referer", "https://quicknote.app")
            setRequestProperty("X-Title", "QuickNote")
            if (sessionId.isNotEmpty()) {
                setRequestProperty("X-Session-Id", sessionId)
            }
        }

        try {
            conn.outputStream.use { os ->
                os.write(jsonBody.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            if (code !in 200..299) {
                val apiErr = try {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                throw IllegalStateException("HTTP $code: ${apiErr ?: body.take(140)}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }
}
