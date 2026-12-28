package com.gamecore.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast

/**
 * Video-only recording and single-frame screenshots, always behind system consent. Every stage
 * tells the person what happened (started, saved, or why it failed): a capture that fails silently
 * looks exactly like a button that does nothing.
 */
class ScreenRecorderService : Service() {
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var outputUri: Uri? = null
    private var outputFd: ParcelFileDescriptor? = null
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopRecording()
            stopSelf()
            return START_NOT_STICKY
        }
        // Whoever called startForegroundService() is owed a startForeground() call, whatever the intent is.
        startRecordingForeground()
        if (intent == null || (action != ACTION_START && action != ACTION_SCREENSHOT)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, RESULT_CANCELED)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") (intent.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent)
        }
        if (resultCode != RESULT_OK || data == null) {
            toast("Screen capture was not allowed", long = false)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (action == ACTION_SCREENSHOT) beginScreenshot(resultCode, data) else beginRecording(resultCode, data)
        } catch (error: Throwable) {
            val what = if (action == ACTION_SCREENSHOT) "Screenshot" else "Recording"
            toast("$what failed: ${describe(error)}", long = true)
            discardRecording()
            stopRecording()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecordingForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "GameCore capture", NotificationManager.IMPORTANCE_LOW))
        val stopIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 7302, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("GameCore screen capture")
            .setContentText("Capture active. Tap Stop to finish.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPending).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun obtainProjection(resultCode: Int, data: Intent): Pair<IntArray, Int> {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val granted = manager.getMediaProjection(resultCode, data) ?: error("Screen capture permission was not granted")
        projection = granted
        // Android 14 and newer throw if a virtual display is created before a callback is registered.
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopRecording()
                stopSelf()
            }
        }, handler)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return intArrayOf(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1)) to metrics.densityDpi
    }

    private fun beginRecording(resultCode: Int, data: Intent) {
        val (screen, density) = obtainProjection(resultCode, data)
        // Hardware H.264 encoders refuse many odd sizes (1640 wide is one). Pick a size this phone's
        // encoder says it supports, in steps of 16, before anything is created: a projection can
        // build only one virtual display, so there is no second try after a failed start().
        val (width, height) = encoderSize(screen[0], screen[1])
        val uri = createOutput(isVideo = true)
        outputUri = uri
        outputFd = contentResolver.openFileDescriptor(uri, "w") ?: error("Unable to open recording file")
        val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        recorder = media
        media.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        media.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        media.setVideoSize(width, height)
        media.setVideoFrameRate(30)
        media.setVideoEncodingBitRate((width * height * 5).coerceAtLeast(2_000_000))
        media.setOutputFile(outputFd!!.fileDescriptor)
        media.prepare()
        display = projection!!.createVirtualDisplay(
            "GameCore screen recorder", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, media.surface, null, handler
        )
        media.start()
        recordingSince = SystemClock.elapsedRealtime()
        toast("Recording started. Tap Record again to stop.")
    }

    private fun beginScreenshot(resultCode: Int, data: Intent) {
        val (size, density) = obtainProjection(resultCode, data)
        val width = size[0]
        val height = size[1]
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        var done = false
        reader.setOnImageAvailableListener({ source ->
            if (done) return@setOnImageAvailableListener
            val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            done = true
            try {
                val plane = image.planes[0]
                val pixelStride = plane.pixelStride
                val rowPadding = plane.rowStride - pixelStride * width
                val paddedWidth = width + rowPadding / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, width, height)
                padded.recycle()
                val uri = createOutput(isVideo = false)
                val stream = contentResolver.openOutputStream(uri, "w") ?: error("Unable to save the screenshot")
                stream.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
                contentResolver.update(uri, ContentValues().apply {
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
                toast("Screenshot saved to Pictures/GameCore")
            } catch (error: Throwable) {
                toast("Screenshot failed: ${describe(error)}", long = true)
            } finally {
                image.close()
                stopRecording()
                stopSelf()
            }
        }, handler)
        // Wait a moment so the consent dialog has left the screen and is not in the picture.
        handler.postDelayed({
            if (imageReader !== reader) return@postDelayed
            try {
                display = projection?.createVirtualDisplay(
                    "GameCore screenshot", width, height, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
                )
            } catch (error: Throwable) {
                toast("Screenshot failed: ${describe(error)}", long = true)
                stopRecording()
                stopSelf()
            }
        }, CAPTURE_DELAY_MS)
        handler.postDelayed({
            if (imageReader === reader) {
                toast("Screenshot failed: the phone sent no picture", long = true)
                stopRecording()
                stopSelf()
            }
        }, CAPTURE_DELAY_MS + 5000)
    }

    /** A width and height the phone's H.264 encoder supports, multiples of 16, at most 1920 on the long side. */
    private fun encoderSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val fit = minOf(1.0, 1920.0 / maxOf(screenWidth, screenHeight))
        val candidates = listOf(1.0, 0.75, 0.5).map { step ->
            align(screenWidth * fit * step) to align(screenHeight * fit * step)
        }
        val encoders = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) }
            }
        }.getOrDefault(emptyList())
        for ((w, h) in candidates) {
            val supported = encoders.any { info ->
                runCatching { info.getCapabilitiesForType("video/avc").videoCapabilities.isSizeSupported(w, h) }.getOrDefault(false)
            }
            if (supported) return w to h
        }
        return candidates.first()
    }

    private fun align(value: Double): Int = ((value.toInt() / 16) * 16).coerceAtLeast(16)

    private fun createOutput(isVideo: Boolean): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "GameCore_${System.currentTimeMillis()}." + if (isVideo) "mp4" else "png")
            put(MediaStore.MediaColumns.MIME_TYPE, if (isVideo) "video/mp4" else "image/png")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/GameCore")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return contentResolver.insert(collection, values) ?: error("Unable to create the capture file")
    }

    /** Removes the half-made video file after a failed start. */
    private fun discardRecording() {
        val uri = outputUri ?: return
        runCatching { contentResolver.delete(uri, null, null) }
        outputUri = null
    }

    private fun stopRecording() {
        val wasRecording = recordingSince != 0L
        recordingSince = 0L
        val stopped = runCatching { recorder?.stop() }.isSuccess
        runCatching { display?.release() }
        runCatching { recorder?.reset(); recorder?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        runCatching { outputFd?.close() }
        val uri = outputUri
        if (uri != null) {
            if (wasRecording && stopped) {
                runCatching {
                    contentResolver.update(uri, ContentValues().apply {
                        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null)
                }
                toast("Recording saved to Movies/GameCore")
            } else {
                // Stopped before the encoder had written anything usable.
                runCatching { contentResolver.delete(uri, null, null) }
                if (wasRecording) toast("The recording was too short to save", long = true)
            }
        }
        recorder = null
        display = null
        imageReader = null
        projection = null
        outputFd = null
        outputUri = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun describe(error: Throwable): String {
        val text = error.message?.takeIf { it.isNotBlank() }
        return (error.javaClass.simpleName + if (text != null) ": $text" else "").take(140)
    }

    private fun toast(message: String, long: Boolean = false) {
        handler.post {
            runCatching { Toast.makeText(applicationContext, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopRecording()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.gamecore.capture.START"
        const val ACTION_SCREENSHOT = "com.gamecore.capture.SCREENSHOT"
        const val ACTION_STOP = "com.gamecore.capture.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "gamecore_capture"
        private const val CAPTURE_DELAY_MS = 450L

        /** elapsedRealtime when a recording started, 0 when none is running. The overlay shows it. */
        @Volatile
        var recordingSince: Long = 0L
            private set
        private const val NOTIFICATION_ID = 7303
        private const val RESULT_CANCELED = 0
        private const val RESULT_OK = -1
    }
}
