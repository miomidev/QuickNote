package com.example.quicknote

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    companion object {
        private const val METHOD_CHANNEL = "com.example.quicknote/overlay"
        private const val EVENT_CHANNEL = "com.example.quicknote/events"
    }

    private var eventSink: EventChannel.EventSink? = null
    private val bgExecutor = Executors.newSingleThreadExecutor()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // Cancel any lingering notification or channel left over from older versions
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancelAll()
            nm.deleteNotificationChannel("quicknote_overlay_channel")
        } catch (_: Throwable) {
        }

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, EVENT_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    AccessibilityOverlayEngine.eventListener = { payload ->
                        runOnUiThread {
                            eventSink?.success(payload)
                        }
                    }
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                    AccessibilityOverlayEngine.eventListener = null
                }
            }
        )

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "getStatus" -> {
                        result.success(buildStatusMap())
                    }
                    "requestOverlayPermission",
                    "requestAccessibilityPermission",
                    "requestMediaProjection" -> {
                        openAccessibilitySettings()
                        result.success(true)
                    }
                    "requestNotificationPermission" -> {
                        result.success(true)
                    }
                    "startFloatingService" -> {
                        if (!AiConfigStore.isActivated(this)) {
                            AccessibilityOverlayEngine.hide()
                            result.success(false)
                            return@setMethodCallHandler
                        }
                        val service = QuickNoteAccessibilityService.instance
                        if (service == null) {
                            openAccessibilitySettings()
                            result.success(false)
                            return@setMethodCallHandler
                        }
                        val mode = call.argument<String>("mode") ?: "auto"
                        AccessibilityOverlayEngine.show(service, mode)
                        result.success(true)
                    }
                    "stopFloatingService" -> {
                        AccessibilityOverlayEngine.hide()
                        result.success(true)
                    }
                    "setExtractionMode" -> {
                        val mode = call.argument<String>("mode") ?: "auto"
                        AccessibilityOverlayEngine.setExtractionMode(mode)
                        result.success(true)
                    }
                    "getAiConfig" -> {
                        result.success(AiConfigStore.load(this).toMap())
                    }
                    "saveAiConfig" -> {
                        val args = call.arguments as? Map<*, *>
                        if (args != null) {
                            AiConfigStore.save(this, args)
                            AccessibilityOverlayEngine.refreshAiConfig(this)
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
                    "getThemeMode" -> {
                        result.success(AiConfigStore.loadThemeMode(this))
                    }
                    "setThemeMode" -> {
                        val mode = call.argument<String>("mode") ?: "light"
                        AiConfigStore.saveThemeMode(this, mode)
                        AccessibilityOverlayEngine.refreshTheme(this)
                        result.success(true)
                    }
                    "getSessionCacheStatus" -> {
                        result.success(AiSessionCache.getStatusMap())
                    }
                    "resetSessionCache" -> {
                        AiSessionCache.resetSession()
                        result.success(AiSessionCache.getStatusMap())
                    }
                    "getDefaultSystemPrompt" -> {
                        result.success(AiConfigStore.DEFAULT_SYSTEM_PROMPT)
                    }
                    "getActivationStatus" -> {
                        result.success(AiConfigStore.getActivationStatus(this).toMap())
                    }
                    "activateToken" -> {
                        val token = call.argument<String>("token") ?: ""
                        result.success(AiConfigStore.activateWithToken(this, token).toMap())
                    }
                    "deactivateToken" -> {
                        AiConfigStore.clearActivation(this)
                        AccessibilityOverlayEngine.hide()
                        result.success(AiConfigStore.getActivationStatus(this).toMap())
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(intent)
    }

    private fun buildStatusMap(): Map<String, Any> {
        val accConnected = QuickNoteAccessibilityService.instance != null
        val accEnabled = accConnected || QuickNoteAccessibilityService.isEnabled(this)
        val aiCfg = AiConfigStore.load(this)
        val appVer = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (_: Throwable) {
            "1.0"
        }
        return mapOf(
            "overlayGranted" to accEnabled,
            "accessibilityGranted" to accEnabled,
            "notificationGranted" to true,
            "mediaProjectionReady" to accEnabled,
            "serviceRunning" to AccessibilityOverlayEngine.isOverlayVisible,
            "mode" to AccessibilityOverlayEngine.currentMode,
            "actionMode" to aiCfg.actionMode,
            "apiKeyConfigured" to aiCfg.apiKey.isNotBlank(),
            "appVersion" to appVer
        )
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
