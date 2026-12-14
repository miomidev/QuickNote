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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class FloatingOverlayService : Service() {
    companion object {
        const val ACTION_START = "com.example.quicknote.action.START"
        const val ACTION_STOP = "com.example.quicknote.action.STOP"
        const val ACTION_SET_MODE = "com.example.quicknote.action.SET_MODE"
        const val ACTION_SET_MEDIA_PROJECTION = "com.example.quicknote.action.SET_MEDIA_PROJECTION"
        const val ACTION_PROJECTION_DENIED = "com.example.quicknote.action.PROJECTION_DENIED"

        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "quicknote_overlay_channel"
        private const val NOTIFICATION_ID = 1042

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var hasMediaProjection: Boolean = false
            private set

        @Volatile
        var currentMode: String = "auto"
            private set

        var eventListener: ((Map<String, Any?>) -> Unit)? = null
    }

    private lateinit var windowManager: WindowManager
    private lateinit var mainHandler: Handler
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null

    private var overlayRoot: LinearLayout? = null
    private var bubbleView: TextView? = null
    private var panelView: LinearLayout? = null
    private var modeChip: TextView? = null
    private var statusText: TextView? = null
    private var scanButton: TextView? = null
    private var appendButton: TextView? = null
    private var previewToggleButton: TextView? = null
    private var previewContainer: LinearLayout? = null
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
    private val isCaptureInProgress = AtomicBoolean(false)
    private val frameLock = Any()
    private var latestWindowBitmap: Bitmap? = null
    private var fallbackIdleBitmap: Bitmap? = null
    private var lastFallbackTimeMs: Long = 0L
    private var captureFinishRunnable: Runnable? = null

    private var lastExtracted: ExtractedQuestion? = null
    private var lastFlagSecureBlocked = false

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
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
                            { triggerScreenCapture(appendToPrevious = appendAfter) },
                            280L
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
                    updateModeUi()
                }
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
            description = "Menampilkan tombol mengambang QuickNote untuk simulasi ekstraksi teks"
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
            .setContentTitle("QuickNote Aktif")
            .setContentText("Floating button siap di atas aplikasi • Mode: ${modeLabel(currentMode)}")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(openPending)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Matikan",
                    stopPending
                ).build()
            )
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
            updateStatus("Siap scan layar (${modeLabel(currentMode)})", isError = false)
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
        isCaptureInProgress.set(false)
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

    private fun triggerScreenCapture(appendToPrevious: Boolean) {
        if (appendToPrevious && lastExtracted == null) {
            // If no previous scan exists yet, treat as fresh scan
            triggerScreenCapture(appendToPrevious = false)
            return
        }

        if (!hasMediaProjection || mediaProjection == null || imageReader == null) {
            updateStatus("Meminta izin screen capture...", isError = false)
            val permIntent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                putExtra(ScreenCapturePermissionActivity.EXTRA_CAPTURE_AFTER_GRANT, true)
                putExtra(ScreenCapturePermissionActivity.EXTRA_APPEND_AFTER_GRANT, appendToPrevious)
            }
            startActivity(permIntent)
            return
        }

        if (!isCaptureInProgress.compareAndSet(false, true)) {
            return
        }

        // Drain any stale frame BEFORE hiding overlay
        try {
            imageReader?.acquireLatestImage()?.close()
        } catch (_: Exception) {
        }
        synchronized(frameLock) {
            latestWindowBitmap?.recycle()
            latestWindowBitmap = null
        }

        // Start collecting frames and IMMEDIATELY hide overlay so SurfaceFlinger composites clean screen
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
                    mainHandler.postDelayed(this, 280L)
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
                isCaptureInProgress.set(false)
                setOverlayHiddenForCapture(hidden = false)

                if (captured != null) {
                    updateStatus("Memproses teks OCR...", isError = false)
                    processCapturedBitmap(captured!!, appendToPrevious)
                } else {
                    updateStatus("Layar statis / gagal capture, coba lagi", isError = true)
                }
            }
        }
        captureFinishRunnable = finishCheck
        // Wait 260ms so WindowManager & SurfaceFlinger finish removing the overlay completely
        mainHandler.postDelayed(finishCheck, 260L)
    }

    private fun processCapturedBitmap(bitmap: Bitmap, appendToPrevious: Boolean) {
        val imgWidth = bitmap.width
        val imgHeight = bitmap.height
        val blocked = QuestionExtractor.isFrameBlockedByFlagSecure(bitmap)
        if (blocked) {
            bitmap.recycle()
            lastFlagSecureBlocked = true
            lastExtracted = null
            updateAppendButtonState()
            updateStatus("Terblokir FLAG_SECURE (layar hitam)", isError = true)
            showPreviewResult(
                badgeText = "FLAG_SECURE Aktif",
                badgeBg = Color.parseColor("#FEF2F2"),
                badgeFg = Color.parseColor("#DC2626"),
                bodyText = "Layar aplikasi target menghasilkan frame hitam penuh. Proteksi anti-screenshot/screen-capture bekerja.",
                hasOptions = false
            )
            persistAndEmitRecord(
                detectedType = "Terblokir",
                question = "",
                options = emptyList(),
                formattedText = "",
                rawText = "",
                flagSecureBlocked = true,
                copied = false
            )
            Toast.makeText(this, "QuickNote: Terblokir FLAG_SECURE", Toast.LENGTH_SHORT).show()
            return
        }

        lastFlagSecureBlocked = false
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        textRecognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                bitmap.recycle()
                val singleScan = QuestionExtractor.extractFromVisionText(
                    visionText = visionText,
                    screenWidth = imgWidth,
                    screenHeight = imgHeight,
                    requestedMode = currentMode
                )

                val prev = lastExtracted
                val finalResult = if (appendToPrevious && prev != null) {
                    QuestionExtractor.mergeExtractions(prev, singleScan, currentMode)
                } else {
                    singleScan
                }

                lastExtracted = finalResult
                updateAppendButtonState()

                if (finalResult.formattedText.isBlank()) {
                    updateStatus("Teks soal tidak terdeteksi", isError = true)
                    showPreviewResult(
                        badgeText = "Tidak Ada Teks",
                        badgeBg = Color.parseColor("#FEF3C7"),
                        badgeFg = Color.parseColor("#B45309"),
                        bodyText = "OCR tidak menemukan teks soal pada area layar saat ini.",
                        hasOptions = false
                    )
                    persistAndEmitRecord(
                        detectedType = finalResult.detectedType,
                        question = "",
                        options = emptyList(),
                        formattedText = "",
                        rawText = finalResult.rawText,
                        flagSecureBlocked = false,
                        copied = false
                    )
                    return@addOnSuccessListener
                }

                copyToClipboard(finalResult.formattedText)
                val prefix = if (appendToPrevious && prev != null) "Digabung! " else ""
                val label = if (finalResult.options.isNotEmpty() && !currentMode.equals("essay", true)) {
                    "${prefix}PG disalin (${finalResult.options.size} opsi)"
                } else {
                    "${prefix}Essay / Soal disalin"
                }
                updateStatus(label, isError = false)

                val badgePrefix = if (appendToPrevious && prev != null) "Gabungan • " else ""
                val badgeTitle = if (finalResult.options.isNotEmpty()) {
                    "$badgePrefix${finalResult.detectedType} (${finalResult.options.size} opsi)"
                } else {
                    "$badgePrefix${finalResult.detectedType} • Disalin"
                }
                showPreviewResult(
                    badgeText = badgeTitle,
                    badgeBg = Color.parseColor("#EFF6FF"),
                    badgeFg = Color.parseColor("#1D4ED8"),
                    bodyText = finalResult.formattedText,
                    hasOptions = finalResult.options.isNotEmpty()
                )
                persistAndEmitRecord(
                    detectedType = finalResult.detectedType,
                    question = finalResult.question,
                    options = finalResult.options,
                    formattedText = finalResult.formattedText,
                    rawText = finalResult.rawText,
                    flagSecureBlocked = false,
                    copied = true
                )
                Toast.makeText(this, "QuickNote: $label", Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener { err ->
                bitmap.recycle()
                updateStatus("OCR error: ${err.message ?: "gagal"}", isError = true)
            }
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
        copied: Boolean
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
        }
        CaptureHistoryStore.saveRecord(this, json)

        eventListener?.invoke(
            mapOf(
                "type" to "capture_result",
                "record" to json.toString(),
                "isRunning" to isRunning,
                "hasMediaProjection" to hasMediaProjection,
                "mode" to currentMode
            )
        )
    }

    private fun emitStateEvent() {
        eventListener?.invoke(
            mapOf(
                "type" to "state",
                "isRunning" to isRunning,
                "hasMediaProjection" to hasMediaProjection,
                "mode" to currentMode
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

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "QuickNote"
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
            textSize = 11f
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
                // Also reformat & re-copy lastExtracted if available!
                lastExtracted?.let { prev ->
                    val reformatted = QuestionExtractor.reformatForMode(prev, currentMode)
                    lastExtracted = reformatted
                    if (reformatted.formattedText.isNotBlank()) {
                        copyToClipboard(reformatted.formattedText)
                        previewBody?.text = reformatted.formattedText
                        updateStatus("Mode ${modeLabel(currentMode)} • Disalin ulang", isError = false)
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
        val stopHeaderLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
        topRow.addView(stopHeaderBtn, stopHeaderLp)

        val collapseBtn = TextView(this).apply {
            text = "×"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener { togglePanel(false) }
        }
        topRow.addView(collapseBtn)

        panel.addView(topRow)

        val statusView = TextView(this).apply {
            text = if (hasMediaProjection) {
                "Siap scan layar (${modeLabel(currentMode)})"
            } else {
                "Ketuk Scan untuk aktifkan screen capture"
            }
            textSize = 11f
            setTextColor(Color.parseColor("#475569"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, dp(8))
        }
        panel.addView(statusView)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val scanBtn = TextView(this).apply {
            text = "Scan & Salin"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#2563EB"))
            }
            setOnClickListener { triggerScreenCapture(appendToPrevious = false) }
        }
        actionRow.addView(
            scanBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val appendBtn = TextView(this).apply {
            text = "+ Gabung"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            isEnabled = false
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
            }
            setOnClickListener { triggerScreenCapture(appendToPrevious = true) }
        }
        val appendLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(6)
        }
        actionRow.addView(appendBtn, appendLp)

        val previewBtn = TextView(this).apply {
            text = "Preview"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#334155"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
            }
            setOnClickListener {
                isPreviewVisible = !isPreviewVisible
                previewContainer?.visibility = if (isPreviewVisible) View.VISIBLE else View.GONE
            }
        }
        val previewLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(6)
        }
        actionRow.addView(previewBtn, previewLp)

        panel.addView(actionRow)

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
        ).apply {
            topMargin = dp(10)
        }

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
            text = "Ketuk Scan & Salin saat soal terbuka. Jika soal panjang (perlu scroll), scroll ke bawah lalu ketuk + Gabung."
            textSize = 11.5f
            setLineSpacing(0f, 1.18f)
            setTextColor(Color.parseColor("#1E293B"))
            setPadding(0, dp(6), 0, dp(6))
        }
        scroll.addView(bodyTextView)
        previewBox.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(155))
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
                    Toast.makeText(this@FloatingOverlayService, "Soal + PG disalin", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val copyEssayBtn = TextView(this).apply {
            text = "Salin Soal Saja"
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
                    Toast.makeText(this@FloatingOverlayService, "Soal saja disalin", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val essayBtnLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
        quickCopyRow.addView(copyPgBtn)
        quickCopyRow.addView(copyEssayBtn, essayBtnLp)
        previewBox.addView(quickCopyRow)

        panel.addView(previewBox, previewBoxLp)

        val panelLp = LinearLayout.LayoutParams(dp(292), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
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
            x = dp(14)
            y = dp(180)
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
                            params.x = if (centerX < captureWidth / 2) dp(12) else (captureWidth - bubbleSize - dp(12)).coerceAtLeast(0)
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
        statusText = statusView
        scanButton = scanBtn
        appendButton = appendBtn
        previewToggleButton = previewBtn
        previewContainer = previewBox
        previewBadge = badgeView
        previewBody = bodyTextView
        copyPgButton = copyPgBtn
        copyEssayButton = copyEssayBtn
        overlayParams = params

        windowManager.addView(root, params)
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
            val maxX = (captureWidth - dp(304)).coerceAtLeast(dp(8))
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
        isPreviewVisible = true
        previewContainer?.visibility = View.VISIBLE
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
    }

    private fun updateModeUi() {
        modeChip?.text = modeLabel(currentMode)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
        if (!hasMediaProjection) return
        updateStatus("Mode diubah ke ${modeLabel(currentMode)}", isError = false)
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

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()
}
