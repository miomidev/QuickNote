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
    val usedModel: String,
    val usedVision: Boolean,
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
            return false to "API Key masih kosong"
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
            false to (e.message ?: "Koneksi gagal")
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
                usedModel = "",
                usedVision = false,
                errorMessage = "API Key belum diisi di tab Pengaturan AI"
            )
        }

        val shouldUseVision = when (config.visionRouting.lowercase()) {
            "always_vision" -> config.visionModel.isNotBlank() && frameBase64Jpegs.isNotEmpty()
            "text_only" -> false
            else -> {
                // Hybrid: use vision when image/diagram detected OR OCR text is too empty/incomplete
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
                usedModel = "",
                usedVision = shouldUseVision,
                errorMessage = "Model AI belum dikonfigurasi"
            )
        }

        val forcedTypeHint = when (requestedMode.lowercase()) {
            "pg" -> "Soal ini adalah Pilihan Ganda (pilih tepat satu huruf A, B, C, D, atau E)."
            "essay" -> "Soal ini adalah Essay/Uraian (berikan jawaban uraian yang siap diisi ke kolom jawaban)."
            else -> if (extracted.options.size >= 2) {
                "Soal ini terdeteksi Pilihan Ganda (pilih tepat satu huruf dari opsi yang tersedia: A, B, C, D, atau E)."
            } else {
                "Tentukan apakah soal ini Pilihan Ganda (A-E) atau Essay/Uraian berdasarkan isi soal."
            }
        }

        val systemPrompt = """
Kamu adalah asisten penyelesai soal ujian akademik berbahasa Indonesia yang sangat teliti dan akurat.
Analisis soal (beserta gambar/grafik/rumus jika dilampirkan) lalu jawab HANYA dalam format JSON valid tanpa teks tambahan di luar JSON:
{
  "question_type": "pg" atau "essay",
  "answer_option": "A" atau "B" atau "C" atau "D" atau "E" (kosongkan "" jika essay),
  "essay_answer": "jawaban uraian langsung siap tempel tanpa kalimat pembuka (kosongkan \"\" jika pg)",
  "short_explanation": "penjelasan singkat 1-2 kalimat mengapa jawaban tersebut benar"
}
""".trimIndent()

        val textPrompt = buildString {
            appendLine(forcedTypeHint)
            if (extracted.formattedText.isNotBlank()) {
                appendLine()
                appendLine("Hasil pembacaan teks soal:")
                appendLine(extracted.formattedText)
            } else {
                appendLine("Baca seluruh soal dan opsi langsung dari gambar tangkapan layar terlampir.")
            }
        }.trim()

        return try {
            val endpoint = buildChatCompletionsUrl(config.baseUrl)
            val messages = JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    }
                )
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

            val payload = JSONObject().apply {
                put("model", chosenModel)
                put("messages", messages)
                put("temperature", 0.1)
                put("max_tokens", 900)
            }

            val rawHttp = postJson(endpoint, config.apiKey, payload.toString(), timeoutMs = 45000)
            val root = JSONObject(rawHttp)
            val rawContent = root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "")
                .trim()

            parseAiContent(
                rawContent = rawContent,
                defaultPg = extracted.options.size >= 2 && !requestedMode.equals("essay", true),
                usedModel = chosenModel,
                usedVision = shouldUseVision
            )
        } catch (e: Exception) {
            AiSolveResult(
                success = false,
                questionType = "",
                answerOption = "",
                essayAnswer = "",
                explanation = "",
                usedModel = chosenModel,
                usedVision = shouldUseVision,
                errorMessage = e.message ?: "Gagal memanggil AI API"
            )
        }
    }

    private fun parseAiContent(
        rawContent: String,
        defaultPg: Boolean,
        usedModel: String,
        usedVision: Boolean
    ): AiSolveResult {
        // Strip <think>...</think> blocks if user chooses deepseek-reasoner / R1
        val withoutThink = rawContent.replace(
            Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE),
            ""
        ).trim()

        // Extract JSON object substring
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
                val explanation = obj.optString("short_explanation", "").trim()

                val finalType = if (validOpt.isNotEmpty() && qTypeRaw != "essay") "pg" else "essay"
                return AiSolveResult(
                    success = true,
                    questionType = finalType,
                    answerOption = validOpt,
                    essayAnswer = if (finalType == "essay" && essayAns.isEmpty()) explanation else essayAns,
                    explanation = explanation,
                    usedModel = usedModel,
                    usedVision = usedVision
                )
            } catch (_: Exception) {
                // Fall through to regex fallback
            }
        }

        // Resilient plain-text fallback
        val optionMatch = Regex(
            """(?:jawaban|answer|opsi|pilihan)\s*[:=-]?\s*\**([A-E])\b""",
            RegexOption.IGNORE_CASE
        ).find(withoutThink) ?: Regex("""^\s*\**([A-E])[.)\s]""").find(withoutThink)

        return if (defaultPg && optionMatch != null) {
            AiSolveResult(
                success = true,
                questionType = "pg",
                answerOption = optionMatch.groupValues[1].uppercase(),
                essayAnswer = "",
                explanation = withoutThink.take(260),
                usedModel = usedModel,
                usedVision = usedVision
            )
        } else {
            AiSolveResult(
                success = withoutThink.isNotBlank(),
                questionType = "essay",
                answerOption = "",
                essayAnswer = withoutThink,
                explanation = "",
                usedModel = usedModel,
                usedVision = usedVision,
                errorMessage = if (withoutThink.isBlank()) "Respons AI kosong" else ""
            )
        }
    }

    private fun postJson(
        endpoint: String,
        apiKey: String,
        jsonBody: String,
        timeoutMs: Int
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
            setRequestProperty("HTTP-Referer", "https://quicknote.bimbelrbs.test")
            setRequestProperty("X-Title", "QuickNote Security Simulator")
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
