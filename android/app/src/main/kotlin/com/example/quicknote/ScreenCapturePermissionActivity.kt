package com.example.quicknote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

class ScreenCapturePermissionActivity : Activity() {
    companion object {
        const val EXTRA_CAPTURE_AFTER_GRANT = "capture_after_grant"
        const val EXTRA_APPEND_AFTER_GRANT = "append_after_grant"
        private const val REQUEST_MEDIA_PROJECTION = 4102
    }

    private var captureAfterGrant = false
    private var appendAfterGrant = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureAfterGrant = intent.getBooleanExtra(EXTRA_CAPTURE_AFTER_GRANT, false)
        appendAfterGrant = intent.getBooleanExtra(EXTRA_APPEND_AFTER_GRANT, false)
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(this, FloatingOverlayService::class.java).apply {
                    action = FloatingOverlayService.ACTION_SET_MEDIA_PROJECTION
                    putExtra(FloatingOverlayService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(FloatingOverlayService.EXTRA_RESULT_DATA, data)
                    putExtra(EXTRA_CAPTURE_AFTER_GRANT, captureAfterGrant)
                    putExtra(EXTRA_APPEND_AFTER_GRANT, appendAfterGrant)
                }
                startForegroundService(serviceIntent)
            } else {
                val cancelIntent = Intent(this, FloatingOverlayService::class.java).apply {
                    action = FloatingOverlayService.ACTION_PROJECTION_DENIED
                }
                startService(cancelIntent)
            }
        }
        finish()
    }
}
