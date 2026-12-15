package com.example.quicknote

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

object AccessibilityOverlayEngine {
    private const val MAX_AUTO_SCROLL_STEPS = 4
    private const val ERROR_SECURE_WINDOW_API33 = 5
    private const val HOLD_OPACITY_MS = 500L
    private const val DOUBLE_TAP_WINDOW_MS = 200L

    private data class OverlayTokens(
        val canvas: Int,
        val well: Int,
        val surface: Int,
        val inkPrimary: Int,
        val inkSecondary: Int,
        val borderStrong: Int,
        val accent: Int,
        val accentText: Int,
        val accentTint: Int,
        val accentOnTint: Int,
        val errorTint: Int,
        val errorInk: Int
    ) {
        companion object {
            fun resolve(context: Context): OverlayTokens {
                val isDark = AiConfigStore.loadThemeMode(context) == "dark"
                return if (isDark) {
                    OverlayTokens(
                        canvas = Color.parseColor("#141413"),
                        well = Color.parseColor("#1E1E1C"),
                        surface = Color.parseColor("#252522"),
                        inkPrimary = Color.parseColor("#F5F3EE"),
                        inkSecondary = Color.parseColor("#B8B4AA"),
                        borderStrong = Color.parseColor("#9A958B"),
                        accent = Color.parseColor("#2563EB"),
                        accentText = Color.parseColor("#93C5FD"),
                        accentTint = Color.parseColor("#172554"),
                        accentOnTint = Color.parseColor("#DBEAFE"),
                        errorTint = Color.parseColor("#2D1618"),
                        errorInk = Color.parseColor("#FCA5A5")
                    )
                } else {
                    OverlayTokens(
                        canvas = Color.parseColor("#FAF8F5"),
                        well = Color.parseColor("#F2EFE9"),
                        surface = Color.parseColor("#FFFFFF"),
                        inkPrimary = Color.parseColor("#18181B"),
                        inkSecondary = Color.parseColor("#52525B"),
                        borderStrong = Color.parseColor("#78716C"),
                        accent = Color.parseColor("#1D4ED8"),
                        accentText = Color.parseColor("#1D4ED8"),
                        accentTint = Color.parseColor("#EFF6FF"),
                        accentOnTint = Color.parseColor("#1E3A8A"),
                        errorTint = Color.parseColor("#FEF2F2"),
                        errorInk = Color.parseColor("#991B1B")
                    )
                }
            }
        }
    }

    @Volatile
    var isOverlayVisible: Boolean = false
        private set

    @Volatile
    var currentMode: String = "auto"
        private set

    @Volatile
    var currentActionMode: String = "ask_ai"
        private set

    var eventListener: ((Map<String, Any?>) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val isPipelineBusy = AtomicBoolean(false)

    private var attachedService: QuickNoteAccessibilityService? = null
    private var windowManager: WindowManager? = null

    private var overlayRoot: LinearLayout? = null
    private var bubbleView: TextView? = null
    private var panelView: LinearLayout? = null
    private var modeChip: TextView? = null
    private var pillCopyMode: TextView? = null
    private var pillAskAiMode: TextView? = null
    private var pillAutoAnswerMode: TextView? = null
    private var statusText: TextView? = null
    private var primaryActionButton: TextView? = null
    private var appendButton: TextView? = null
    private var previewToggleButton: TextView? = null
    private var previewContainer: LinearLayout? = null
    private var aiBannerBox: LinearLayout? = null
    private var aiAnswerTitle: TextView? = null
    private var aiAnswerReason: TextView? = null
    private var aiApplyActionBtn: TextView? = null
    private var previewBadge: TextView? = null
    private var previewBody: TextView? = null
    private var copyPgButton: TextView? = null
    private var copyEssayButton: TextView? = null

    private var overlayParams: WindowManager.LayoutParams? = null
    private var isPanelExpanded = false
    private var isPreviewVisible = false
    private var isOverlayTemporarilyHidden = false
    private var isBubbleTransparent = false

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var lastScreenshotTimeMs = 0L

    private var lastExtracted: ExtractedQuestion? = null
    private var lastAiResult: AiSolveResult? = null
    private var lastFlagSecureBlocked = false
    private var lastStep0TapPoints: Map<String, Pair<Float, Float>> = emptyMap()
    private var lastFinalTapPoints: Map<String, Pair<Float, Float>> = emptyMap()
    private var lastScrollStepsPerformed = 0

    private var recognizer: TextRecognizer? = null

    private fun getOrCreateRecognizer(): TextRecognizer {
        val existing = recognizer
        if (existing != null) return existing
        return TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
            recognizer = it
        }
    }

    fun show(service: QuickNoteAccessibilityService, mode: String? = null) {
        mainHandler.post {
            if (!AiConfigStore.isActivated(service)) {
                hideInternal(emit = true)
                Toast.makeText(
                    service,
                    "QuickNote belum diaktivasi.",
                    Toast.LENGTH_SHORT
                ).show()
                return@post
            }
            if (!mode.isNullOrBlank()) {
                currentMode = mode
            }
            currentActionMode = AiConfigStore.load(service).actionMode

            if (isOverlayVisible && attachedService === service && overlayRoot != null) {
                updateModeUi()
                updateActionModePills()
                emitStateEvent()
                return@post
            }

            hideInternal(emit = false)

            try {
                val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                attachedService = service
                windowManager = wm
                updateScreenMetrics(service, wm)
                createAndAttachOverlayView(service, wm)
                isOverlayVisible = true
                isOverlayTemporarilyHidden = false
                emitStateEvent()
            } catch (t: Throwable) {
                isOverlayVisible = false
                Toast.makeText(
                    service,
                    "Gagal menampilkan lencana QuickNote: ${t.message}",
                    Toast.LENGTH_SHORT
                ).show()
                emitStateEvent()
            }
        }
    }

    fun hide() {
        mainHandler.post {
            hideInternal(emit = true)
        }
    }

    fun refreshTheme(context: Context) {
        mainHandler.post {
            val svc = attachedService ?: return@post
            if (!isOverlayVisible) return@post
            val wasExpanded = isPanelExpanded
            val savedX = overlayParams?.x
            val savedY = overlayParams?.y
            hideInternal(emit = false)
            show(svc, currentMode)
            mainHandler.post {
                if (savedX != null && savedY != null) {
                    overlayParams?.x = savedX
                    overlayParams?.y = savedY
                    val wm = windowManager
                    val root = overlayRoot
                    if (wm != null && root != null && overlayParams != null) {
                        try {
                            wm.updateViewLayout(root, overlayParams)
                        } catch (_: Throwable) {
                        }
                    }
                }
                if (wasExpanded) {
                    togglePanel(svc, true)
                }
            }
        }
    }

    fun onServiceDisconnected() {
        mainHandler.post {
            hideInternal(emit = true)
            try {
                recognizer?.close()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
    }

    fun setExtractionMode(mode: String) {
        mainHandler.post {
            currentMode = mode
            updateModeUi()
            emitStateEvent()
        }
    }

    fun refreshAiConfig(context: Context) {
        mainHandler.post {
            currentActionMode = AiConfigStore.load(context).actionMode
            updateActionModePills()
            emitStateEvent()
        }
    }

    private fun hideInternal(emit: Boolean) {
        isPipelineBusy.set(false)
        val wm = windowManager
        val root = overlayRoot
        if (wm != null && root != null) {
            try {
                wm.removeView(root)
            } catch (_: Throwable) {
            }
        }
        overlayRoot = null
        bubbleView = null
        panelView = null
        modeChip = null
        pillCopyMode = null
        pillAskAiMode = null
        pillAutoAnswerMode = null
        statusText = null
        primaryActionButton = null
        appendButton = null
        previewToggleButton = null
        previewContainer = null
        aiBannerBox = null
        aiAnswerTitle = null
        aiAnswerReason = null
        aiApplyActionBtn = null
        previewBadge = null
        previewBody = null
        copyPgButton = null
        copyEssayButton = null
        overlayParams = null
        windowManager = null
        attachedService = null
        isOverlayVisible = false
        isPanelExpanded = false
        isPreviewVisible = false
        isOverlayTemporarilyHidden = false
        isBubbleTransparent = false
        if (emit) {
            emitStateEvent()
        }
    }

    private fun updateScreenMetrics(context: Context, wm: WindowManager) {
        val bounds = wm.maximumWindowMetrics.bounds
        val metrics = context.resources.displayMetrics
        screenWidth = bounds.width().takeIf { it > 0 } ?: metrics.widthPixels.coerceAtLeast(1)
        screenHeight = bounds.height().takeIf { it > 0 } ?: metrics.heightPixels.coerceAtLeast(1)
    }

    private fun setOverlayHiddenForCapture(hidden: Boolean) {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        val wm = windowManager ?: return
        isOverlayTemporarilyHidden = hidden
        if (hidden) {
            params.alpha = 0f
            root.visibility = View.GONE
        } else {
            params.alpha = 1f
            root.visibility = View.VISIBLE
            bubbleView?.alpha = if (isBubbleTransparent) 0f else 1f
        }
        try {
            wm.updateViewLayout(root, params)
        } catch (_: Throwable) {
        }
    }

    private fun captureCleanScreenshot(
        service: QuickNoteAccessibilityService,
        retriedCooldown: Boolean = false,
        onCaptured: (bitmap: Bitmap?, blockedByFlagSecure: Boolean) -> Unit
    ) {
        val wasVisible = !isOverlayTemporarilyHidden
        if (wasVisible) {
            setOverlayHiddenForCapture(hidden = true)
        }

        // Android 11-13 enforces a 1000ms minimum interval between Accessibility screenshots.
        val minIntervalMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            380L
        } else {
            1060L
        }
        val elapsed = SystemClock.elapsedRealtime() - lastScreenshotTimeMs
        val cooldownWait = (minIntervalMs - elapsed).coerceAtLeast(0L)
        val hideWait = if (wasVisible) 150L else 40L
        val totalWait = max(hideWait, cooldownWait)

        mainHandler.postDelayed({
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            lastScreenshotTimeMs = SystemClock.elapsedRealtime()
                            val hwBuffer = screenshot.hardwareBuffer
                            val swBitmap = try {
                                val hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                val copy = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBmp?.recycle()
                                copy
                            } catch (_: Throwable) {
                                null
                            } finally {
                                try {
                                    hwBuffer.close()
                                } catch (_: Throwable) {
                                }
                            }

                            if (swBitmap != null && QuestionExtractor.isFrameBlockedByFlagSecure(swBitmap)) {
                                swBitmap.recycle()
                                onCaptured(null, true)
                            } else {
                                onCaptured(swBitmap, false)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            lastScreenshotTimeMs = SystemClock.elapsedRealtime()
                            if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT &&
                                !retriedCooldown
                            ) {
                                mainHandler.postDelayed({
                                    captureCleanScreenshot(service, retriedCooldown = true, onCaptured = onCaptured)
                                }, 550L)
                                return
                            }
                            val isSecureBlocked = errorCode == ERROR_SECURE_WINDOW_API33 ||
                                errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW
                            onCaptured(null, isSecureBlocked)
                        }
                    }
                )
            } catch (_: Throwable) {
                onCaptured(null, false)
            }
        }, totalWait)
    }

    private fun startExecutionPipeline(
        manualAppend: Boolean,
        forcedActionMode: String? = null,
        silentMode: Boolean = false
    ) {
        val service = attachedService ?: QuickNoteAccessibilityService.instance ?: return
        if (!AiConfigStore.isActivated(service)) {
            hide()
            return
        }
        val wm = windowManager ?: return
        updateScreenMetrics(service, wm)

        if (manualAppend && lastExtracted == null) {
            startExecutionPipeline(
                manualAppend = false,
                forcedActionMode = forcedActionMode,
                silentMode = silentMode
            )
            return
        }

        if (!isPipelineBusy.compareAndSet(false, true)) {
            return
        }

        val tokens = OverlayTokens.resolve(service)
        val aiConfig = AiConfigStore.load(service)
        val effectiveActionMode = forcedActionMode ?: currentActionMode
        var accumulated: ExtractedQuestion? = if (manualAppend) lastExtracted else null
        var prevBitmap: Bitmap? = null
        var prevRawText = ""
        var hasDiagramDetected = false
        val frameJpegs = mutableListOf<String>()
        var step0Points: Map<String, Pair<Float, Float>> = emptyMap()
        var latestPoints: Map<String, Pair<Float, Float>> = emptyMap()
        var scrollsDone = 0

        fun cleanupAndFinishPipeline(
            blocked: Boolean,
            finalExtraction: ExtractedQuestion?
        ) {
            prevBitmap?.recycle()
            prevBitmap = null

            if (blocked) {
                setOverlayHiddenForCapture(hidden = false)
                isPipelineBusy.set(false)
                lastFlagSecureBlocked = true
                lastExtracted = null
                lastAiResult = null
                aiBannerBox?.visibility = View.GONE
                updateAppendButtonState(service)
                updateStatus(service, "Terkunci FLAG_SECURE", isError = true)
                showPreviewResult(
                    badgeText = "Layar Terkunci FLAG_SECURE",
                    badgeBg = tokens.errorTint,
                    badgeFg = tokens.errorInk,
                    bodyText = "Aplikasi tujuan memblokir tangkapan layar menggunakan proteksi FLAG_SECURE.",
                    hasOptions = false,
                    context = service
                )
                persistAndEmitRecord(
                    context = service,
                    detectedType = "Terblokir",
                    question = "",
                    options = emptyList(),
                    formattedText = "",
                    rawText = "",
                    flagSecureBlocked = true,
                    copied = false,
                    aiAnswer = "",
                    autoActionStatus = "Terkunci FLAG_SECURE"
                )
                if (!silentMode) {
                    Toast.makeText(service, "QuickNote: Layar terkunci FLAG_SECURE", Toast.LENGTH_SHORT).show()
                }
                return
            }

            val result = finalExtraction
            if (result == null || (result.formattedText.isBlank() && !hasDiagramDetected)) {
                setOverlayHiddenForCapture(hidden = false)
                isPipelineBusy.set(false)
                updateStatus(service, "Teks tidak ditemukan di layar", isError = true)
                showPreviewResult(
                    badgeText = "Teks Kosong",
                    badgeBg = tokens.errorTint,
                    badgeFg = tokens.errorInk,
                    bodyText = "Pemindai tidak menemukan teks soal pada area layar yang terbuka.",
                    hasOptions = false,
                    context = service,
                    suppressPanelExpand = silentMode
                )
                return
            }

            lastFlagSecureBlocked = false
            lastExtracted = result
            lastStep0TapPoints = step0Points
            lastFinalTapPoints = latestPoints
            lastScrollStepsPerformed = scrollsDone

            if (!silentMode && result.formattedText.isNotBlank()) {
                copyToClipboard(service, result.formattedText)
            }

            if (effectiveActionMode == "copy") {
                setOverlayHiddenForCapture(hidden = false)
                isPipelineBusy.set(false)
                updateAppendButtonState(service)
                aiBannerBox?.visibility = View.GONE

                val scrollTag = if (scrollsDone > 0) " (${scrollsDone + 1} hal)" else ""
                val label = if (result.options.isNotEmpty() && !currentMode.equals("essay", true)) {
                    "PG disalin (${result.options.size} opsi)$scrollTag"
                } else {
                    "Pertanyaan disalin$scrollTag"
                }
                updateStatus(service, label, isError = false)
                showPreviewResult(
                    badgeText = "${result.detectedType}$scrollTag · Disalin",
                    badgeBg = tokens.accentTint,
                    badgeFg = tokens.accentOnTint,
                    bodyText = result.formattedText,
                    hasOptions = result.options.isNotEmpty(),
                    context = service
                )
                persistAndEmitRecord(
                    context = service,
                    detectedType = result.detectedType,
                    question = result.question,
                    options = result.options,
                    formattedText = result.formattedText,
                    rawText = result.rawText,
                    flagSecureBlocked = false,
                    copied = true,
                    aiAnswer = "",
                    autoActionStatus = "Disalin$scrollTag"
                )
                if (!silentMode) {
                    Toast.makeText(service, "QuickNote: $label", Toast.LENGTH_SHORT).show()
                }
                return
            }

            setOverlayHiddenForCapture(hidden = false)
            updateAppendButtonState(service)
            val aiStatusLabel = if (hasDiagramDetected && aiConfig.visionRouting != "text_only") {
                "Memeriksa teks beserta gambar soal..."
            } else {
                "Meminta jawaban model (${aiConfig.textModel.substringAfterLast('/')})..."
            }
            updateStatus(service, aiStatusLabel, isError = false)

            networkExecutor.execute {
                val aiRes = AiSolverClient.solveQuestion(
                    config = aiConfig,
                    extracted = result,
                    requestedMode = currentMode,
                    hasVisualDiagram = hasDiagramDetected,
                    frameBase64Jpegs = frameJpegs
                )
                mainHandler.post {
                    handleAiResultReady(
                        service = service,
                        extracted = result,
                        aiResult = aiRes,
                        scrollsDone = scrollsDone,
                        effectiveActionMode = effectiveActionMode,
                        silentMode = silentMode
                    )
                }
            }
        }

        fun runStep(stepIndex: Int) {
            captureCleanScreenshot(service) { bitmap, secureBlocked ->
                if (secureBlocked && stepIndex == 0) {
                    cleanupAndFinishPipeline(blocked = true, finalExtraction = null)
                    return@captureCleanScreenshot
                }
                if (bitmap == null) {
                    cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                    return@captureCleanScreenshot
                }

                val prevBmp = prevBitmap
                if (stepIndex > 0 && prevBmp != null && QuestionExtractor.areFramesVirtuallySame(prevBmp, bitmap)) {
                    bitmap.recycle()
                    cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                    return@captureCleanScreenshot
                }

                val imgW = bitmap.width
                val imgH = bitmap.height
                val canAutoInteract = service.canInteractWithCurrentApp()
                val semanticsImage = service.hasContentImageInWindow(imgW, imgH)
                val structuredForm = if (stepIndex == 0 && !manualAppend) {
                    service.extractStructuredFormQuestion(imgW, imgH, currentMode)
                } else {
                    null
                }
                val visibleEssayInput = service.hasVisibleEssayInputInViewport(imgW, imgH)

                try {
                    val inputImage = InputImage.fromBitmap(bitmap, 0)
                    getOrCreateRecognizer().process(inputImage)
                        .addOnSuccessListener { visionText ->
                            val ocrExt = QuestionExtractor.extractFromVisionText(
                                visionText = visionText,
                                screenWidth = imgW,
                                screenHeight = imgH,
                                requestedMode = currentMode
                            )
                            val frameExt = structuredForm ?: ocrExt

                            val frameHasDiagram = semanticsImage ||
                                QuestionExtractor.hasVisualDiagramOrImage(
                                    bitmap = bitmap,
                                    visionText = visionText,
                                    extractedText = frameExt.formattedText
                                )
                            if (frameHasDiagram) {
                                hasDiagramDetected = true
                            }

                            if (effectiveActionMode != "copy" &&
                                aiConfig.visionRouting != "text_only" &&
                                frameJpegs.size < 3
                            ) {
                                frameJpegs.add(AiSolverClient.encodeFrameToBase64Jpeg(bitmap))
                            }

                            prevBitmap?.recycle()
                            prevBitmap = bitmap

                            if (stepIndex == 0) {
                                step0Points = frameExt.optionTapPoints
                            }
                            if (frameExt.optionTapPoints.isNotEmpty()) {
                                latestPoints = frameExt.optionTapPoints
                            }

                            val noNewText = stepIndex > 0 &&
                                frameExt.rawText.trim() == prevRawText.trim() &&
                                !frameHasDiagram
                            prevRawText = frameExt.rawText

                            if (!noNewText) {
                                accumulated = if (accumulated == null) {
                                    frameExt
                                } else {
                                    QuestionExtractor.mergeExtractions(accumulated!!, frameExt, currentMode)
                                }
                            }

                            val accNow = accumulated
                            val allFiveComplete = accNow != null &&
                                accNow.optionsMap.size >= 5 &&
                                frameExt.hasBottomOptionComplete
                            val structuredFormComplete = structuredForm != null &&
                                structuredForm.hasBottomOptionComplete
                            val essayReadyOnScreen = accNow != null &&
                                accNow.optionsMap.isEmpty() &&
                                visibleEssayInput &&
                                accNow.question.isNotBlank()

                            val shouldScrollMore = !manualAppend &&
                                canAutoInteract &&
                                !noNewText &&
                                !allFiveComplete &&
                                !structuredFormComplete &&
                                !essayReadyOnScreen &&
                                stepIndex < MAX_AUTO_SCROLL_STEPS

                            if (shouldScrollMore) {
                                service.scrollDownOneStep(imgW, imgH) { scrolledOk ->
                                    if (scrolledOk) {
                                        scrollsDone++
                                        mainHandler.postDelayed({ runStep(stepIndex + 1) }, 420L)
                                    } else {
                                        cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                                    }
                                }
                            } else {
                                cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                            }
                        }
                        .addOnFailureListener {
                            bitmap.recycle()
                            cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                        }
                } catch (t: Throwable) {
                    bitmap.recycle()
                    updateStatus(service, "Galat OCR: ${t.message ?: "gagal"}", isError = true)
                    cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                }
            }
        }

        runStep(0)
    }

    private fun handleAiResultReady(
        service: QuickNoteAccessibilityService,
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        scrollsDone: Int,
        effectiveActionMode: String,
        silentMode: Boolean
    ) {
        lastAiResult = aiResult
        val tokens = OverlayTokens.resolve(service)
        val scrollTag = if (scrollsDone > 0) " (${scrollsDone + 1} hal)" else ""

        if (!aiResult.success) {
            isPipelineBusy.set(false)
            updateStatus(service, "Permintaan gagal: ${aiResult.errorMessage}", isError = true)
            showAiBanner(
                context = service,
                title = "Gagal Meminta Jawaban",
                reason = aiResult.errorMessage,
                isError = true,
                actionLabel = null,
                onAction = null
            )
            showPreviewResult(
                badgeText = if (silentMode) extracted.detectedType else "${extracted.detectedType}$scrollTag · Disalin",
                badgeBg = tokens.accentTint,
                badgeFg = tokens.accentOnTint,
                bodyText = extracted.formattedText,
                hasOptions = extracted.options.isNotEmpty(),
                context = service,
                suppressPanelExpand = silentMode
            )
            return
        }

        val isPgAnswer = aiResult.questionType == "pg" && aiResult.answerOption.isNotEmpty()
        val displayAnswerSummary = if (isPgAnswer) {
            "Jawaban: Opsi ${aiResult.answerOption}"
        } else {
            "Jawaban Uraian Siap"
        }
        val visionTag = if (aiResult.usedVision) " · Gambar" else ""

        showAiBanner(
            context = service,
            title = "$displayAnswerSummary$visionTag",
            reason = if (isPgAnswer) {
                aiResult.explanation.ifBlank { "Opsi ${aiResult.answerOption} dipilih oleh ${aiResult.usedModel}." }
            } else {
                aiResult.essayAnswer
            },
            isError = false,
            actionLabel = if (isPgAnswer) "Pilih ${aiResult.answerOption}" else "Isi Kolom",
            onAction = {
                executeAutoAnswerOnTarget(
                    service = service,
                    extracted = extracted,
                    aiResult = aiResult,
                    fromPipeline = false,
                    silentMode = false
                )
            }
        )

        showPreviewResult(
            badgeText = "${extracted.detectedType}$scrollTag$visionTag",
            badgeBg = tokens.accentTint,
            badgeFg = tokens.accentOnTint,
            bodyText = extracted.formattedText.ifBlank { "[Isi soal diproses langsung dari tangkapan gambar]" },
            hasOptions = extracted.options.isNotEmpty(),
            context = service,
            suppressPanelExpand = silentMode
        )

        if (effectiveActionMode == "auto_answer") {
            executeAutoAnswerOnTarget(
                service = service,
                extracted = extracted,
                aiResult = aiResult,
                fromPipeline = true,
                silentMode = silentMode
            )
        } else {
            isPipelineBusy.set(false)
            if (!isPgAnswer && aiResult.essayAnswer.isNotBlank()) {
                if (!silentMode) {
                    copyToClipboard(service, aiResult.essayAnswer)
                }
                updateStatus(service, "Jawaban uraian siap", isError = false)
            } else {
                updateStatus(service, displayAnswerSummary, isError = false)
            }
            persistAndEmitRecord(
                context = service,
                detectedType = extracted.detectedType,
                question = extracted.question,
                options = extracted.options,
                formattedText = extracted.formattedText,
                rawText = extracted.rawText,
                flagSecureBlocked = false,
                copied = !silentMode,
                aiAnswer = if (isPgAnswer) {
                    "${aiResult.answerOption}: ${aiResult.explanation}"
                } else {
                    aiResult.essayAnswer
                },
                aiReasoning = aiResult.reasoning,
                cachedTokens = aiResult.cachedTokens,
                promptTokens = aiResult.promptTokens,
                autoActionStatus = "Tanya AI selesai"
            )
        }
    }

    private fun executeAutoAnswerOnTarget(
        service: QuickNoteAccessibilityService,
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        fromPipeline: Boolean,
        silentMode: Boolean = false
    ) {
        setOverlayHiddenForCapture(hidden = true)
        mainHandler.postDelayed({
            if (!service.canInteractWithCurrentApp()) {
                setOverlayHiddenForCapture(hidden = false)
                if (fromPipeline) {
                    isPipelineBusy.set(false)
                    val isPgAns = aiResult.questionType == "pg" && aiResult.answerOption.isNotEmpty()
                    persistAndEmitRecord(
                        context = service,
                        detectedType = extracted.detectedType,
                        question = extracted.question,
                        options = extracted.options,
                        formattedText = extracted.formattedText,
                        rawText = extracted.rawText,
                        flagSecureBlocked = false,
                        copied = !silentMode,
                        aiAnswer = if (isPgAns) {
                            "${aiResult.answerOption}: ${aiResult.explanation}"
                        } else {
                            aiResult.essayAnswer
                        },
                        aiReasoning = aiResult.reasoning,
                        cachedTokens = aiResult.cachedTokens,
                        promptTokens = aiResult.promptTokens,
                        autoActionStatus = "Jawaban siap (ketuk manual)"
                    )
                }
                updateStatus(service, "Buka halaman soal terlebih dahulu", isError = true)
                return@postDelayed
            }
            executeAutoAnswerAfterOverlayHidden(
                service = service,
                extracted = extracted,
                aiResult = aiResult,
                fromPipeline = fromPipeline,
                silentMode = silentMode
            )
        }, 120L)
    }

    private fun executeAutoAnswerAfterOverlayHidden(
        service: QuickNoteAccessibilityService,
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        fromPipeline: Boolean,
        silentMode: Boolean = false
    ) {
        val isPgAnswer = aiResult.questionType == "pg" && aiResult.answerOption.isNotEmpty()
        if (isPgAnswer) {
            val letter = aiResult.answerOption
            val optBody = extracted.optionsMap[letter]

            val directPoint = lastFinalTapPoints[letter]
                ?: service.findOptionTapPointInSemantics(letter, optBody, screenWidth, screenHeight)

            if (directPoint != null) {
                service.dispatchTap(directPoint.first, directPoint.second) { ok ->
                    mainHandler.postDelayed({
                        setOverlayHiddenForCapture(hidden = false)
                        if (fromPipeline) isPipelineBusy.set(false)
                        val msg = if (ok) "Opsi $letter dipilih otomatis" else "Gagal mengetuk opsi $letter"
                        updateStatus(service, msg, isError = !ok)
                        if (!silentMode) {
                            Toast.makeText(service, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                        }
                        persistAndEmitRecord(
                            context = service,
                            detectedType = extracted.detectedType,
                            question = extracted.question,
                            options = extracted.options,
                            formattedText = extracted.formattedText,
                            rawText = extracted.rawText,
                            flagSecureBlocked = false,
                            copied = !silentMode,
                            aiAnswer = "$letter: ${aiResult.explanation}",
                            aiReasoning = aiResult.reasoning,
                            cachedTokens = aiResult.cachedTokens,
                            promptTokens = aiResult.promptTokens,
                            autoActionStatus = msg
                        )
                    }, 90L)
                }
                return
            }

            if (lastScrollStepsPerformed > 0) {
                updateStatus(service, "Menggulir balik ke opsi $letter...", isError = false)

                fun scrollBackStep(remaining: Int) {
                    if (remaining <= 0) {
                        captureCleanScreenshot(service) { bmp, _ ->
                            if (bmp != null) {
                                try {
                                    val input = InputImage.fromBitmap(bmp, 0)
                                    getOrCreateRecognizer().process(input)
                                        .addOnSuccessListener { vt ->
                                            val topExt = QuestionExtractor.extractFromVisionText(
                                                vt,
                                                bmp.width,
                                                bmp.height,
                                                currentMode
                                            )
                                            bmp.recycle()
                                            val pt = topExt.optionTapPoints[letter]
                                                ?: service.findOptionTapPointInSemantics(
                                                    letter,
                                                    optBody,
                                                    screenWidth,
                                                    screenHeight
                                                )
                                                ?: lastStep0TapPoints[letter]

                                            if (pt != null) {
                                                service.dispatchTap(pt.first, pt.second) { ok ->
                                                    setOverlayHiddenForCapture(hidden = false)
                                                    if (fromPipeline) isPipelineBusy.set(false)
                                                    lastScrollStepsPerformed = 0
                                                    lastFinalTapPoints = topExt.optionTapPoints
                                                    val msg = if (ok) "Opsi $letter dipilih otomatis" else "Gagal mengetuk opsi $letter"
                                                    updateStatus(service, msg, isError = !ok)
                                                    if (!silentMode) {
                                                        Toast.makeText(service, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                                                    }
                                                    persistAndEmitRecord(
                                                        context = service,
                                                        detectedType = extracted.detectedType,
                                                        question = extracted.question,
                                                        options = extracted.options,
                                                        formattedText = extracted.formattedText,
                                                        rawText = extracted.rawText,
                                                        flagSecureBlocked = false,
                                                        copied = !silentMode,
                                                        aiAnswer = "$letter: ${aiResult.explanation}",
                                                        aiReasoning = aiResult.reasoning,
                                                        cachedTokens = aiResult.cachedTokens,
                                                        promptTokens = aiResult.promptTokens,
                                                        autoActionStatus = msg
                                                    )
                                                }
                                            } else {
                                                setOverlayHiddenForCapture(hidden = false)
                                                if (fromPipeline) {
                                                    isPipelineBusy.set(false)
                                                    persistAndEmitRecord(
                                                        context = service,
                                                        detectedType = extracted.detectedType,
                                                        question = extracted.question,
                                                        options = extracted.options,
                                                        formattedText = extracted.formattedText,
                                                        rawText = extracted.rawText,
                                                        flagSecureBlocked = false,
                                                        copied = !silentMode,
                                                        aiAnswer = "$letter: ${aiResult.explanation}",
                                                        aiReasoning = aiResult.reasoning,
                                                        cachedTokens = aiResult.cachedTokens,
                                                        promptTokens = aiResult.promptTokens,
                                                        autoActionStatus = "Jawaban: $letter (ketuk manual)"
                                                    )
                                                }
                                                updateStatus(service, "Jawaban: $letter (ketuk manual)", isError = true)
                                            }
                                        }
                                        .addOnFailureListener {
                                            bmp.recycle()
                                            setOverlayHiddenForCapture(hidden = false)
                                            if (fromPipeline) isPipelineBusy.set(false)
                                        }
                                } catch (_: Throwable) {
                                    bmp.recycle()
                                    setOverlayHiddenForCapture(hidden = false)
                                    if (fromPipeline) isPipelineBusy.set(false)
                                }
                            } else {
                                setOverlayHiddenForCapture(hidden = false)
                                if (fromPipeline) isPipelineBusy.set(false)
                            }
                        }
                        return
                    }

                    service.scrollUpOneStep(screenWidth, screenHeight) {
                        mainHandler.postDelayed({ scrollBackStep(remaining - 1) }, 400L)
                    }
                }

                scrollBackStep(lastScrollStepsPerformed)
                return
            }

            setOverlayHiddenForCapture(hidden = false)
            if (fromPipeline) {
                isPipelineBusy.set(false)
                persistAndEmitRecord(
                    context = service,
                    detectedType = extracted.detectedType,
                    question = extracted.question,
                    options = extracted.options,
                    formattedText = extracted.formattedText,
                    rawText = extracted.rawText,
                    flagSecureBlocked = false,
                    copied = !silentMode,
                    aiAnswer = "$letter: ${aiResult.explanation}",
                    aiReasoning = aiResult.reasoning,
                    cachedTokens = aiResult.cachedTokens,
                    promptTokens = aiResult.promptTokens,
                    autoActionStatus = "Jawaban: $letter (ketuk manual)"
                )
            }
            updateStatus(service, "Jawaban: $letter (ketuk manual opsi $letter)", isError = false)
        } else {
            val answer = aiResult.essayAnswer.trim()
            if (answer.isEmpty()) {
                setOverlayHiddenForCapture(hidden = false)
                if (fromPipeline) isPipelineBusy.set(false)
                updateStatus(service, "Jawaban uraian kosong", isError = true)
                return
            }
            service.autoFillEssayField(
                context = service,
                answerText = answer,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                silentMode = silentMode
            ) { ok, msg ->
                setOverlayHiddenForCapture(hidden = false)
                if (fromPipeline) isPipelineBusy.set(false)
                updateStatus(service, msg, isError = !ok)
                if (!silentMode) {
                    Toast.makeText(service, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                }
                persistAndEmitRecord(
                    context = service,
                    detectedType = "Essay",
                    question = extracted.question,
                    options = emptyList(),
                    formattedText = extracted.formattedText,
                    rawText = extracted.rawText,
                    flagSecureBlocked = false,
                    copied = !silentMode,
                    aiAnswer = answer,
                    aiReasoning = aiResult.reasoning,
                    cachedTokens = aiResult.cachedTokens,
                    promptTokens = aiResult.promptTokens,
                    autoActionStatus = msg
                )
            }
        }
    }

    private fun copyToClipboard(context: Context, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote", text))
    }

    private fun persistAndEmitRecord(
        context: Context,
        detectedType: String,
        question: String,
        options: List<String>,
        formattedText: String,
        rawText: String,
        flagSecureBlocked: Boolean,
        copied: Boolean,
        aiAnswer: String,
        autoActionStatus: String,
        aiReasoning: String = "",
        cachedTokens: Int = 0,
        promptTokens: Int = 0
    ) {
        val now = System.currentTimeMillis()
        val json = JSONObject().apply {
            put("id", now.toString())
            put("timestamp", now)
            put("requestedMode", currentMode)
            put("detectedType", detectedType)
            put("question", question)
            put("options", JSONArray(options))
            put("formattedText", formattedText)
            put("rawText", rawText)
            put("flagSecureBlocked", flagSecureBlocked)
            put("copied", copied)
            put("aiAnswer", aiAnswer)
            put("aiReasoning", aiReasoning)
            put("cachedTokens", cachedTokens)
            put("promptTokens", promptTokens)
            put("autoActionStatus", autoActionStatus)
        }
        CaptureHistoryStore.saveRecord(context, json)

        eventListener?.invoke(
            mapOf(
                "type" to "capture_result",
                "record" to json.toString(),
                "isRunning" to isOverlayVisible,
                "hasMediaProjection" to true,
                "mode" to currentMode,
                "actionMode" to currentActionMode,
                "sessionCache" to AiSessionCache.getStatusMap()
            )
        )
    }

    private fun emitStateEvent() {
        eventListener?.invoke(
            mapOf(
                "type" to "state",
                "isRunning" to isOverlayVisible,
                "hasMediaProjection" to true,
                "mode" to currentMode,
                "actionMode" to currentActionMode
            )
        )
    }

    private fun createAndAttachOverlayView(
        service: QuickNoteAccessibilityService,
        wm: WindowManager
    ) {
        val t = OverlayTokens.resolve(service)
        fun dp(v: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            service.resources.displayMetrics
        ).toInt()

        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }

        // Bookmark-shaped 48dp square tab matching DESIGN.md (6dp/10dp radius scale, serif monogram).
        val bubble = TextView(service).apply {
            text = "QN"
            contentDescription = "Buka panel QuickNote"
            textSize = 14f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = if (isBubbleTransparent) 0f else 1f
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(t.accent)
                setStroke(dp(2), t.canvas)
            }
            elevation = dp(6).toFloat()
        }
        val bubbleSize = dp(48)
        root.addView(bubble, LinearLayout.LayoutParams(bubbleSize, bubbleSize))

        // Shadow (6dp) separates floating sheet from underlying third-party window.
        val panel = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(t.canvas)
                setStroke(dp(1), t.borderStrong)
            }
            elevation = dp(6).toFloat()
        }

        val topRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(service).apply {
            text = "QuickNote"
            textSize = 15f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(t.inkPrimary)
        }
        topRow.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val modeChipView = TextView(service).apply {
            text = modeLabel(currentMode)
            contentDescription = "Ubah mode deteksi soal"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkPrimary)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            minimumWidth = dp(52)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.well)
                setStroke(dp(1), t.borderStrong)
            }
            setOnClickListener {
                currentMode = when (currentMode) {
                    "auto" -> "pg"
                    "pg" -> "essay"
                    else -> "auto"
                }
                updateModeUi()
                lastExtracted?.let { prev ->
                    val reformatted = QuestionExtractor.reformatForMode(prev, currentMode)
                    lastExtracted = reformatted
                    if (reformatted.formattedText.isNotBlank()) {
                        copyToClipboard(service, reformatted.formattedText)
                        previewBody?.text = reformatted.formattedText
                    }
                }
                emitStateEvent()
            }
        }
        topRow.addView(modeChipView)

        val stopHeaderBtn = TextView(service).apply {
            text = "Sembunyi"
            contentDescription = "Sembunyikan lencana QuickNote"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.errorInk)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.errorTint)
                setStroke(dp(1), t.errorInk)
            }
            setOnClickListener { hide() }
        }
        topRow.addView(
            stopHeaderBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        )

        val collapseBtn = TextView(service).apply {
            text = "×"
            contentDescription = "Lipat panel ke lencana QN"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkPrimary)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            minimumWidth = dp(44)
            setOnClickListener { togglePanel(service, false) }
        }
        topRow.addView(
            collapseBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        )
        panel.addView(topRow)

        val modeRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.well)
                setStroke(dp(1), t.borderStrong)
            }
        }
        val modeRowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }

        fun buildActionPill(label: String, modeValue: String): TextView {
            return TextView(service).apply {
                text = label
                contentDescription = label
                textSize = 11.5f
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener {
                    currentActionMode = modeValue
                    AiConfigStore.saveActionMode(service, modeValue)
                    updateActionModePills()
                    emitStateEvent()
                }
            }
        }

        val copyPill = buildActionPill("Salin", "copy")
        val askAiPill = buildActionPill("Tanya AI", "ask_ai")
        val autoAnsPill = buildActionPill("Isi", "auto_answer")

        modeRow.addView(copyPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(askAiPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(autoAnsPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(modeRow, modeRowLp)

        val statusView = TextView(service).apply {
            text = "Siap membaca halaman aktif"
            textSize = 12f
            setTextColor(t.inkSecondary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, dp(8))
        }
        panel.addView(statusView)

        val actionRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val primaryBtn = TextView(service).apply {
            text = primaryActionLabel(currentActionMode)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(46)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.accent)
            }
            setOnClickListener { startExecutionPipeline(manualAppend = false) }
        }
        actionRow.addView(
            primaryBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val appendBtn = TextView(service).apply {
            text = "+ Gabung"
            contentDescription = "Gabung tangkapan layar berikutnya"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkSecondary)
            gravity = Gravity.CENTER
            isEnabled = false
            minHeight = dp(46)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.well)
                setStroke(dp(1), t.borderStrong)
            }
            setOnClickListener { startExecutionPipeline(manualAppend = true) }
        }
        actionRow.addView(
            appendBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        )

        val previewBtn = TextView(service).apply {
            text = "Teks"
            contentDescription = "Tampilkan hasil tangkapan teks"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkPrimary)
            gravity = Gravity.CENTER
            minHeight = dp(46)
            minimumWidth = dp(48)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.surface)
                setStroke(dp(1), t.borderStrong)
            }
            setOnClickListener {
                isPreviewVisible = !isPreviewVisible
                previewContainer?.visibility = if (isPreviewVisible) View.VISIBLE else View.GONE
            }
        }
        actionRow.addView(
            previewBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        )
        panel.addView(actionRow)

        val aiBox = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.accentTint)
                setStroke(dp(1), t.accentText)
            }
        }
        val aiBoxLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        val aiHeaderRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val aiTitleView = TextView(service).apply {
            text = "Jawaban"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.accentOnTint)
        }
        aiHeaderRow.addView(
            aiTitleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val aiApplyBtn = TextView(service).apply {
            text = "Terapkan"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.accent)
            }
            visibility = View.GONE
        }
        aiHeaderRow.addView(aiApplyBtn)
        aiBox.addView(aiHeaderRow)

        val aiReasonView = TextView(service).apply {
            text = ""
            textSize = 11.5f
            setLineSpacing(0f, 1.2f)
            setTextColor(t.accentOnTint)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        aiBox.addView(aiReasonView)
        panel.addView(aiBox, aiBoxLp)

        val previewBox = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(t.surface)
                setStroke(dp(1), t.borderStrong)
            }
        }
        val previewBoxLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        val badgeView = TextView(service).apply {
            text = "Belum ada tangkapan"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.accentOnTint)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.accentTint)
            }
        }
        previewBox.addView(
            badgeView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val scroll = ScrollView(service).apply {
            isVerticalScrollBarEnabled = true
        }
        val bodyTextView = TextView(service).apply {
            text = "Ketuk tombol utama untuk membaca isi halaman secara utuh."
            textSize = 12f
            setLineSpacing(0f, 1.22f)
            setTextColor(t.inkPrimary)
            setPadding(0, dp(6), 0, dp(6))
        }
        scroll.addView(bodyTextView)
        previewBox.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(136))
        )

        val quickCopyRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val copyPgBtn = TextView(service).apply {
            text = "Salin PG"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkPrimary)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.well)
                setStroke(dp(1), t.borderStrong)
            }
            visibility = View.GONE
            setOnClickListener {
                val item = lastExtracted ?: return@setOnClickListener
                if (item.options.isNotEmpty()) {
                    val text = buildString {
                        if (item.question.isNotEmpty()) {
                            append(item.question)
                            append("\n\n")
                        }
                        append(item.options.joinToString("\n"))
                    }.trim()
                    copyToClipboard(service, text)
                    updateStatus(service, "Pertanyaan & pilihan disalin", isError = false)
                }
            }
        }
        val copyEssayBtn = TextView(service).apply {
            text = "Salin Soal"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(t.inkPrimary)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(t.well)
                setStroke(dp(1), t.borderStrong)
            }
            visibility = View.GONE
            setOnClickListener {
                val item = lastExtracted ?: return@setOnClickListener
                if (item.question.isNotEmpty()) {
                    copyToClipboard(service, item.question)
                    updateStatus(service, "Pertanyaan saja disalin", isError = false)
                }
            }
        }
        quickCopyRow.addView(copyPgBtn)
        quickCopyRow.addView(
            copyEssayBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        )
        previewBox.addView(quickCopyRow)
        panel.addView(previewBox, previewBoxLp)

        val panelLp = LinearLayout.LayoutParams(dp(304), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        }
        root.addView(panel, panelLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(170)
        }

        val touchSlop = dp(8).coerceAtLeast(ViewConfiguration.get(service).scaledTouchSlop)
        bubble.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false
            private var holdTriggered = false
            private var tapWaitActive = false
            private var isSecondTapDown = false
            private var holdRunnable: Runnable? = null
            private var singleTapRunnable: Runnable? = null

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        holdTriggered = false
                        holdRunnable?.let { mainHandler.removeCallbacks(it) }
                        holdRunnable = null

                        if (tapWaitActive) {
                            // Second tap inside 200ms window cancels single-tap open/close delay.
                            tapWaitActive = false
                            singleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                            singleTapRunnable = null
                            isSecondTapDown = true
                        } else {
                            isSecondTapDown = false
                            val pendingHold = Runnable {
                                if (!isDragging) {
                                    holdTriggered = true
                                    tapWaitActive = false
                                    singleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                                    singleTapRunnable = null
                                    isBubbleTransparent = !isBubbleTransparent
                                    bubble.alpha = if (isBubbleTransparent) 0f else 1f
                                    bubble.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                }
                            }
                            holdRunnable = pendingHold
                            mainHandler.postDelayed(pendingHold, HOLD_OPACITY_MS)
                        }
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            isDragging = true
                            holdRunnable?.let { mainHandler.removeCallbacks(it) }
                            holdRunnable = null
                        }
                        if (!holdTriggered) {
                            params.x = (initialX + dx).coerceAtLeast(0)
                            params.y = (initialY + dy).coerceAtLeast(dp(24))
                            try {
                                wm.updateViewLayout(root, params)
                            } catch (_: Throwable) {
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        holdRunnable?.let { mainHandler.removeCallbacks(it) }
                        holdRunnable = null

                        if (holdTriggered) {
                            holdTriggered = false
                            return true
                        }
                        if (isDragging) {
                            isSecondTapDown = false
                            if (!isPanelExpanded) {
                                updateScreenMetrics(service, wm)
                                val centerX = params.x + bubbleSize / 2
                                params.x = if (centerX < screenWidth / 2) {
                                    dp(12)
                                } else {
                                    (screenWidth - bubbleSize - dp(12)).coerceAtLeast(0)
                                }
                                try {
                                    wm.updateViewLayout(root, params)
                                } catch (_: Throwable) {
                                }
                            }
                            return true
                        }
                        if (isSecondTapDown) {
                            isSecondTapDown = false
                            if (isPanelExpanded) {
                                togglePanel(service, false)
                            }
                            startExecutionPipeline(
                                manualAppend = false,
                                forcedActionMode = "auto_answer",
                                silentMode = true
                            )
                            return true
                        }

                        tapWaitActive = true
                        val pendingTap = Runnable {
                            tapWaitActive = false
                            singleTapRunnable = null
                            togglePanel(service, !isPanelExpanded)
                        }
                        singleTapRunnable = pendingTap
                        mainHandler.postDelayed(pendingTap, DOUBLE_TAP_WINDOW_MS)
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        holdRunnable?.let { mainHandler.removeCallbacks(it) }
                        holdRunnable = null
                        singleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                        singleTapRunnable = null
                        tapWaitActive = false
                        isSecondTapDown = false
                        holdTriggered = false
                        return true
                    }
                }
                return false
            }
        })

        overlayRoot = root
        bubbleView = bubble
        panelView = panel
        modeChip = modeChipView
        pillCopyMode = copyPill
        pillAskAiMode = askAiPill
        pillAutoAnswerMode = autoAnsPill
        statusText = statusView
        primaryActionButton = primaryBtn
        appendButton = appendBtn
        previewToggleButton = previewBtn
        previewContainer = previewBox
        aiBannerBox = aiBox
        aiAnswerTitle = aiTitleView
        aiAnswerReason = aiReasonView
        aiApplyActionBtn = aiApplyBtn
        previewBadge = badgeView
        previewBody = bodyTextView
        copyPgButton = copyPgBtn
        copyEssayButton = copyEssayBtn
        overlayParams = params

        updateActionModePills()
        wm.addView(root, params)
    }

    private fun updateActionModePills() {
        val ctx = attachedService ?: return
        val t = OverlayTokens.resolve(ctx)
        fun dp(v: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            ctx.resources.displayMetrics
        ).toInt()

        fun stylePill(pill: TextView?, selected: Boolean) {
            pill ?: return
            if (selected) {
                pill.setTypeface(null, Typeface.BOLD)
                pill.setTextColor(t.inkPrimary)
                pill.background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(t.surface)
                    setStroke(dp(1), t.borderStrong)
                }
            } else {
                pill.setTypeface(null, Typeface.NORMAL)
                pill.setTextColor(t.inkSecondary)
                pill.background = null
            }
        }

        stylePill(pillCopyMode, currentActionMode == "copy")
        stylePill(pillAskAiMode, currentActionMode == "ask_ai")
        stylePill(pillAutoAnswerMode, currentActionMode == "auto_answer")
        primaryActionButton?.text = primaryActionLabel(currentActionMode)
    }

    private fun showAiBanner(
        context: Context,
        title: String,
        reason: String,
        isError: Boolean,
        actionLabel: String?,
        onAction: (() -> Unit)?
    ) {
        val t = OverlayTokens.resolve(context)
        fun dp(v: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            context.resources.displayMetrics
        ).toInt()

        aiBannerBox?.visibility = View.VISIBLE
        aiBannerBox?.background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(if (isError) t.errorTint else t.accentTint)
            setStroke(
                dp(1),
                if (isError) t.errorInk else t.accentText
            )
        }
        aiAnswerTitle?.text = title
        aiAnswerTitle?.setTextColor(if (isError) t.errorInk else t.accentOnTint)
        aiAnswerReason?.text = reason
        aiAnswerReason?.setTextColor(if (isError) t.errorInk else t.accentOnTint)

        if (actionLabel != null && onAction != null && !isError) {
            aiApplyActionBtn?.text = actionLabel
            aiApplyActionBtn?.visibility = View.VISIBLE
            aiApplyActionBtn?.setOnClickListener { onAction() }
        } else {
            aiApplyActionBtn?.visibility = View.GONE
        }
    }

    private fun updateAppendButtonState(context: Context) {
        val btn = appendButton ?: return
        val t = OverlayTokens.resolve(context)
        val dp8 = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            8f,
            context.resources.displayMetrics
        )
        val dp1 = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            1f,
            context.resources.displayMetrics
        ).toInt().coerceAtLeast(1)

        val enabled = lastExtracted != null && !lastFlagSecureBlocked
        btn.isEnabled = enabled
        if (enabled) {
            btn.setTextColor(t.inkPrimary)
            btn.background = GradientDrawable().apply {
                cornerRadius = dp8
                setColor(t.surface)
                setStroke(dp1, t.borderStrong)
            }
        } else {
            btn.setTextColor(t.inkSecondary)
            btn.background = GradientDrawable().apply {
                cornerRadius = dp8
                setColor(t.well)
                setStroke(dp1, t.borderStrong)
            }
        }
    }

    private fun togglePanel(service: QuickNoteAccessibilityService, expand: Boolean) {
        val wm = windowManager ?: return
        isPanelExpanded = expand
        panelView?.visibility = if (expand) View.VISIBLE else View.GONE
        if (expand) {
            updateScreenMetrics(service, wm)
            val params = overlayParams ?: return
            val dp316 = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                316f,
                service.resources.displayMetrics
            ).toInt()
            val dp8 = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                8f,
                service.resources.displayMetrics
            ).toInt()
            val maxX = (screenWidth - dp316).coerceAtLeast(dp8)
            if (params.x > maxX) {
                params.x = maxX
                overlayRoot?.let {
                    try {
                        wm.updateViewLayout(it, params)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun showPreviewResult(
        badgeText: String,
        badgeBg: Int,
        badgeFg: Int,
        bodyText: String,
        hasOptions: Boolean,
        context: Context,
        suppressPanelExpand: Boolean = false
    ) {
        val dp6 = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            6f,
            context.resources.displayMetrics
        )
        previewBadge?.text = badgeText
        previewBadge?.setTextColor(badgeFg)
        previewBadge?.background = GradientDrawable().apply {
            cornerRadius = dp6
            setColor(badgeBg)
        }
        previewBody?.text = bodyText
        copyPgButton?.visibility = if (hasOptions) View.VISIBLE else View.GONE
        copyEssayButton?.visibility = if (!lastFlagSecureBlocked && lastExtracted?.question?.isNotEmpty() == true) {
            View.VISIBLE
        } else {
            View.GONE
        }
        if (!suppressPanelExpand && currentActionMode == "copy") {
            isPreviewVisible = true
            previewContainer?.visibility = View.VISIBLE
        }
    }

    private fun updateModeUi() {
        modeChip?.text = modeLabel(currentMode)
    }

    private fun updateStatus(context: Context, message: String, isError: Boolean) {
        val t = OverlayTokens.resolve(context)
        statusText?.text = message
        statusText?.setTextColor(if (isError) t.errorInk else t.inkSecondary)
    }

    private fun modeLabel(mode: String): String = when (mode.lowercase()) {
        "pg" -> "PG"
        "essay" -> "Uraian"
        else -> "Otomatis"
    }

    private fun primaryActionLabel(actionMode: String): String = when (actionMode.lowercase()) {
        "copy" -> "Pindai & Salin"
        "auto_answer" -> "Pindai & Isi"
        else -> "Pindai & Tanya AI"
    }
}
