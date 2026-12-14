package com.example.quicknote

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class FloatingOverlayService : Service() {
    companion object {
        const val ACTION_START = "com.example.quicknote.action.START"
        const val ACTION_STOP = "com.example.quicknote.action.STOP"
        const val ACTION_SET_MODE = "com.example.quicknote.action.SET_MODE"
        const val ACTION_REFRESH_AI_CONFIG = "com.example.quicknote.action.REFRESH_AI_CONFIG"
        const val ACTION_SET_MEDIA_PROJECTION = "com.example.quicknote.action.SET_MEDIA_PROJECTION"
        const val ACTION_PROJECTION_DENIED = "com.example.quicknote.action.PROJECTION_DENIED"

        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "quicknote_overlay_channel"
        private const val NOTIFICATION_ID = 1042
        private const val MAX_AUTO_SCROLL_STEPS = 4

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var hasMediaProjection: Boolean = false
            private set

        @Volatile
        var currentMode: String = "auto" // "auto" | "pg" | "essay"
            private set

        @Volatile
        var currentActionMode: String = "ask_ai" // "copy" | "ask_ai" | "auto_answer"
            private set

        var eventListener: ((Map<String, Any?>) -> Unit)? = null
    }

    private lateinit var windowManager: WindowManager
    private lateinit var mainHandler: Handler
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null
    private val networkExecutor = Executors.newSingleThreadExecutor()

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

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 1080
    private var captureHeight = 1920
    private var captureDpi = DisplayMetrics.DENSITY_HIGH

    private val isCollectingFrames = AtomicBoolean(false)
    private val isPipelineBusy = AtomicBoolean(false)
    private val frameLock = Any()
    private var latestWindowBitmap: Bitmap? = null
    private var fallbackIdleBitmap: Bitmap? = null
    private var lastFallbackTimeMs: Long = 0L
    private var captureFinishRunnable: Runnable? = null

    private var lastExtracted: ExtractedQuestion? = null
    private var lastAiResult: AiSolveResult? = null
    private var lastFlagSecureBlocked = false
    private var lastStep0TapPoints: Map<String, Pair<Float, Float>> = emptyMap()
    private var lastFinalTapPoints: Map<String, Pair<Float, Float>> = emptyMap()
    private var lastScrollStepsPerformed = 0

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        currentActionMode = AiConfigStore.load(this).actionMode
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        mainHandler = Handler(Looper.getMainLooper())
        imageThread = HandlerThread("QuickNoteCaptureThread").apply { start() }
        imageHandler = Handler(imageThread!!.looper)

        createNotificationChannel()
        startForegroundCompat(useMediaProjection = false)
        if (Settings.canDrawOverlays(this)) {
            createOverlayView()
        }
        emitStateEvent()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_MODE -> {
                val mode = intent.getStringExtra(EXTRA_MODE) ?: "auto"
                currentMode = mode
                updateModeUi()
                emitStateEvent()
            }
            ACTION_REFRESH_AI_CONFIG -> {
                currentActionMode = AiConfigStore.load(this).actionMode
                updateActionModePills()
                emitStateEvent()
            }
            ACTION_SET_MEDIA_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val captureAfter = intent.getBooleanExtra(
                    ScreenCapturePermissionActivity.EXTRA_CAPTURE_AFTER_GRANT,
                    false
                )
                val appendAfter = intent.getBooleanExtra(
                    ScreenCapturePermissionActivity.EXTRA_APPEND_AFTER_GRANT,
                    false
                )
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    setupMediaProjection(resultCode, resultData)
                    if (captureAfter) {
                        mainHandler.postDelayed(
                            { startExecutionPipeline(manualAppend = appendAfter) },
                            300L
                        )
                    }
                }
            }
            ACTION_PROJECTION_DENIED -> {
                updateStatus("Izin screen capture ditolak", isError = true)
                emitStateEvent()
            }
            else -> {
                if (overlayRoot == null && Settings.canDrawOverlays(this)) {
                    createOverlayView()
                }
                val mode = intent?.getStringExtra(EXTRA_MODE)
                if (!mode.isNullOrBlank()) {
                    currentMode = mode
                }
                currentActionMode = AiConfigStore.load(this).actionMode
                updateModeUi()
                updateActionModePills()
                emitStateEvent()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        captureFinishRunnable?.let { mainHandler.removeCallbacks(it) }
        synchronized(frameLock) {
            latestWindowBitmap?.recycle()
            latestWindowBitmap = null
            fallbackIdleBitmap?.recycle()
            fallbackIdleBitmap = null
        }
        releaseProjectionResources()
        overlayRoot?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayRoot = null
        imageThread?.quitSafely()
        imageThread = null
        imageHandler = null
        networkExecutor.shutdownNow()
        try {
            textRecognizer.close()
        } catch (_: Exception) {
        }
        emitStateEvent()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "QuickNote Floating Utility",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Menampilkan tombol mengambang QuickNote untuk simulasi pengujian keamanan"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("QuickNote AI Aktif")
            .setContentText("Aksi: ${actionModeLabel(currentActionMode)} • Tipe: ${modeLabel(currentMode)}")
            .setSmallIcon(R.drawable.ic_stat_quicknote)
            .setContentIntent(openPending)
            .addAction(Notification.Action.Builder(null, "Matikan", stopPending).build())
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(useMediaProjection: Boolean) {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val type = if (useMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (useMediaProjection) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        try {
            startForegroundCompat(useMediaProjection = true)
            releaseProjectionResources()

            updateScreenMetrics()
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, data) ?: return

            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        releaseProjectionResources()
                        updateStatus("Sesi screen capture berakhir", isError = true)
                        emitStateEvent()
                    }
                }
            }, mainHandler)

            val reader = ImageReader.newInstance(
                captureWidth,
                captureHeight,
                PixelFormat.RGBA_8888,
                2
            )

            reader.setOnImageAvailableListener({ r ->
                val image = try {
                    r.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    if (isCollectingFrames.get()) {
                        val bmp = imageToBitmap(image)
                        if (bmp != null) {
                            synchronized(frameLock) {
                                latestWindowBitmap?.recycle()
                                latestWindowBitmap = bmp
                            }
                        }
                    } else {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastFallbackTimeMs >= 700L) {
                            val bmp = imageToBitmap(image)
                            if (bmp != null) {
                                lastFallbackTimeMs = now
                                synchronized(frameLock) {
                                    fallbackIdleBitmap?.recycle()
                                    fallbackIdleBitmap = bmp
                                }
                            }
                        }
                    }
                } finally {
                    image.close()
                }
            }, imageHandler)

            val display = projection.createVirtualDisplay(
                "QuickNoteCaptureDisplay",
                captureWidth,
                captureHeight,
                captureDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                imageHandler
            )

            mediaProjection = projection
            imageReader = reader
            virtualDisplay = display
            hasMediaProjection = true
            updateStatus("Siap (${actionModeLabel(currentActionMode)})", isError = false)
            emitStateEvent()
        } catch (e: Exception) {
            releaseProjectionResources()
            updateStatus("Projection gagal: ${e.message ?: "error"}", isError = true)
            emitStateEvent()
        }
    }

    private fun releaseProjectionResources() {
        hasMediaProjection = false
        isCollectingFrames.set(false)
        isPipelineBusy.set(false)
        synchronized(frameLock) {
            latestWindowBitmap?.recycle()
            latestWindowBitmap = null
            fallbackIdleBitmap?.recycle()
            fallbackIdleBitmap = null
        }
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }

    private fun updateScreenMetrics() {
        val metrics = resources.displayMetrics
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            captureWidth = bounds.width().coerceAtLeast(1)
            captureHeight = bounds.height().coerceAtLeast(1)
        } else {
            captureWidth = metrics.widthPixels.coerceAtLeast(1)
            captureHeight = metrics.heightPixels.coerceAtLeast(1)
        }
        captureDpi = metrics.densityDpi
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val planes = image.planes
        if (planes.isEmpty()) return null
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val width = image.width
        val height = image.height
        if (pixelStride <= 0 || width <= 0 || height <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val rawBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        rawBitmap.copyPixelsFromBuffer(buffer)

        return if (paddedWidth == width) {
            rawBitmap
        } else {
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, width, height)
            rawBitmap.recycle()
            cropped
        }
    }

    private fun setOverlayHiddenForCapture(hidden: Boolean) {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        if (hidden) {
            params.alpha = 0f
            root.visibility = View.GONE
        } else {
            params.alpha = 1f
            root.visibility = View.VISIBLE
        }
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: Exception) {
        }
    }

    private fun captureSingleCleanFrame(waitMs: Long = 250L, onFrame: (Bitmap?) -> Unit) {
        try {
            imageReader?.acquireLatestImage()?.close()
        } catch (_: Exception) {
        }
        synchronized(frameLock) {
            latestWindowBitmap?.recycle()
            latestWindowBitmap = null
        }

        isCollectingFrames.set(true)
        setOverlayHiddenForCapture(hidden = true)

        captureFinishRunnable?.let { mainHandler.removeCallbacks(it) }
        val finishCheck = object : Runnable {
            private var retriedOnce = false

            override fun run() {
                var captured: Bitmap?
                synchronized(frameLock) {
                    captured = latestWindowBitmap
                    latestWindowBitmap = null
                }

                if (captured == null && !retriedOnce) {
                    retriedOnce = true
                    mainHandler.postDelayed(this, 260L)
                    return
                }

                if (captured == null) {
                    synchronized(frameLock) {
                        val idle = fallbackIdleBitmap
                        if (idle != null && !idle.isRecycled) {
                            captured = idle.copy(Bitmap.Config.ARGB_8888, false)
                        }
                    }
                }

                isCollectingFrames.set(false)
                onFrame(captured)
            }
        }
        captureFinishRunnable = finishCheck
        mainHandler.postDelayed(finishCheck, waitMs)
    }

    private fun startExecutionPipeline(manualAppend: Boolean) {
        if (manualAppend && lastExtracted == null) {
            startExecutionPipeline(manualAppend = false)
            return
        }

        if (!hasMediaProjection || mediaProjection == null || imageReader == null) {
            updateStatus("Meminta izin screen capture...", isError = false)
            val permIntent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                putExtra(ScreenCapturePermissionActivity.EXTRA_CAPTURE_AFTER_GRANT, true)
                putExtra(ScreenCapturePermissionActivity.EXTRA_APPEND_AFTER_GRANT, manualAppend)
            }
            startActivity(permIntent)
            return
        }

        if (!isPipelineBusy.compareAndSet(false, true)) {
            return
        }

        val aiConfig = AiConfigStore.load(this)
        val accService = QuickNoteAccessibilityService.instance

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
                updateAppendButtonState()
                updateStatus("Terblokir FLAG_SECURE (layar hitam)", isError = true)
                showPreviewResult(
                    badgeText = "FLAG_SECURE Aktif",
                    badgeBg = Color.parseColor("#FEF2F2"),
                    badgeFg = Color.parseColor("#DC2626"),
                    bodyText = "Layar aplikasi target menghasilkan frame hitam penuh. Proteksi anti-screenshot bekerja.",
                    hasOptions = false
                )
                persistAndEmitRecord(
                    detectedType = "Terblokir",
                    question = "",
                    options = emptyList(),
                    formattedText = "",
                    rawText = "",
                    flagSecureBlocked = true,
                    copied = false,
                    aiAnswer = "",
                    autoActionStatus = "Terblokir FLAG_SECURE"
                )
                Toast.makeText(this, "QuickNote: Terblokir FLAG_SECURE", Toast.LENGTH_SHORT).show()
                return
            }

            val result = finalExtraction
            if (result == null || (result.formattedText.isBlank() && !hasDiagramDetected)) {
                setOverlayHiddenForCapture(hidden = false)
                isPipelineBusy.set(false)
                updateStatus("Teks soal tidak terdeteksi", isError = true)
                showPreviewResult(
                    badgeText = "Tidak Ada Teks",
                    badgeBg = Color.parseColor("#FEF3C7"),
                    badgeFg = Color.parseColor("#B45309"),
                    bodyText = "OCR tidak menemukan teks soal pada area layar saat ini.",
                    hasOptions = false
                )
                return
            }

            lastFlagSecureBlocked = false
            lastExtracted = result
            lastStep0TapPoints = step0Points
            lastFinalTapPoints = latestPoints
            lastScrollStepsPerformed = scrollsDone

            // Always copy extracted question text first
            if (result.formattedText.isNotBlank()) {
                copyToClipboard(result.formattedText)
            }

            // Mode 1: Copy Only
            if (currentActionMode == "copy") {
                setOverlayHiddenForCapture(hidden = false)
                isPipelineBusy.set(false)
                updateAppendButtonState()
                aiBannerBox?.visibility = View.GONE

                val scrollTag = if (scrollsDone > 0) " (${scrollsDone + 1} hal)" else ""
                val label = if (result.options.isNotEmpty() && !currentMode.equals("essay", true)) {
                    "PG lengkap disalin (${result.options.size} opsi)$scrollTag"
                } else {
                    "Soal Essay disalin$scrollTag"
                }
                updateStatus(label, isError = false)
                showPreviewResult(
                    badgeText = "${result.detectedType}$scrollTag • Disalin",
                    badgeBg = Color.parseColor("#EFF6FF"),
                    badgeFg = Color.parseColor("#1D4ED8"),
                    bodyText = result.formattedText,
                    hasOptions = result.options.isNotEmpty()
                )
                persistAndEmitRecord(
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
                Toast.makeText(this, "QuickNote: $label", Toast.LENGTH_SHORT).show()
                return
            }

            // Mode 2 & 3: Ask AI or Auto-Answer
            setOverlayHiddenForCapture(hidden = false)
            updateAppendButtonState()
            val aiStatusLabel = if (hasDiagramDetected && aiConfig.visionRouting != "text_only") {
                "Menganalisis teks + gambar (Vision AI)..."
            } else {
                "Menanyakan jawaban ke AI (${aiConfig.textModel.substringAfterLast('/')})..."
            }
            updateStatus(aiStatusLabel, isError = false)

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
                        extracted = result,
                        aiResult = aiRes,
                        scrollsDone = scrollsDone
                    )
                }
            }
        }

        fun runStep(stepIndex: Int) {
            val waitDelay = if (stepIndex == 0) 260L else 200L
            captureSingleCleanFrame(waitMs = waitDelay) { bitmap ->
                if (bitmap == null) {
                    cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                    return@captureSingleCleanFrame
                }

                if (stepIndex == 0 && QuestionExtractor.isFrameBlockedByFlagSecure(bitmap)) {
                    bitmap.recycle()
                    cleanupAndFinishPipeline(blocked = true, finalExtraction = null)
                    return@captureSingleCleanFrame
                }

                // Check if scroll reached the bottom (identical to previous frame)
                val prevBmp = prevBitmap
                if (stepIndex > 0 && prevBmp != null && QuestionExtractor.areFramesVirtuallySame(prevBmp, bitmap)) {
                    bitmap.recycle()
                    cleanupAndFinishPipeline(blocked = false, finalExtraction = accumulated)
                    return@captureSingleCleanFrame
                }

                val imgW = bitmap.width
                val imgH = bitmap.height
                val canAutoInteract = accService != null && accService.canInteractWithCurrentApp()
                val semanticsImage = accService?.hasContentImageInWindow(imgW, imgH) == true
                val structuredForm = if (stepIndex == 0 && !manualAppend) {
                    accService?.extractStructuredFormQuestion(imgW, imgH, currentMode)
                } else {
                    null
                }
                val visibleEssayInput = accService?.hasVisibleEssayInputInViewport(imgW, imgH) == true

                val inputImage = InputImage.fromBitmap(bitmap, 0)
                textRecognizer.process(inputImage)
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

                        // Save compact JPEG frame in case Vision AI is needed (max 3 frames)
                        if (currentActionMode != "copy" &&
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

                        if (shouldScrollMore && accService != null) {
                            accService.scrollDownOneStep(imgW, imgH) { scrolledOk ->
                                if (scrolledOk) {
                                    scrollsDone++
                                    // Wait 420ms for Flutter Scrollable animation to settle cleanly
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
            }
        }

        runStep(0)
    }

    private fun handleAiResultReady(
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        scrollsDone: Int
    ) {
        lastAiResult = aiResult
        val scrollTag = if (scrollsDone > 0) " (${scrollsDone + 1} hal)" else ""

        if (!aiResult.success) {
            isPipelineBusy.set(false)
            updateStatus("AI gagal: ${aiResult.errorMessage}", isError = true)
            showAiBanner(
                title = "Gagal Memanggil AI",
                reason = aiResult.errorMessage,
                isError = true,
                actionLabel = null,
                onAction = null
            )
            showPreviewResult(
                badgeText = "${extracted.detectedType}$scrollTag • Teks Disalin",
                badgeBg = Color.parseColor("#EFF6FF"),
                badgeFg = Color.parseColor("#1D4ED8"),
                bodyText = extracted.formattedText,
                hasOptions = extracted.options.isNotEmpty()
            )
            return
        }

        val isPgAnswer = aiResult.questionType == "pg" && aiResult.answerOption.isNotEmpty()
        val displayAnswerSummary = if (isPgAnswer) {
            "Jawaban AI: Opsi ${aiResult.answerOption}"
        } else {
            "Jawaban Essay AI Siap"
        }
        val visionTag = if (aiResult.usedVision) " • Vision" else ""

        showAiBanner(
            title = "$displayAnswerSummary$visionTag",
            reason = if (isPgAnswer) {
                aiResult.explanation.ifBlank { "Opsi ${aiResult.answerOption} dipilih oleh ${aiResult.usedModel}" }
            } else {
                aiResult.essayAnswer
            },
            isError = false,
            actionLabel = if (isPgAnswer) "Klik ${aiResult.answerOption}" else "Isi Kolom",
            onAction = {
                executeAutoAnswerOnTarget(extracted, aiResult)
            }
        )

        showPreviewResult(
            badgeText = "${extracted.detectedType}$scrollTag$visionTag",
            badgeBg = Color.parseColor("#EFF6FF"),
            badgeFg = Color.parseColor("#1D4ED8"),
            bodyText = extracted.formattedText.ifBlank { "[Soal dibaca melalui gambar Vision AI]" },
            hasOptions = extracted.options.isNotEmpty()
        )

        if (currentActionMode == "auto_answer") {
            executeAutoAnswerOnTarget(extracted, aiResult, fromPipeline = true)
        } else {
            isPipelineBusy.set(false)
            if (!isPgAnswer && aiResult.essayAnswer.isNotBlank()) {
                copyToClipboard(aiResult.essayAnswer)
                updateStatus("Essay AI selesai & jawaban disalin", isError = false)
            } else {
                updateStatus("$displayAnswerSummary (soal disalin)", isError = false)
            }
            persistAndEmitRecord(
                detectedType = extracted.detectedType,
                question = extracted.question,
                options = extracted.options,
                formattedText = extracted.formattedText,
                rawText = extracted.rawText,
                flagSecureBlocked = false,
                copied = true,
                aiAnswer = if (isPgAnswer) {
                    "${aiResult.answerOption} — ${aiResult.explanation}"
                } else {
                    aiResult.essayAnswer
                },
                autoActionStatus = "Tanya AI Selesai"
            )
        }
    }

    private fun executeAutoAnswerOnTarget(
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        fromPipeline: Boolean = false
    ) {
        val accService = QuickNoteAccessibilityService.instance
        if (accService == null) {
            if (fromPipeline) isPipelineBusy.set(false)
            updateStatus("Aktifkan Aksesibilitas untuk Auto-Jawab!", isError = true)
            Toast.makeText(
                this,
                "Aktifkan izin Aksesibilitas QuickNote terlebih dahulu",
                Toast.LENGTH_SHORT
            ).show()
            persistAndEmitRecord(
                detectedType = extracted.detectedType,
                question = extracted.question,
                options = extracted.options,
                formattedText = extracted.formattedText,
                rawText = extracted.rawText,
                flagSecureBlocked = false,
                copied = true,
                aiAnswer = if (aiResult.answerOption.isNotEmpty()) aiResult.answerOption else aiResult.essayAnswer,
                autoActionStatus = "Gagal: Aksesibilitas belum aktif"
            )
            return
        }

        setOverlayHiddenForCapture(hidden = true)
        mainHandler.postDelayed({
            if (!accService.canInteractWithCurrentApp()) {
                setOverlayHiddenForCapture(hidden = false)
                if (fromPipeline) isPipelineBusy.set(false)
                updateStatus("Buka aplikasi target terlebih dahulu", isError = true)
                return@postDelayed
            }
            executeAutoAnswerAfterOverlayHidden(accService, extracted, aiResult, fromPipeline)
        }, 120L)
    }

    private fun executeAutoAnswerAfterOverlayHidden(
        accService: QuickNoteAccessibilityService,
        extracted: ExtractedQuestion,
        aiResult: AiSolveResult,
        fromPipeline: Boolean
    ) {

        val isPgAnswer = aiResult.questionType == "pg" && aiResult.answerOption.isNotEmpty()
        if (isPgAnswer) {
            val letter = aiResult.answerOption
            val optBody = extracted.optionsMap[letter]

            // 1. Check if option is directly visible on current (final) screen
            val directPoint = lastFinalTapPoints[letter]
                ?: accService.findOptionTapPointInSemantics(letter, optBody, captureWidth, captureHeight)

            if (directPoint != null) {
                tapPointCleanly(accService, directPoint.first, directPoint.second) { ok ->
                    if (fromPipeline) isPipelineBusy.set(false)
                    val msg = if (ok) "Opsi $letter otomatis dipilih!" else "Gagal klik opsi $letter"
                    updateStatus(msg, isError = !ok)
                    Toast.makeText(this, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                    persistAndEmitRecord(
                        detectedType = extracted.detectedType,
                        question = extracted.question,
                        options = extracted.options,
                        formattedText = extracted.formattedText,
                        rawText = extracted.rawText,
                        flagSecureBlocked = false,
                        copied = true,
                        aiAnswer = "$letter — ${aiResult.explanation}",
                        autoActionStatus = msg
                    )
                }
                return
            }

            // 2. Option scrolled off top! Scroll back UP to top and locate option cleanly
            if (lastScrollStepsPerformed > 0) {
                updateStatus("Scroll balik mencari opsi $letter...", isError = false)
                setOverlayHiddenForCapture(hidden = true)

                fun scrollBackStep(remaining: Int) {
                    if (remaining <= 0) {
                        // Take 1 quick verification frame at top to get exact live tap point
                        captureSingleCleanFrame(waitMs = 200L) { bmp ->
                            if (bmp != null) {
                                val input = InputImage.fromBitmap(bmp, 0)
                                textRecognizer.process(input)
                                    .addOnSuccessListener { vt ->
                                        val topExt = QuestionExtractor.extractFromVisionText(
                                            vt,
                                            bmp.width,
                                            bmp.height,
                                            currentMode
                                        )
                                        bmp.recycle()
                                        val pt = topExt.optionTapPoints[letter]
                                            ?: accService.findOptionTapPointInSemantics(
                                                letter,
                                                optBody,
                                                captureWidth,
                                                captureHeight
                                            )
                                            ?: lastStep0TapPoints[letter]

                                        if (pt != null) {
                                            accService.dispatchTap(pt.first, pt.second) { ok ->
                                                setOverlayHiddenForCapture(hidden = false)
                                                if (fromPipeline) isPipelineBusy.set(false)
                                                lastScrollStepsPerformed = 0
                                                lastFinalTapPoints = topExt.optionTapPoints
                                                val msg = if (ok) "Opsi $letter otomatis dipilih!" else "Gagal klik opsi $letter"
                                                updateStatus(msg, isError = !ok)
                                                Toast.makeText(this, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                                                persistAndEmitRecord(
                                                    detectedType = extracted.detectedType,
                                                    question = extracted.question,
                                                    options = extracted.options,
                                                    formattedText = extracted.formattedText,
                                                    rawText = extracted.rawText,
                                                    flagSecureBlocked = false,
                                                    copied = true,
                                                    aiAnswer = "$letter — ${aiResult.explanation}",
                                                    autoActionStatus = msg
                                                )
                                            }
                                        } else {
                                            setOverlayHiddenForCapture(hidden = false)
                                            if (fromPipeline) isPipelineBusy.set(false)
                                            updateStatus("Jawaban: $letter (koordinat tidak terlihat)", isError = true)
                                        }
                                    }
                                    .addOnFailureListener {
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

                    accService.scrollUpOneStep(captureWidth, captureHeight) {
                        mainHandler.postDelayed({ scrollBackStep(remaining - 1) }, 400L)
                    }
                }

                scrollBackStep(lastScrollStepsPerformed)
                return
            }

            setOverlayHiddenForCapture(hidden = false)
            if (fromPipeline) isPipelineBusy.set(false)
            updateStatus("Jawaban AI: $letter (klik manual opsi $letter)", isError = false)
        } else {
            // Essay Auto-Fill (Flutter TextField, Chrome Google Forms, or Native EditText)
            val answer = aiResult.essayAnswer.trim()
            if (answer.isEmpty()) {
                setOverlayHiddenForCapture(hidden = false)
                if (fromPipeline) isPipelineBusy.set(false)
                updateStatus("Jawaban essay kosong dari AI", isError = true)
                return
            }
            setOverlayHiddenForCapture(hidden = true)
            mainHandler.postDelayed({
                accService.autoFillEssayField(this, answer, captureWidth, captureHeight) { ok, msg ->
                    setOverlayHiddenForCapture(hidden = false)
                    if (fromPipeline) isPipelineBusy.set(false)
                    updateStatus(msg, isError = !ok)
                    Toast.makeText(this, "QuickNote: $msg", Toast.LENGTH_SHORT).show()
                    persistAndEmitRecord(
                        detectedType = "Essay",
                        question = extracted.question,
                        options = emptyList(),
                        formattedText = extracted.formattedText,
                        rawText = extracted.rawText,
                        flagSecureBlocked = false,
                        copied = true,
                        aiAnswer = answer,
                        autoActionStatus = msg
                    )
                }
            }, 140L)
        }
    }

    private fun tapPointCleanly(
        accService: QuickNoteAccessibilityService,
        x: Float,
        y: Float,
        onDone: (Boolean) -> Unit
    ) {
        setOverlayHiddenForCapture(hidden = true)
        mainHandler.postDelayed({
            accService.dispatchTap(x, y) { ok ->
                mainHandler.postDelayed({
                    setOverlayHiddenForCapture(hidden = false)
                    onDone(ok)
                }, 100L)
            }
        }, 120L)
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("QuickNote Question", text))
    }

    private fun persistAndEmitRecord(
        detectedType: String,
        question: String,
        options: List<String>,
        formattedText: String,
        rawText: String,
        flagSecureBlocked: Boolean,
        copied: Boolean,
        aiAnswer: String,
        autoActionStatus: String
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
            put("autoActionStatus", autoActionStatus)
        }
        CaptureHistoryStore.saveRecord(this, json)

        eventListener?.invoke(
            mapOf(
                "type" to "capture_result",
                "record" to json.toString(),
                "isRunning" to isRunning,
                "hasMediaProjection" to hasMediaProjection,
                "mode" to currentMode,
                "actionMode" to currentActionMode
            )
        )
    }

    private fun emitStateEvent() {
        eventListener?.invoke(
            mapOf(
                "type" to "state",
                "isRunning" to isRunning,
                "hasMediaProjection" to hasMediaProjection,
                "mode" to currentMode,
                "actionMode" to currentActionMode
            )
        )
    }

    private fun createOverlayView() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }

        val bubble = TextView(this).apply {
            text = "QN"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2563EB"))
                setStroke(dp(2), Color.WHITE)
            }
            elevation = dp(6).toFloat()
        }
        val bubbleSize = dp(48)
        root.addView(bubble, LinearLayout.LayoutParams(bubbleSize, bubbleSize))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
            elevation = dp(8).toFloat()
        }

        // Row 1: Title + Question Type Chip (Auto/PG/Essay) + Stop + Collapse
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "QuickNote AI"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        topRow.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val modeChipView = TextView(this).apply {
            text = modeLabel(currentMode)
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1D4ED8"))
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EFF6FF"))
                setStroke(dp(1), Color.parseColor("#BFDBFE"))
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
                        copyToClipboard(reformatted.formattedText)
                        previewBody?.text = reformatted.formattedText
                    }
                }
                emitStateEvent()
            }
        }
        topRow.addView(modeChipView)

        val stopHeaderBtn = TextView(this).apply {
            text = "Stop"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#DC2626"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#FEF2F2"))
            }
            setOnClickListener { stopSelf() }
        }
        topRow.addView(
            stopHeaderBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) }
        )

        val collapseBtn = TextView(this).apply {
            text = "×"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(9), dp(2), dp(4), dp(2))
            setOnClickListener { togglePanel(false) }
        }
        topRow.addView(collapseBtn)
        panel.addView(topRow)

        // Row 2: Action Mode Segmented Selector ("Salin" | "Tanya AI" | "Auto-Jawab")
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
            }
        }
        val modeRowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        fun buildActionPill(label: String, modeValue: String): TextView {
            return TextView(this).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(5), dp(6), dp(5))
                setOnClickListener {
                    currentActionMode = modeValue
                    AiConfigStore.saveActionMode(this@FloatingOverlayService, modeValue)
                    updateActionModePills()
                    emitStateEvent()
                }
            }
        }

        val copyPill = buildActionPill("Salin", "copy")
        val askAiPill = buildActionPill("Tanya AI", "ask_ai")
        val autoAnsPill = buildActionPill("Auto-Jawab", "auto_answer")

        modeRow.addView(copyPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(askAiPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(autoAnsPill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(modeRow, modeRowLp)

        // Row 3: Live Status
        val statusView = TextView(this).apply {
            text = "Siap memindai soal lengkap"
            textSize = 11f
            setTextColor(Color.parseColor("#475569"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, dp(8))
        }
        panel.addView(statusView)

        // Row 4: Primary Action + "+ Gabung" + "Detail"
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val primaryBtn = TextView(this).apply {
            text = primaryActionLabel(currentActionMode)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#2563EB"))
            }
            setOnClickListener { startExecutionPipeline(manualAppend = false) }
        }
        actionRow.addView(
            primaryBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val appendBtn = TextView(this).apply {
            text = "+ Gabung"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            isEnabled = false
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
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

        val previewBtn = TextView(this).apply {
            text = "Detail"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#334155"))
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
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

        // Highlighted AI Answer Card (visible when AI returns an answer)
        val aiBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#EFF6FF"))
                setStroke(dp(1), Color.parseColor("#93C5FD"))
            }
        }
        val aiBoxLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        val aiHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val aiTitleView = TextView(this).apply {
            text = "Jawaban AI"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1E3A8A"))
        }
        aiHeaderRow.addView(
            aiTitleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val aiApplyBtn = TextView(this).apply {
            text = " Terapkan "
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(Color.parseColor("#2563EB"))
            }
            visibility = View.GONE
        }
        aiHeaderRow.addView(aiApplyBtn)
        aiBox.addView(aiHeaderRow)

        val aiReasonView = TextView(this).apply {
            text = ""
            textSize = 11f
            setLineSpacing(0f, 1.15f)
            setTextColor(Color.parseColor("#1E40AF"))
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        aiBox.addView(aiReasonView)
        panel.addView(aiBox, aiBoxLp)

        // Expandable OCR Text Preview Box
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F8FAFC"))
                setStroke(dp(1), Color.parseColor("#E2E8F0"))
            }
        }
        val previewBoxLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        val badgeView = TextView(this).apply {
            text = "Belum ada hasil"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1D4ED8"))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#EFF6FF"))
            }
        }
        previewBox.addView(
            badgeView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
        }
        val bodyTextView = TextView(this).apply {
            text = "Aktifkan Aksesibilitas agar QuickNote otomatis scroll membaca opsi A–E di bawah layar."
            textSize = 11.5f
            setLineSpacing(0f, 1.18f)
            setTextColor(Color.parseColor("#1E293B"))
            setPadding(0, dp(6), 0, dp(6))
        }
        scroll.addView(bodyTextView)
        previewBox.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(135))
        )

        val quickCopyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val copyPgBtn = TextView(this).apply {
            text = "Salin PG"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#2563EB"))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#EFF6FF"))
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
                    copyToClipboard(text)
                    updateStatus("Soal + PG disalin", isError = false)
                }
            }
        }
        val copyEssayBtn = TextView(this).apply {
            text = "Salin Soal"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#E2E8F0"))
            }
            visibility = View.GONE
            setOnClickListener {
                val item = lastExtracted ?: return@setOnClickListener
                if (item.question.isNotEmpty()) {
                    copyToClipboard(item.question)
                    updateStatus("Soal saja disalin", isError = false)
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

        val panelLp = LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        }
        root.addView(panel, panelLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(160)
        }

        bubble.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (abs(dx) > 8 || abs(dy) > 8) {
                            isDragging = true
                        }
                        params.x = (initialX + dx).coerceAtLeast(0)
                        params.y = (initialY + dy).coerceAtLeast(dp(24))
                        windowManager.updateViewLayout(root, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!isDragging) {
                            togglePanel(!isPanelExpanded)
                        } else if (!isPanelExpanded) {
                            updateScreenMetrics()
                            val centerX = params.x + bubbleSize / 2
                            params.x = if (centerX < captureWidth / 2) {
                                dp(12)
                            } else {
                                (captureWidth - bubbleSize - dp(12)).coerceAtLeast(0)
                            }
                            windowManager.updateViewLayout(root, params)
                        }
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
        windowManager.addView(root, params)
    }

    private fun updateActionModePills() {
        fun stylePill(pill: TextView?, selected: Boolean) {
            pill ?: return
            if (selected) {
                pill.setTypeface(null, Typeface.BOLD)
                pill.setTextColor(Color.parseColor("#1D4ED8"))
                pill.background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#BFDBFE"))
                }
            } else {
                pill.setTypeface(null, Typeface.NORMAL)
                pill.setTextColor(Color.parseColor("#64748B"))
                pill.background = null
            }
        }

        stylePill(pillCopyMode, currentActionMode == "copy")
        stylePill(pillAskAiMode, currentActionMode == "ask_ai")
        stylePill(pillAutoAnswerMode, currentActionMode == "auto_answer")
        primaryActionButton?.text = primaryActionLabel(currentActionMode)

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun showAiBanner(
        title: String,
        reason: String,
        isError: Boolean,
        actionLabel: String?,
        onAction: (() -> Unit)?
    ) {
        aiBannerBox?.visibility = View.VISIBLE
        aiBannerBox?.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(if (isError) Color.parseColor("#FEF2F2") else Color.parseColor("#EFF6FF"))
            setStroke(
                dp(1),
                if (isError) Color.parseColor("#FECACA") else Color.parseColor("#93C5FD")
            )
        }
        aiAnswerTitle?.text = title
        aiAnswerTitle?.setTextColor(
            if (isError) Color.parseColor("#DC2626") else Color.parseColor("#1E3A8A")
        )
        aiAnswerReason?.text = reason
        aiAnswerReason?.setTextColor(
            if (isError) Color.parseColor("#B91C1C") else Color.parseColor("#1E40AF")
        )

        if (actionLabel != null && onAction != null && !isError) {
            aiApplyActionBtn?.text = actionLabel
            aiApplyActionBtn?.visibility = View.VISIBLE
            aiApplyActionBtn?.setOnClickListener { onAction() }
        } else {
            aiApplyActionBtn?.visibility = View.GONE
        }
    }

    private fun updateAppendButtonState() {
        val btn = appendButton ?: return
        val enabled = lastExtracted != null && !lastFlagSecureBlocked
        btn.isEnabled = enabled
        if (enabled) {
            btn.setTextColor(Color.parseColor("#1D4ED8"))
            btn.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#EFF6FF"))
                setStroke(dp(1), Color.parseColor("#BFDBFE"))
            }
        } else {
            btn.setTextColor(Color.parseColor("#94A3B8"))
            btn.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
            }
        }
    }

    private fun togglePanel(expand: Boolean) {
        isPanelExpanded = expand
        panelView?.visibility = if (expand) View.VISIBLE else View.GONE
        if (expand) {
            updateScreenMetrics()
            val params = overlayParams ?: return
            val maxX = (captureWidth - dp(312)).coerceAtLeast(dp(8))
            if (params.x > maxX) {
                params.x = maxX
                overlayRoot?.let { windowManager.updateViewLayout(it, params) }
            }
        }
    }

    private fun showPreviewResult(
        badgeText: String,
        badgeBg: Int,
        badgeFg: Int,
        bodyText: String,
        hasOptions: Boolean
    ) {
        previewBadge?.text = badgeText
        previewBadge?.setTextColor(badgeFg)
        previewBadge?.background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(badgeBg)
        }
        previewBody?.text = bodyText
        copyPgButton?.visibility = if (hasOptions) View.VISIBLE else View.GONE
        copyEssayButton?.visibility = if (!lastFlagSecureBlocked && lastExtracted?.question?.isNotEmpty() == true) {
            View.VISIBLE
        } else {
            View.GONE
        }
        // Auto-open preview box in Copy mode; keep compact in AI mode (AI banner shows on top!)
        if (currentActionMode == "copy") {
            isPreviewVisible = true
            previewContainer?.visibility = View.VISIBLE
        }
    }

    private fun updateModeUi() {
        modeChip?.text = modeLabel(currentMode)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun updateStatus(message: String, isError: Boolean) {
        statusText?.text = message
        statusText?.setTextColor(
            if (isError) Color.parseColor("#DC2626") else Color.parseColor("#475569")
        )
    }

    private fun modeLabel(mode: String): String = when (mode.lowercase()) {
        "pg" -> "PG"
        "essay" -> "Essay"
        else -> "Auto"
    }

    private fun actionModeLabel(actionMode: String): String = when (actionMode.lowercase()) {
        "copy" -> "Salin"
        "auto_answer" -> "Auto-Jawab"
        else -> "Tanya AI"
    }

    private fun primaryActionLabel(actionMode: String): String = when (actionMode.lowercase()) {
        "copy" -> "Scan Lengkap"
        "auto_answer" -> "Auto-Jawab"
        else -> "Scan & Tanya AI"
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()
}
