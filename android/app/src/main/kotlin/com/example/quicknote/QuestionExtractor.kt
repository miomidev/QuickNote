package com.example.quicknote

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class BadgeCandidate(
    val letter: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = max(1, right - left)
    val height: Int get() = max(1, bottom - top)
}

data class OcrSegment(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = max(1, right - left)
    val height: Int get() = max(1, bottom - top)
}

data class ContentRow(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = max(1, bottom - top)
}

data class VisualCard(
    val rows: MutableList<ContentRow>,
    var optionLetter: String? = null
) {
    val left: Int get() = rows.minOf { it.left }
    val right: Int get() = rows.maxOf { it.right }
    val top: Int get() = rows.minOf { it.top }
    val bottom: Int get() = rows.maxOf { it.bottom }
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val anchorLeft: Int get() = rows.first().left
    val avgRowHeight: Double get() = rows.map { it.height }.average().coerceAtLeast(12.0)

    fun joinedText(): String {
        val sb = StringBuilder()
        for (row in rows) {
            val t = row.text.trim()
            if (t.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(t)
            } else if (sb.endsWith("-") && sb.length > 1 && sb[sb.length - 2].isLetter()) {
                sb.append(t)
            } else {
                sb.append(' ').append(t)
            }
        }
        return sb.toString().replace(Regex("""\s+"""), " ").trim()
    }
}

data class ExtractedQuestion(
    val detectedType: String,
    val questionParagraphs: List<String>,
    val optionsMap: Map<String, String>,
    val question: String,
    val options: List<String>,
    val formattedText: String,
    val rawText: String,
    val optionTapPoints: Map<String, Pair<Float, Float>> = emptyMap(),
    val hasBottomOptionComplete: Boolean = false
)

object QuestionExtractor {
    // Explicit option prefix MUST have punctuation (., ), ], :) or parentheses (A) - NEVER bare "A menyebabkan..."
    private val explicitOptionPrefixRegex =
        Regex("""^(?:\(([A-Ea-e])\)\s*|([A-Ea-e])[.\]:)]\s*)(.+)$""")
    private val standaloneBadgePunctRegex = Regex("""^\(?([A-Ea-e])\)?[.\]:)]$""")
    private val standaloneBadgeUpperRegex = Regex("""^\(?([A-E])\)?$""")
    private val timerAnywhereRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val listItemStartRegex = Regex("""^(?:\(\d+\)|\d+[.)]|[-•])\s+""")

    private val navTokenCleanupRegex = Regex("""^[<>«»←→‹›•\-_|\s]+|[<>«»←→‹›•\-_|\s]+$""")
    private val navPhraseRegex = Regex(
        """^(?:sebelumnya|berikutnya|selanjutnya|ragu(?:-ragu)?|selesai|lewati|kembali|kirim(?:\s+jawaban)?|submit|next|back|clear\s+form|kosongkan\s+formulir|jawaban\s+anda|your\s+answer|teks\s+jawaban\s+(?:singkat|panjang)|\*\s*menunjukkan\s+pertanyaan.*|\*\s*indicates\s+required.*|jangan\s+pernah\s+mengirimkan\s+sandi.*|google\s+formulir|google\s+forms|simpan(?:\s+jawaban)?|kumpulkan|lihat\s+pembahasan|pembahasan|tandai(?:\s+soal)?|sebelumnya\s+(?:berikutnya|selanjutnya|selesai)|(?:ragu(?:-ragu)?\s+)?(?:berikutnya|selanjutnya))$""",
        RegexOption.IGNORE_CASE
    )
    private val browserUrlBarRegex = Regex(
        """(?:https?://|docs\.google\.com|forms\.gle|\b[a-z0-9-]+\.(?:com|id|co\.id|net|org|edu)/)""",
        RegexOption.IGNORE_CASE
    )
    private val selfOverlayNoiseRegex = Regex(
        """^(?:QuickNote(?:\s*AI)?|QN|Scan\s*&\s*Salin|Scan\s*Baru|Scan\s*Lengkap|Auto-Jawab(?:\s*Soal)?|Tanya\s*AI|Salin|\+\s*Gabung|Preview|Detail|Stop|Salin\s*PG|Salin\s*Soal(?:\s*Saja)?)$""",
        RegexOption.IGNORE_CASE
    )
    private val imageCueRegex = Regex(
        """\b(?:perhatikan\s+(?:gambar|grafik|diagram|tabel|bagan|ilustrasi|kurva|peta)|(?:gambar|grafik|diagram|bagan|kurva)\s+(?:di\s+atas|di\s+bawah|berikut))\b""",
        RegexOption.IGNORE_CASE
    )

    fun areFramesVirtuallySame(prev: Bitmap, curr: Bitmap): Boolean {
        if (prev.width != curr.width || prev.height != curr.height) return false
        val w = curr.width
        val h = curr.height
        if (w <= 0 || h <= 0) return false

        val startX = (w * 0.12).toInt()
        val endX = (w * 0.88).toInt()
        val startY = (h * 0.18).toInt()
        val endY = (h * 0.82).toInt()

        val stepX = max(1, (endX - startX) / 22)
        val stepY = max(1, (endY - startY) / 26)

        var total = 0
        var changed = 0
        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                val p1 = prev.getPixel(x, y)
                val p2 = curr.getPixel(x, y)
                val diff = abs(Color.red(p1) - Color.red(p2)) +
                    abs(Color.green(p1) - Color.green(p2)) +
                    abs(Color.blue(p1) - Color.blue(p2))
                if (diff > 36) {
                    changed++
                }
                total++
                x += stepX
            }
            y += stepY
        }
        if (total == 0) return true
        return (changed.toDouble() / total.toDouble()) < 0.018
    }

    fun hasVisualDiagramOrImage(
        bitmap: Bitmap,
        visionText: Text,
        extractedText: String
    ): Boolean {
        if (imageCueRegex.containsMatchIn(extractedText)) {
            return true
        }
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false

        val contentTop = (h * 0.14).toInt()
        val contentBottom = (h * 0.85).toInt()
        if (contentBottom <= contentTop) return false

        // Mark Y rows occupied by OCR lines
        val occupied = BooleanArray(h)
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val pad = 8
                val t = (box.top - pad).coerceIn(0, h - 1)
                val b = (box.bottom + pad).coerceIn(0, h - 1)
                for (yy in t..b) {
                    occupied[yy] = true
                }
            }
        }

        // Look for any vertical text-free gap >= 11% of screen height containing non-background graphics
        val minGapHeight = (h * 0.11).toInt().coerceAtLeast(80)
        var gapStart = -1
        for (y in contentTop..contentBottom) {
            if (!occupied[y]) {
                if (gapStart == -1) gapStart = y
            } else {
                if (gapStart != -1 && (y - gapStart) >= minGapHeight) {
                    if (bandHasGraphicContent(bitmap, gapStart, y)) return true
                }
                gapStart = -1
            }
        }
        if (gapStart != -1 && (contentBottom - gapStart) >= minGapHeight) {
            if (bandHasGraphicContent(bitmap, gapStart, contentBottom)) return true
        }
        return false
    }

    private fun bandHasGraphicContent(bitmap: Bitmap, topY: Int, bottomY: Int): Boolean {
        val w = bitmap.width
        val startX = (w * 0.16).toInt()
        val endX = (w * 0.84).toInt()
        val stepX = max(1, (endX - startX) / 28)
        val stepY = max(1, (bottomY - topY) / 18)

        var samples = 0
        var nonWhitePixels = 0
        var highContrastTransitions = 0

        var y = topY + stepY / 2
        while (y < bottomY) {
            var prevLuma = -1
            var x = startX
            while (x < endX) {
                val px = bitmap.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val luma = (r * 299 + g * 587 + b * 114) / 1000
                // Bimbel RBS background/cards are white/very light gray (luma > 235)
                if (luma < 215 || abs(r - g) > 26 || abs(g - b) > 26) {
                    nonWhitePixels++
                }
                if (prevLuma >= 0 && abs(luma - prevLuma) > 38) {
                    highContrastTransitions++
                }
                prevLuma = luma
                samples++
                x += stepX
            }
            y += stepY
        }
        if (samples == 0) return false
        val nonWhiteRatio = nonWhitePixels.toDouble() / samples.toDouble()
        val transitionRatio = highContrastTransitions.toDouble() / samples.toDouble()
        return nonWhiteRatio >= 0.065 && transitionRatio >= 0.035
    }

    fun isFrameBlockedByFlagSecure(bitmap: Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false

        val startX = (width * 0.15).toInt()
        val endX = (width * 0.85).toInt()
        val startY = (height * 0.15).toInt()
        val endY = (height * 0.85).toInt()

        val stepX = max(1, (endX - startX) / 16)
        val stepY = max(1, (endY - startY) / 24)

        var totalSamples = 0
        var blackSamples = 0

        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.red(pixel) <= 4 && Color.green(pixel) <= 4 && Color.blue(pixel) <= 4) {
                    blackSamples++
                }
                totalSamples++
                x += stepX
            }
            y += stepY
        }

        if (totalSamples == 0) return false
        return (blackSamples.toDouble() / totalSamples.toDouble()) >= 0.985
    }

    private fun isNavigationNoise(text: String): Boolean {
        val cleaned = text.replace(navTokenCleanupRegex, "").replace(Regex("""\s+"""), " ").trim()
        if (cleaned.isEmpty()) return true
        if (selfOverlayNoiseRegex.matches(cleaned)) return true
        return navPhraseRegex.matches(cleaned)
    }

    fun extractFromVisionText(
        visionText: Text,
        screenWidth: Int,
        screenHeight: Int,
        requestedMode: String = "auto"
    ): ExtractedQuestion {
        val safeWidth = max(1, screenWidth)
        val safeHeight = max(1, screenHeight)

        // 1. Detect top status bar & pinned exam AppBar (e.g. timer "01:16" row)
        var headerCutoffY = (safeHeight * 0.048).toInt()
        val maxHeaderScanY = (safeHeight * 0.16).toInt()
        val bottomFooterStartY = (safeHeight * 0.89).toInt()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val txt = line.text.trim()
                if (txt.isEmpty()) continue
                if (box.top < maxHeaderScanY &&
                    (timerAnywhereRegex.containsMatchIn(txt) || browserUrlBarRegex.containsMatchIn(txt))
                ) {
                    val lineH = max(1, box.bottom - box.top)
                    headerCutoffY = max(headerCutoffY, box.bottom + (lineH * 0.55).toInt())
                }
            }
        }

        val badges = mutableListOf<BadgeCandidate>()
        val segments = mutableListOf<OcrSegment>()

        // 2. Collect badges and content segments
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val rawLine = line.text.trim()
                if (rawLine.isEmpty()) continue

                // Skip Android status bar and detected AppBar band
                if (box.centerY() <= headerCutoffY) continue

                // Skip top truncated AppBar title if no timer was present (e.g. "TES KOGNITIF C...")
                if (box.top < (safeHeight * 0.115).toInt() &&
                    (rawLine.endsWith("...") || rawLine.endsWith("…")) &&
                    rawLine.length <= 28
                ) {
                    continue
                }

                // Skip bottom navigation buttons
                if (isNavigationNoise(rawLine)) continue
                if (box.top >= bottomFooterStartY &&
                    (rawLine.contains("Sebelumnya", ignoreCase = true) ||
                        rawLine.contains("Berikutnya", ignoreCase = true) ||
                        rawLine.contains("Selanjutnya", ignoreCase = true) ||
                        rawLine.contains("Selesai", ignoreCase = true))
                ) {
                    continue
                }

                // Check standalone circle badge in left column
                val standaloneLetter = matchStandaloneBadge(rawLine, box, safeWidth)
                if (standaloneLetter != null) {
                    badges.add(
                        BadgeCandidate(
                            letter = standaloneLetter,
                            left = box.left,
                            top = box.top,
                            right = box.right,
                            bottom = box.bottom
                        )
                    )
                    continue
                }

                // Check if ML Kit merged a left-column circle badge + first line of option text
                val elements = line.elements
                if (elements.size >= 2) {
                    val firstElem = elements[0]
                    val secondElem = elements[1]
                    val fBox = firstElem.boundingBox
                    val sBox = secondElem.boundingBox
                    if (fBox != null && sBox != null) {
                        val elemLetter = matchStandaloneBadge(firstElem.text.trim(), fBox, safeWidth)
                        val lineH = max(1, box.bottom - box.top)
                        val xGap = sBox.left - fBox.right
                        if (elemLetter != null && xGap > lineH * 0.6) {
                            badges.add(
                                BadgeCandidate(
                                    letter = elemLetter,
                                    left = fBox.left,
                                    top = fBox.top,
                                    right = fBox.right,
                                    bottom = fBox.bottom
                                )
                            )
                            val restText = elements.drop(1).joinToString(" ") { it.text.trim() }.trim()
                            val lastBox = elements.last().boundingBox ?: sBox
                            if (restText.isNotEmpty() && !isNavigationNoise(restText)) {
                                segments.add(
                                    OcrSegment(
                                        text = restText,
                                        left = sBox.left,
                                        top = min(sBox.top, lastBox.top),
                                        right = max(sBox.right, lastBox.right),
                                        bottom = max(sBox.bottom, lastBox.bottom)
                                    )
                                )
                            }
                            continue
                        }
                    }
                }

                segments.add(
                    OcrSegment(
                        text = rawLine,
                        left = box.left,
                        top = box.top,
                        right = box.right,
                        bottom = box.bottom
                    )
                )
            }
        }

        if (segments.isEmpty()) {
            return ExtractedQuestion(
                detectedType = if (requestedMode.equals("pg", true)) "Pilihan Ganda" else "Essay",
                questionParagraphs = emptyList(),
                optionsMap = emptyMap(),
                question = "",
                options = emptyList(),
                formattedText = "",
                rawText = ""
            )
        }

        // 3. Merge segments on the same horizontal row
        segments.sortWith(compareBy<OcrSegment> { it.top }.thenBy { it.left })
        val rowGroups = mutableListOf<MutableList<OcrSegment>>()
        for (seg in segments) {
            val matchingRow = rowGroups.lastOrNull { row ->
                val ref = row.first()
                val avgH = (ref.height + seg.height) / 2.0
                abs(ref.centerY - seg.centerY) <= max(12.0, avgH * 0.52)
            }
            if (matchingRow != null) {
                matchingRow.add(seg)
            } else {
                rowGroups.add(mutableListOf(seg))
            }
        }

        val rows = rowGroups.mapNotNull { group ->
            group.sortBy { it.left }
            val merged = group.joinToString(" ") { it.text }.replace(Regex("""\s+"""), " ").trim()
            if (merged.isEmpty() || isNavigationNoise(merged)) {
                null
            } else {
                ContentRow(
                    text = merged,
                    left = group.first().left,
                    top = group.minOf { it.top },
                    right = group.maxOf { it.right },
                    bottom = group.maxOf { it.bottom }
                )
            }
        }

        val rawText = rows.joinToString("\n") { it.text }
        if (rows.isEmpty()) {
            return ExtractedQuestion(
                detectedType = if (requestedMode.equals("pg", true)) "Pilihan Ganda" else "Essay",
                questionParagraphs = emptyList(),
                optionsMap = emptyMap(),
                question = "",
                options = emptyList(),
                formattedText = "",
                rawText = ""
            )
        }

        // 4. Cluster ContentRows into VisualCards (paragraphs / option cards)
        val cards = mutableListOf<VisualCard>()
        for (row in rows) {
            if (cards.isEmpty()) {
                cards.add(VisualCard(mutableListOf(row)))
                continue
            }
            val currentCard = cards.last()
            val prevRow = currentCard.rows.last()
            val avgH = (prevRow.height + row.height) / 2.0
            val verticalGap = row.top - prevRow.bottom
            val leftShift = abs(row.left - currentCard.anchorLeft)
            val startsWithOption = explicitOptionPrefixRegex.containsMatchIn(row.text)
            val startsWithList = listItemStartRegex.containsMatchIn(row.text)

            val shouldSplit = verticalGap > avgH * 0.95 ||
                leftShift > safeWidth * 0.065 ||
                startsWithOption ||
                startsWithList

            if (shouldSplit) {
                cards.add(VisualCard(mutableListOf(row)))
            } else {
                currentCard.rows.add(row)
            }
        }

        // 5. Assign option letters to VisualCards
        // Pass 1: Explicit inline prefix (e.g., "A. Mitokondria" or "(B) Kloroplas")
        for (card in cards) {
            val firstText = card.rows.first().text
            val match = explicitOptionPrefixRegex.matchEntire(firstText)
            if (match != null) {
                val letter = (match.groupValues[1].ifEmpty { match.groupValues[2] }).uppercase()
                val rest = match.groupValues[3].trim()
                if (rest.isNotEmpty()) {
                    card.optionLetter = letter
                    val oldFirst = card.rows.first()
                    card.rows[0] = oldFirst.copy(text = rest)
                }
            }
        }

        // Pass 2: Spatial circle badge matching (badge.centerY inside card vertical span!)
        badges.sortBy { it.centerY }
        for (badge in badges) {
            val matchingCard = cards
                .filter { card ->
                    card.optionLetter == null &&
                        card.anchorLeft >= badge.left + (badge.width * 0.25).toInt() &&
                        badge.centerY >= (card.top - (card.avgRowHeight * 0.65).toInt()) &&
                        badge.centerY <= (card.bottom + (card.avgRowHeight * 0.65).toInt())
                }
                .minByOrNull { card -> abs(card.centerY - badge.centerY) }

            if (matchingCard != null) {
                matchingCard.optionLetter = badge.letter
            }
        }

        // Pass 3: Infer missing badge on selected/colored option cards sharing the exact option indentation!
        val badgedCards = cards.filter { it.optionLetter != null }
        if (badgedCards.isNotEmpty()) {
            val sortedLefts = badgedCards.map { it.anchorLeft }.sorted()
            val medianOptionLeft = sortedLefts[sortedLefts.size / 2]
            val indentTolerance = (safeWidth * 0.045).toInt()
            val isClearlyIndentedOptionLayout = medianOptionLeft > (safeWidth * 0.14).toInt()

            if (isClearlyIndentedOptionLayout) {
                // Infer leading 'A' right before 'B'
                for (i in 0 until cards.size - 1) {
                    if (cards[i].optionLetter == null &&
                        cards[i + 1].optionLetter == "B" &&
                        abs(cards[i].anchorLeft - medianOptionLeft) <= indentTolerance
                    ) {
                        cards[i].optionLetter = "A"
                    }
                }
                // Infer single-step gap (e.g., 'D' between 'C' and 'E', or 'B' between 'A' and 'C')
                for (i in 1 until cards.size - 1) {
                    val prevL = cards[i - 1].optionLetter?.firstOrNull()
                    val nextL = cards[i + 1].optionLetter?.firstOrNull()
                    if (cards[i].optionLetter == null &&
                        prevL != null &&
                        nextL != null &&
                        (nextL - prevL) == 2 &&
                        abs(cards[i].anchorLeft - medianOptionLeft) <= indentTolerance
                    ) {
                        cards[i].optionLetter = (prevL + 1).toString()
                    }
                }
                // Infer trailing next option (e.g., 'E' after 'D')
                for (i in 1 until cards.size) {
                    val prevL = cards[i - 1].optionLetter?.firstOrNull()
                    if (cards[i].optionLetter == null &&
                        prevL != null &&
                        prevL in 'A'..'D' &&
                        abs(cards[i].anchorLeft - medianOptionLeft) <= indentTolerance
                    ) {
                        cards[i].optionLetter = (prevL + 1).toString()
                    }
                }
            }
        }

        // 6. Build structured Question paragraphs + Options map
        val firstOptionIdx = cards.indexOfFirst { it.optionLetter != null }
        val optionCount = cards.count { it.optionLetter != null }
        // Even if scrolled down so only 2+ options (e.g., B..E or C..E) are visible, it's still PG!
        val isPgScreen = optionCount >= 2 ||
            (optionCount == 1 && requestedMode.equals("pg", ignoreCase = true))

        val questionParagraphs = mutableListOf<String>()
        val optionsMap = TreeMap<String, String>()
        val tapPoints = mutableMapOf<String, Pair<Float, Float>>()

        for (badge in badges) {
            val bx = (badge.left + badge.right) / 2f
            val by = badge.centerY.toFloat()
            tapPoints[badge.letter] = bx to by
        }

        var bottomOptionComplete = false
        if (isPgScreen && firstOptionIdx >= 0) {
            for (i in 0 until firstOptionIdx) {
                val p = cards[i].joinedText()
                if (p.isNotEmpty()) questionParagraphs.add(p)
            }
            var activeLetter: String? = null
            for (i in firstOptionIdx until cards.size) {
                val card = cards[i]
                val text = card.joinedText()
                if (text.isEmpty()) continue
                if (card.optionLetter != null) {
                    activeLetter = card.optionLetter!!
                    tapPoints[activeLetter] = card.centerX.toFloat() to card.centerY.toFloat()
                    if (activeLetter == "E" && card.bottom < (safeHeight * 0.83).toInt()) {
                        bottomOptionComplete = true
                    }
                    val existing = optionsMap[activeLetter]
                    optionsMap[activeLetter] = if (existing.isNullOrEmpty()) text else "$existing $text"
                } else if (activeLetter != null) {
                    optionsMap[activeLetter] = "${optionsMap[activeLetter]} $text".trim()
                }
            }
        } else {
            for (card in cards) {
                val p = card.joinedText()
                if (p.isNotEmpty()) questionParagraphs.add(p)
            }
        }

        return buildExtractedResult(
            questionParagraphs = questionParagraphs,
            optionsMap = optionsMap,
            requestedMode = requestedMode,
            rawText = rawText,
            optionTapPoints = tapPoints,
            hasBottomOptionComplete = bottomOptionComplete
        )
    }

    fun mergeExtractions(
        previous: ExtractedQuestion,
        next: ExtractedQuestion,
        requestedMode: String = "auto"
    ): ExtractedQuestion {
        // 1. Merge options A..E, keeping fuller text or stitching partial overlap
        val mergedOptions = TreeMap<String, String>()
        for ((k, v) in previous.optionsMap) {
            if (v.isNotBlank()) mergedOptions[k] = v.trim()
        }
        for ((k, v) in next.optionsMap) {
            val incoming = v.trim()
            if (incoming.isEmpty()) continue
            val existing = mergedOptions[k]
            if (existing == null) {
                mergedOptions[k] = incoming
            } else {
                mergedOptions[k] = mergeOverlappingText(existing, incoming)
            }
        }

        // 2. Merge question paragraphs with overlap deduplication
        val mergedParagraphs = mutableListOf<String>()
        for (p in previous.questionParagraphs) {
            addOrMergeParagraph(mergedParagraphs, p)
        }
        for (p in next.questionParagraphs) {
            addOrMergeParagraph(mergedParagraphs, p)
        }

        // 3. Remove any trailing "question" fragment from Screen 1 that actually belongs to an Option revealed on Screen 2!
        if (mergedOptions.isNotEmpty()) {
            val normalizedOptionValues = mergedOptions.values.map { normalizeForCompare(it) }
            mergedParagraphs.removeAll { para ->
                val normPara = normalizeForCompare(para)
                normPara.length >= 10 && normalizedOptionValues.any { opt -> opt.contains(normPara) }
            }
        }

        val combinedRaw = listOf(previous.rawText.trim(), next.rawText.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n---\n")

        return buildExtractedResult(
            questionParagraphs = mergedParagraphs,
            optionsMap = mergedOptions,
            requestedMode = requestedMode,
            rawText = combinedRaw,
            optionTapPoints = next.optionTapPoints,
            hasBottomOptionComplete = previous.hasBottomOptionComplete || next.hasBottomOptionComplete
        )
    }

    fun reformatForMode(existing: ExtractedQuestion, requestedMode: String): ExtractedQuestion {
        return buildExtractedResult(
            questionParagraphs = existing.questionParagraphs,
            optionsMap = existing.optionsMap,
            requestedMode = requestedMode,
            rawText = existing.rawText,
            optionTapPoints = existing.optionTapPoints,
            hasBottomOptionComplete = existing.hasBottomOptionComplete
        )
    }

    private fun buildExtractedResult(
        questionParagraphs: List<String>,
        optionsMap: Map<String, String>,
        requestedMode: String,
        rawText: String,
        optionTapPoints: Map<String, Pair<Float, Float>> = emptyMap(),
        hasBottomOptionComplete: Boolean = false
    ): ExtractedQuestion {
        val hasValidPg = optionsMap.size >= 2 ||
            (optionsMap.size == 1 && requestedMode.equals("pg", ignoreCase = true))
        val detectedType = if (hasValidPg) "Pilihan Ganda" else "Essay"

        val finalQuestion = formatQuestionParagraphs(questionParagraphs)
        val formattedOptions = if (hasValidPg) {
            optionsMap.entries.map { (letter, body) -> "$letter. $body" }
        } else {
            emptyList()
        }

        val usePgOutput = when (requestedMode.lowercase()) {
            "essay" -> false
            "pg" -> formattedOptions.isNotEmpty()
            else -> hasValidPg
        }

        val formattedText = if (usePgOutput && formattedOptions.isNotEmpty()) {
            buildString {
                if (finalQuestion.isNotEmpty()) {
                    append(finalQuestion)
                    append("\n\n")
                }
                append(formattedOptions.joinToString("\n"))
            }.trim()
        } else {
            finalQuestion
        }

        return ExtractedQuestion(
            detectedType = detectedType,
            questionParagraphs = questionParagraphs,
            optionsMap = optionsMap,
            question = finalQuestion,
            options = formattedOptions,
            formattedText = formattedText,
            rawText = rawText,
            optionTapPoints = optionTapPoints,
            hasBottomOptionComplete = hasBottomOptionComplete
        )
    }

    private fun formatQuestionParagraphs(paragraphs: List<String>): String {
        if (paragraphs.isEmpty()) return ""
        val sb = StringBuilder()
        for (p in paragraphs) {
            val trimmed = p.trim()
            if (trimmed.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(trimmed)
            } else if (listItemStartRegex.containsMatchIn(trimmed)) {
                sb.append('\n').append(trimmed)
            } else {
                sb.append("\n\n").append(trimmed)
            }
        }
        return sb.toString().trim()
    }

    private fun addOrMergeParagraph(target: MutableList<String>, candidateRaw: String) {
        val candidate = candidateRaw.trim()
        if (candidate.isEmpty()) return
        val normCand = normalizeForCompare(candidate)
        if (normCand.isEmpty()) return

        for (i in target.indices) {
            val normExisting = normalizeForCompare(target[i])
            if (normExisting.contains(normCand)) {
                return
            }
            if (normCand.contains(normExisting)) {
                target[i] = candidate
                return
            }
        }

        if (target.isNotEmpty()) {
            val last = target.last()
            val stitched = tryStitchOverlap(last, candidate)
            if (stitched != null) {
                target[target.lastIndex] = stitched
                return
            }
        }

        target.add(candidate)
    }

    private fun mergeOverlappingText(first: String, second: String): String {
        val normFirst = normalizeForCompare(first)
        val normSecond = normalizeForCompare(second)
        if (normFirst.contains(normSecond)) return first
        if (normSecond.contains(normFirst)) return second
        tryStitchOverlap(first, second)?.let { return it }
        tryStitchOverlap(second, first)?.let { return it }
        return if (second.length >= first.length) second else first
    }

    private fun tryStitchOverlap(a: String, b: String): String? {
        val wordsA = a.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val wordsB = b.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val maxK = min(wordsA.size, wordsB.size)
        for (k in maxK downTo 3) {
            val suffixA = wordsA.subList(wordsA.size - k, wordsA.size)
                .joinToString(" ") { normalizeForCompare(it) }
            val prefixB = wordsB.subList(0, k)
                .joinToString(" ") { normalizeForCompare(it) }
            if (suffixA.length >= 12 && suffixA == prefixB) {
                val restB = wordsB.subList(k, wordsB.size).joinToString(" ")
                return if (restB.isEmpty()) a else "$a $restB"
            }
        }
        return null
    }

    private fun normalizeForCompare(text: String): String {
        return text.lowercase()
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
    }

    private fun matchStandaloneBadge(text: String, box: Rect, screenWidth: Int): String? {
        if (box.left > (screenWidth * 0.25).toInt()) return null
        if (box.width() > (screenWidth * 0.15).toInt()) return null

        standaloneBadgePunctRegex.matchEntire(text)?.let {
            return it.groupValues[1].uppercase()
        }
        standaloneBadgeUpperRegex.matchEntire(text)?.let {
            return it.groupValues[1].uppercase()
        }
        return null
    }
}
