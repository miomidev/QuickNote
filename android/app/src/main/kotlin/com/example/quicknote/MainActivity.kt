package com.example.quicknote

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    companion object {
        private const val METHOD_CHANNEL = "com.example.quicknote/overlay"
        private const val EVENT_CHANNEL = "com.example.quicknote/events"
        private const val REQ_OVERLAY_PERMISSION = 3001
        private const val REQ_NOTIFICATION_PERMISSION = 3002
        private const val REQ_MEDIA_PROJECTION = 3003
    }

    private var eventSink: EventChannel.EventSink? = null
    private var pendingProjectionResult: MethodChannel.Result? = null
    private var pendingOverlayResult: MethodChannel.Result? = null
    private var pendingNotificationResult: MethodChannel.Result? = null
    private val bgExecutor = Executors.newSingleThreadExecutor()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, EVENT_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    FloatingOverlayService.eventListener = { payload ->
                        runOnUiThread {
                            eventSink?.success(payload)
                        }
                    }
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                    FloatingOverlayService.eventListener = null
                }
            }
        )

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getStatus" -> {
                        result.success(buildStatusMap())
                    }
                    "requestOverlayPermission" -> {
                        if (Settings.canDrawOverlays(this)) {
                            result.success(true)
                        } else {
                            pendingOverlayResult = result
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, REQ_OVERLAY_PERMISSION)
                        }
                    }
                    "requestAccessibilityPermission" -> {
                        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(intent)
                        result.success(true)
                    }
                    "requestNotificationPermission" -> {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            result.success(true)
                        } else {
                            pendingNotificationResult = result
                            ActivityCompat.requestPermissions(
                                this,
                                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                                REQ_NOTIFICATION_PERMISSION
                            )
                        }
                    }
                    "requestMediaProjection" -> {
                        val manager =
                            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        pendingProjectionResult = result
                        @Suppress("DEPRECATION")
                        startActivityForResult(
                            manager.createScreenCaptureIntent(),
                            REQ_MEDIA_PROJECTION
                        )
                    }
                    "startFloatingService" -> {
                        if (!Settings.canDrawOverlays(this)) {
                            result.error("NO_OVERLAY_PERMISSION", "Izin overlay belum diberikan", null)
                            return@setMethodCallHandler
                        }
                        val mode = call.argument<String>("mode") ?: "auto"
                        val intent = Intent(this, FloatingOverlayService::class.java).apply {
                            action = FloatingOverlayService.ACTION_START
                            putExtra(FloatingOverlayService.EXTRA_MODE, mode)
                        }
                        startForegroundService(intent)
                        result.success(true)
                    }
                    "stopFloatingService" -> {
                        val intent = Intent(this, FloatingOverlayService::class.java).apply {
                            action = FloatingOverlayService.ACTION_STOP
                        }
                        startService(intent)
                        result.success(true)
                    }
                    "setExtractionMode" -> {
                        val mode = call.argument<String>("mode") ?: "auto"
                        if (FloatingOverlayService.isRunning) {
                            val intent = Intent(this, FloatingOverlayService::class.java).apply {
                                action = FloatingOverlayService.ACTION_SET_MODE
                                putExtra(FloatingOverlayService.EXTRA_MODE, mode)
                            }
                            startService(intent)
                        }
                        result.success(true)
                    }
                    "getAiConfig" -> {
                        result.success(AiConfigStore.load(this).toMap())
                    }
                    "saveAiConfig" -> {
                        val args = call.arguments as? Map<*, *>
                        if (args != null) {
                            AiConfigStore.save(this, args)
                            if (FloatingOverlayService.isRunning) {
                                val intent = Intent(this, FloatingOverlayService::class.java).apply {
                                    action = FloatingOverlayService.ACTION_REFRESH_AI_CONFIG
                                }
                                startService(intent)
                            }
                        }
                        result.success(true)
                    }
                    "testAiConnection" -> {
                        val args = call.arguments as? Map<*, *>
                        if (args != null) {
                            AiConfigStore.save(this, args)
                        }
                        val cfg = AiConfigStore.load(this)
                        bgExecutor.execute {
                            val (ok, msg) = AiSolverClient.testConnection(cfg)
                            runOnUiThread {
                                result.success(mapOf("success" to ok, "message" to msg))
                            }
                        }
                    }
                    "getHistory" -> {
                        result.success(CaptureHistoryStore.getRecordsJson(this))
                    }
                    "clearHistory" -> {
                        CaptureHistoryStore.clear(this)
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun buildStatusMap(): Map<String, Any> {
        val notificationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val aiCfg = AiConfigStore.load(this)
        return mapOf(
            "overlayGranted" to Settings.canDrawOverlays(this),
            "accessibilityGranted" to QuickNoteAccessibilityService.isEnabled(this),
            "notificationGranted" to notificationGranted,
            "mediaProjectionReady" to FloatingOverlayService.hasMediaProjection,
            "serviceRunning" to FloatingOverlayService.isRunning,
            "mode" to FloatingOverlayService.currentMode,
            "actionMode" to aiCfg.actionMode,
            "apiKeyConfigured" to aiCfg.apiKey.isNotBlank()
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY_PERMISSION -> {
                pendingOverlayResult?.success(Settings.canDrawOverlays(this))
                pendingOverlayResult = null
            }
            REQ_MEDIA_PROJECTION -> {
                if (resultCode == Activity.RESULT_OK && data != null) {
                    val intent = Intent(this, FloatingOverlayService::class.java).apply {
                        action = FloatingOverlayService.ACTION_SET_MEDIA_PROJECTION
                        putExtra(FloatingOverlayService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(FloatingOverlayService.EXTRA_RESULT_DATA, data)
                        putExtra(ScreenCapturePermissionActivity.EXTRA_CAPTURE_AFTER_GRANT, false)
                    }
                    startForegroundService(intent)
                    pendingProjectionResult?.success(true)
                } else {
                    pendingProjectionResult?.success(false)
                }
                pendingProjectionResult = null
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATION_PERMISSION) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            pendingNotificationResult?.success(granted)
            pendingNotificationResult = null
        }
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
