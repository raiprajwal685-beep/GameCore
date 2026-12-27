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
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager

/** Video-only recording and single-frame screenshots, always behind system consent. */
class ScreenRecorderService : Service() {
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var outputUri: Uri? = null
    private var outputFd: ParcelFileDescriptor? = null
    private val handler by lazy { Handler(mainLooper) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecording()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START && intent?.action != ACTION_SCREENSHOT) return START_NOT_STICKY
        startRecordingForeground()
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, RESULT_CANCELED)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") (intent.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent)
        }
        if (resultCode != RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching {
            if (intent.action == ACTION_SCREENSHOT) beginScreenshot(resultCode, data)
            else beginRecording(resultCode, data)
        }.onFailure {
            stopRecording()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecordingForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "GameCore capture", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 7302, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder.setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("GameCore screen capture")
            .setContentText("Capture active. Tap Stop to finish.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPending).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIFICATION_ID, notification)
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
        val (size, density) = obtainProjection(resultCode, data)
        val width = size[0]; val height = size[1]
        outputUri = createOutput(isVideo = true)
        outputFd = contentResolver.openFileDescriptor(outputUri!!, "w") ?: error("Unable to open recording file")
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
    }

    private fun beginScreenshot(resultCode: Int, data: Intent) {
        val (size, density) = obtainProjection(resultCode, data)
        val width = size[0]; val height = size[1]
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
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
                contentResolver.openOutputStream(uri, "w")?.use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                } ?: error("Unable to save screenshot")
                bitmap.recycle()
                contentResolver.update(uri, ContentValues().apply {
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
            } finally {
                image.close()
                stopRecording()
                stopSelf()
            }
        }, handler)
        // Wait a moment so the consent dialog has left the screen and is not in the picture.
        handler.postDelayed({
            if (imageReader !== reader) return@postDelayed
            display = projection?.createVirtualDisplay(
                "GameCore screenshot", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
            )
        }, CAPTURE_DELAY_MS)
        handler.postDelayed({
            if (imageReader === reader) {
                // Some protected or secure app surfaces may intentionally produce a blank capture.
                runCatching { reader.acquireLatestImage()?.close() }
                stopRecording()
                stopSelf()
            }
        }, CAPTURE_DELAY_MS + 5000)
    }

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
        return contentResolver.insert(collection, values) ?: error("Unable to create capture file")
    }

    private fun stopRecording() {
        recordingSince = 0L
        runCatching { recorder?.stop() }
        runCatching { display?.release() }
        runCatching { recorder?.reset(); recorder?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        runCatching { outputFd?.close() }
        recorder = null
        display = null
        imageReader = null
        projection = null
        outputFd = null
        outputUri?.let { uri ->
            runCatching { contentResolver.update(uri, ContentValues().apply {
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) }
        }
        outputUri = null
        stopForeground(STOP_FOREGROUND_REMOVE)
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
