package com.gamecore.capture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.media.projection.MediaProjectionManager

/** Starts Android's explicit screen-capture consent flow for screenshots or video. */
class CaptureActivity : Activity() {
    private val requestCode = 7301
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCode)
    }

    @Deprecated("The platform consent result is delivered through this activity for compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == this.requestCode && resultCode == RESULT_OK && data != null) {
            val screenshot = intent.getBooleanExtra(EXTRA_SCREENSHOT, false)
            val start = Intent(this, ScreenRecorderService::class.java)
                .setAction(if (screenshot) ScreenRecorderService.ACTION_SCREENSHOT else ScreenRecorderService.ACTION_START)
                .putExtra(ScreenRecorderService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(ScreenRecorderService.EXTRA_RESULT_DATA, data)
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(start) else startService(start)
        }
        finish()
    }

    companion object {
        const val EXTRA_SCREENSHOT = "screenshot_only"
    }
}
