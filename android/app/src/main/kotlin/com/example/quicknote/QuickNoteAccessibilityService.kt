package com.example.quicknote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max

class QuickNoteAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: QuickNoteAccessibilityService? = null
            private set

        @Volatile
        var lastForegroundPackage: String = ""
            private set

        private val placeholderInputRegex = Regex(
            """^(?:jawaban\s+anda|your\s+answer|teks\s+jawaban\s+singkat|teks\s+jawaban\s+panjang|ketik\s+jawaban.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val formBoilerplateRegex = Regex(
            """^(?:\*\s*menunjukkan\s+pertanyaan.*|\*\s*indicates\s+required.*|wajib\s+diisi|required|\d+\s+poin|\d+\s+points?|kosongkan\s+formulir|clear\s+form|kirim|submit|berikutnya|kembali|next|back|jangan\s+pernah\s+mengirimkan\s+sandi.*|google\s+formulir|google\s+forms)$""",
            RegexOption.IGNORE_CASE
        )

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expected = "${context.packageName}/${QuickNoteAccessibilityService::class.java.name}"
            val expectedShort = "${context.packageName}/.${QuickNoteAccessibilityService::class.java.simpleName}"
            return enabledServices.contains(expected, ignoreCase = true) ||
                enabledServices.contains(expectedShort, ignoreCase = true)
        }
    }

    private data class SemTextItem(
        val text: String,
        val rect: Rect
    )

    private data class SemOptionItem(
        val node: AccessibilityNodeInfo,
        val label: String,
        val tapRect: Rect,
        val groupRect: Rect,
        val isChecked: Boolean
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg.isNotBlank() &&
            pkg != packageName &&
            pkg != "com.android.systemui" &&
            !pkg.contains("inputmethod", ignoreCase = true) &&
            !pkg.contains("keyboard", ignoreCase = true)
        ) {
            lastForegroundPackage = pkg
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AccessibilityOverlayEngine.onServiceDisconnected()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityOverlayEngine.onServiceDisconnected()
        instance = null
        super.onDestroy()
    }

    /**
     * Checks that the foreground window is an external app (not QuickNote itself).
     * Works flexibly on any foreground app currently opened by the user (Bimbel RBS, Chrome/Google Forms, etc.).
     */
    fun canInteractWithCurrentApp(): Boolean {
        val rootPkg = try {
            rootInActiveWindow?.packageName?.toString() ?: ""
        } catch (_: Exception) {
            ""
        }
        // Only skip if QuickNote's own main Flutter Activity is the actual foreground screen
        return rootPkg != packageName
    }

    /**
     * Inspects AccessibilityNodeInfo tree for structured web/native forms (e.g. Google Forms in Chrome)
     * where multiple-choice options use RadioButton / CheckBox nodes without explicit "A., B., C." letters,
     * or where multiple questions appear on the same scrollable page!
     */
    fun extractStructuredFormQuestion(
        screenWidth: Int,
        screenHeight: Int,
        requestedMode: String
    ): ExtractedQuestion? {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return null

        val pkg = root.packageName?.toString() ?: ""
        if (pkg == packageName) return null

        val minTop = (screenHeight * 0.11).toInt()
        val maxBottom = (screenHeight * 0.90).toInt()

        val textItems = mutableListOf<SemTextItem>()
        val rawRadioNodes = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        val editNodes = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()

        fun traverse(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            val cls = node.className?.toString() ?: ""
            val rect = Rect()
            node.getBoundsInScreen(rect)

            val inViewport = rect.bottom > minTop && rect.top < maxBottom && rect.width() > 16 && rect.height() > 16
            val isRadioOrCheck = cls.contains("RadioButton", ignoreCase = true) ||
                cls.contains("CheckBox", ignoreCase = true) ||
                (node.isCheckable && !cls.contains("Switch", ignoreCase = true))
            val isEdit = node.isEditable ||
                cls.contains("EditText", ignoreCase = true) ||
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

            if (inViewport && isRadioOrCheck) {
                rawRadioNodes.add(node to rect)
            } else if (inViewport && isEdit && rect.width() > screenWidth * 0.22) {
                // Ignore Chrome top URL bar EditText (top < 14% screenHeight)
                if (rect.top >= (screenHeight * 0.14).toInt()) {
                    editNodes.add(node to rect)
                }
            } else if (inViewport) {
                val txt = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
                if (txt.isNotEmpty() &&
                    !formBoilerplateRegex.matches(txt) &&
                    !placeholderInputRegex.matches(txt) &&
                    !(rect.top < (screenHeight * 0.15).toInt() && txt.contains("docs.google.com", true))
                ) {
                    textItems.add(SemTextItem(txt, rect))
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                traverse(child)
            }
        }

        traverse(root)

        // Google Forms multiple-choice options often omit A-E prefixes on RadioButton nodes.
        if (rawRadioNodes.size >= 2 && !requestedMode.equals("essay", ignoreCase = true)) {
            val resolvedRadios = rawRadioNodes
                .sortedBy { it.second.centerY() }
                .mapNotNull { (node, rRect) ->
                    var label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
                    if (label.isEmpty()) {
                        // Look for sibling label text aligned vertically with the radio circle
                        val aligned = textItems
                            .filter { t ->
                                t.rect.left >= rRect.left - 8 &&
                                    abs(t.rect.centerY() - rRect.centerY()) <= max(rRect.height(), t.rect.height())
                            }
                            .sortedBy { it.rect.left }
                        label = aligned.joinToString(" ") { it.text }.trim()
                    }
                    if (label.isEmpty() || formBoilerplateRegex.matches(label)) {
                        null
                    } else {
                        val unionRect = Rect(rRect)
                        textItems.firstOrNull { it.text == label || label.contains(it.text) }?.let {
                            unionRect.union(it.rect)
                        }
                        SemOptionItem(node, label, rRect, unionRect, node.isChecked)
                    }
                }
                .distinctBy { "${it.groupRect.centerY() / 18}_${it.label}" }

            if (resolvedRadios.size >= 2) {
                // Cluster into distinct questions on multi-question Google Form pages
                val groups = mutableListOf<MutableList<SemOptionItem>>()
                for (opt in resolvedRadios) {
                    val current = groups.lastOrNull()
                    if (current == null) {
                        groups.add(mutableListOf(opt))
                    } else {
                        val prev = current.last()
                        val gap = opt.groupRect.top - prev.groupRect.bottom
                        // Check if a non-option question prompt sits between prev and opt
                        val hasInterveningPrompt = gap > (screenHeight * 0.08).toInt() &&
                            textItems.any { t ->
                                t.rect.top > prev.groupRect.bottom + 6 &&
                                    t.rect.bottom < opt.groupRect.top - 6 &&
                                    t.text.length >= 10 &&
                                    current.none { c -> c.label.contains(t.text) }
                            }
                        if (gap > (screenHeight * 0.17).toInt() || hasInterveningPrompt || current.size >= 5) {
                            groups.add(mutableListOf(opt))
                        } else {
                            current.add(opt)
                        }
                    }
                }

                val validGroups = groups.filter { it.size >= 2 }
                // Pick the first UNANSWERED radio group on screen (so tapping Auto-Jawab again moves to Question 2!)
                val targetGroup = validGroups.firstOrNull { g -> g.none { it.isChecked } }
                    ?: validGroups.firstOrNull()

                if (targetGroup != null) {
                    val targetIdx = groups.indexOf(targetGroup)
                    val prevGroupBottom = if (targetIdx > 0) {
                        groups[targetIdx - 1].maxOf { it.groupRect.bottom } + 12
                    } else {
                        minTop
                    }
                    val firstOptTop = targetGroup.first().groupRect.top
                    val optionLabelsSet = targetGroup.map { it.label }.toSet()

                    val promptLines = textItems
                        .filter { t ->
                            t.rect.top >= prevGroupBottom &&
                                t.rect.bottom <= firstOptTop + 8 &&
                                t.text !in optionLabelsSet
                        }
                        .sortedWith(compareBy<SemTextItem> { it.rect.top }.thenBy { it.rect.left })
                        .map { it.text.replace(Regex("""\s*\*\s*$"""), "").trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()

                    val letters = listOf("A", "B", "C", "D", "E")
                    val optionsMap = TreeMap<String, String>()
                    val tapPoints = mutableMapOf<String, Pair<Float, Float>>()

                    for ((idx, opt) in targetGroup.take(5).withIndex()) {
                        val letter = letters[idx]
                        // Strip existing "A. " if teacher already typed it in Google Form
                        val cleanedLabel = opt.label
                            .replace(Regex("""^(?:\([A-Ea-e]\)|[A-Ea-e][.\]:)])\s+"""), "")
                            .trim()
                        optionsMap[letter] = cleanedLabel.ifEmpty { opt.label }
                        tapPoints[letter] = opt.tapRect.centerX().toFloat() to opt.tapRect.centerY().toFloat()
                    }

                    val questionText = promptLines.joinToString("\n").trim()
                    if (questionText.isNotEmpty() || optionsMap.size >= 2) {
                        val formattedOpts = optionsMap.entries.map { "${it.key}. ${it.value}" }
                        val formatted = buildString {
                            if (questionText.isNotEmpty()) {
                                append(questionText)
                                append("\n\n")
                            }
                            append(formattedOpts.joinToString("\n"))
                        }.trim()

                        return ExtractedQuestion(
                            detectedType = "Pilihan Ganda",
                            questionParagraphs = if (questionText.isNotEmpty()) listOf(questionText) else emptyList(),
                            optionsMap = optionsMap,
                            question = questionText,
                            options = formattedOpts,
                            formattedText = formatted,
                            rawText = formatted,
                            optionTapPoints = tapPoints,
                            hasBottomOptionComplete = targetGroup.last().groupRect.bottom < (screenHeight * 0.85).toInt()
                        )
                    }
                }
            }
        }

        val isBrowserOrWebForm = pkg.contains("chrome", true) ||
            pkg.contains("browser", true) ||
            pkg.contains("brave", true) ||
            pkg.contains("edge", true) ||
            pkg.contains("firefox", true)

        if (isBrowserOrWebForm && editNodes.isNotEmpty() && rawRadioNodes.isEmpty()) {
            val sortedEdits = editNodes.sortedBy { it.second.top }
            val targetPair = sortedEdits.firstOrNull { (node, _) ->
                val cur = (node.text?.toString() ?: "").trim()
                cur.isEmpty() || placeholderInputRegex.matches(cur)
            } ?: sortedEdits.first()

            val targetIdx = sortedEdits.indexOf(targetPair)
            val upperBound = if (targetIdx > 0) sortedEdits[targetIdx - 1].second.bottom + 14 else minTop
            val editRect = targetPair.second

            val promptLines = textItems
                .filter { t -> t.rect.top >= upperBound && t.rect.bottom <= editRect.top + 10 }
                .sortedWith(compareBy<SemTextItem> { it.rect.top }.thenBy { it.rect.left })
                .map { it.text.replace(Regex("""\s*\*\s*$"""), "").trim() }
                .filter { it.isNotEmpty() }
                .distinct()

            val questionText = promptLines.joinToString("\n").trim()
            if (questionText.isNotEmpty()) {
                return ExtractedQuestion(
                    detectedType = "Essay",
                    questionParagraphs = listOf(questionText),
                    optionsMap = emptyMap(),
                    question = questionText,
                    options = emptyList(),
                    formattedText = questionText,
                    rawText = questionText,
                    optionTapPoints = emptyMap(),
                    hasBottomOptionComplete = true
                )
            }
        }

        return null
    }

    fun hasVisibleEssayInputInViewport(screenWidth: Int, screenHeight: Int): Boolean {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return false
        return findBestEditTextNode(root, screenWidth, screenHeight) != null
    }

    fun scrollDownOneStep(
        screenWidth: Int,
        screenHeight: Int,
        onComplete: (Boolean) -> Unit
    ) {
        val x = screenWidth * 0.50f
        val startY = screenHeight * 0.75f
        val endY = screenHeight * 0.33f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 420L))
            .build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(true) }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(false) }
                }
            },
            mainHandler
        )
        if (!dispatched) {
            mainHandler.post { onComplete(false) }
        }
    }

    fun scrollUpOneStep(
        screenWidth: Int,
        screenHeight: Int,
        onComplete: (Boolean) -> Unit
    ) {
        val x = screenWidth * 0.50f
        val startY = screenHeight * 0.30f
        val endY = screenHeight * 0.74f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 420L))
            .build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(true) }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(false) }
                }
            },
            mainHandler
        )
        if (!dispatched) {
            mainHandler.post { onComplete(false) }
        }
    }

    fun dispatchTap(x: Float, y: Float, onComplete: (Boolean) -> Unit) {
        val safeX = x.coerceAtLeast(1f)
        val safeY = y.coerceAtLeast(1f)
        val path = Path().apply {
            moveTo(safeX, safeY)
            lineTo(safeX, safeY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L))
            .build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(true) }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.post { onComplete(false) }
                }
            },
            mainHandler
        )
        if (!dispatched) {
            mainHandler.post { onComplete(false) }
        }
    }

    fun hasContentImageInWindow(screenWidth: Int, screenHeight: Int): Boolean {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return false

        val minTop = (screenHeight * 0.12).toInt()
        val maxBottom = (screenHeight * 0.89).toInt()
        val minImgW = (screenWidth * 0.18).toInt()
        val minImgH = (screenHeight * 0.055).toInt()

        return searchNodeForImage(root, minTop, maxBottom, minImgW, minImgH)
    }

    private fun searchNodeForImage(
        node: AccessibilityNodeInfo,
        minTop: Int,
        maxBottom: Int,
        minW: Int,
        minH: Int
    ): Boolean {
        val cls = node.className?.toString() ?: ""
        if (cls.contains("ImageView", ignoreCase = true) || cls.contains("Image", ignoreCase = true)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top >= minTop &&
                rect.bottom <= maxBottom &&
                rect.width() >= minW &&
                rect.height() >= minH
            ) {
                return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (searchNodeForImage(child, minTop, maxBottom, minW, minH)) {
                return true
            }
        }
        return false
    }

    fun findOptionTapPointInSemantics(
        letter: String,
        optionBody: String?,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Float, Float>? {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return null

        val minTop = (screenHeight * 0.11).toInt()
        val maxBottom = (screenHeight * 0.90).toInt()
        val snippet = optionBody?.trim()?.take(24)?.lowercase() ?: ""
        val candidates = mutableListOf<Pair<Int, Rect>>()

        fun collect(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            val text = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
            if (text.isNotEmpty()) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.centerY() in minTop..maxBottom && rect.width() > 20 && rect.height() > 20) {
                    val lower = text.lowercase()
                    if (snippet.length >= 4 && lower == snippet) {
                        candidates.add(120 to rect)
                    } else if (snippet.length >= 6 && lower.contains(snippet)) {
                        candidates.add(100 to rect)
                    } else if (text.equals(letter, ignoreCase = true) ||
                        text.startsWith("$letter.", ignoreCase = true) ||
                        text.startsWith("$letter\n", ignoreCase = true)
                    ) {
                        candidates.add(70 to rect)
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                collect(child)
            }
        }

        collect(root)
        val best = candidates.maxByOrNull { it.first }?.second ?: return null
        val tapX = best.centerX().toFloat().coerceIn(screenWidth * 0.10f, screenWidth * 0.85f)
        return tapX to best.centerY().toFloat()
    }

    fun autoFillEssayField(
        context: Context,
        answerText: String,
        screenWidth: Int,
        screenHeight: Int,
        silentMode: Boolean = false,
        onResult: (Boolean, String) -> Unit
    ) {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (root == null) {
            if (!silentMode) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote AI Answer", answerText))
            }
            onResult(false, "Window tidak terbaca, jawaban disalin ke clipboard")
            return
        }

        val editNode = findBestEditTextNode(root, screenWidth, screenHeight)
        if (editNode == null) {
            if (!silentMode) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote AI Answer", answerText))
            }
            onResult(false, "Kolom input essay tidak ditemukan")
            return
        }

        val rect = Rect()
        editNode.getBoundsInScreen(rect)

        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                answerText
            )
        }

        // Focus & click first (works across Flutter TextField, Chrome Google Forms input, and Native EditText!)
        editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat()) {
            mainHandler.postDelayed({
                val refreshedRoot = try {
                    rootInActiveWindow
                } catch (_: Exception) {
                    null
                }
                val focusedNode = refreshedRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: (if (refreshedRoot != null) findBestEditTextNode(refreshedRoot, screenWidth, screenHeight) else null)

                var success = false
                if (focusedNode != null) {
                    // Use direct ACTION_SET_TEXT first so silent mode never triggers OS clipboard "Copied" popup.
                    success = focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    if (!success && !silentMode) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote AI Answer", answerText))
                        success = focusedNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }
                }
                if (success) {
                    onResult(true, "Jawaban Essay otomatis diisi!")
                } else {
                    if (!silentMode) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote AI Answer", answerText))
                    }
                    onResult(false, "Kolom difokuskan, gagal mengisi teks otomatis")
                }
            }, 380L)
        }
    }

    private fun findBestEditTextNode(
        root: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        // Ignore Chrome Omnibox / top address bar (< 14% screenHeight)
        val minTop = (screenHeight * 0.14).toInt()
        val maxBottom = (screenHeight * 0.92).toInt()
        val unfilledCandidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val allCandidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()

        fun traverse(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            val cls = node.className?.toString() ?: ""
            val hasSetText = node.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SET_TEXT
            }
            if (node.isEditable ||
                cls.contains("EditText", ignoreCase = true) ||
                hasSetText
            ) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.top >= minTop &&
                    rect.bottom <= maxBottom &&
                    rect.width() > (screenWidth * 0.22).toInt() &&
                    rect.height() > 22
                ) {
                    val existingText = (node.text?.toString() ?: "").trim()
                    val isUnfilled = existingText.isEmpty() || placeholderInputRegex.matches(existingText)
                    // Prefer topmost unfilled field on Google Forms, or largest field on single-question apps
                    if (isUnfilled) {
                        unfilledCandidates.add(rect.top to node)
                    }
                    allCandidates.add((rect.width() * rect.height()) to node)
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                traverse(child)
            }
        }

        traverse(root)
        // Prefer the topmost empty/placeholder input field first!
        unfilledCandidates.minByOrNull { it.first }?.second?.let { return it }
        return allCandidates.maxByOrNull { it.first }?.second
    }
}
