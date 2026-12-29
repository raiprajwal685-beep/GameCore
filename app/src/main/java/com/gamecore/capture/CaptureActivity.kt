package com.gamecore.capture

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Starts Android's explicit screen-capture consent flow for screenshots or video. The window is
 * transparent and takes the orientation of the game behind it, so the game is not rotated or hidden
 * behind a blank screen while the system asks.
 */
class CaptureActivity : Activity() {
    private val requestCode = 7301

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        opened++
        // A rotation recreates the activity; the consent screen is already showing then.
        if (savedInstanceState != null) return
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            // Android 14 and newer offer "share one app" or "share the whole screen". A single-app
            // share only mirrors the app chosen in the picker, so over a game the screenshot got no
            // picture. Asking for the default display offers the whole screen only, with no app picker.
            val consent = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
            startActivityForResult(consent, requestCode)
        } catch (error: ActivityNotFoundException) {
            fail("This phone has no screen-capture permission screen")
        } catch (error: RuntimeException) {
            fail("Could not ask for screen capture: ${error.message.orEmpty()}")
        }
    }

    @Deprecated("The platform consent result is delivered through this activity for compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != this.requestCode) {
            finish()
            return
        }
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture was not allowed", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val screenshot = intent.getBooleanExtra(EXTRA_SCREENSHOT, false)
        val start = Intent(this, ScreenRecorderService::class.java)
            .setAction(if (screenshot) ScreenRecorderService.ACTION_SCREENSHOT else ScreenRecorderService.ACTION_START)
            .putExtra(ScreenRecorderService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(ScreenRecorderService.EXTRA_RESULT_DATA, data)
        try {
            startForegroundService(start)
        } catch (error: RuntimeException) {
            Toast.makeText(this, "Could not start the capture: ${error.message.orEmpty()}", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        const val EXTRA_SCREENSHOT = "screenshot_only"

        /** How many times this screen has been created; the overlay uses it to notice a blocked launch. */
        @Volatile
        var opened: Int = 0
            private set
    }
}
