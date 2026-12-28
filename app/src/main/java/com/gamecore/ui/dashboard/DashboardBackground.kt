package com.gamecore.ui.dashboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.ExifInterface
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** A picked picture or video, already copied into GameCore's private storage. */
data class BackgroundMedia(val file: File, val isVideo: Boolean)

/**
 * Custom dashboard backgrounds. One can be set for all games and one for each game; a game's own
 * takes priority. Picked files are copied into app-private storage, so they keep working if the
 * original is moved or deleted, and nothing else on the phone is read or kept.
 */
class DashboardBackgrounds(private val context: Context) {
    private val prefs = context.getSharedPreferences("gamecore_backgrounds", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "backgrounds")

    private class TooLarge : Exception()

    private fun gameKey(packageName: String) = KEY_GAME + packageName

    private fun mediaFor(key: String): BackgroundMedia? {
        val stored = prefs.getString(key, null) ?: return null
        val file = File(dir, stored.substringAfter(':'))
        return if (file.isFile) BackgroundMedia(file, stored.startsWith("video:")) else null
    }

    /** What to show for [packageName]: its own background, else the all-games one, else null. */
    fun resolve(packageName: String?): BackgroundMedia? =
        (packageName?.let { mediaFor(gameKey(it)) }) ?: mediaFor(KEY_ALL)

    fun hasOwn(packageName: String?): Boolean = packageName != null && mediaFor(gameKey(packageName)) != null

    fun hasAll(): Boolean = mediaFor(KEY_ALL) != null

    /**
     * Copies the picked file in and makes it the background for [packageName], or for all games
     * when that is null. Returns null on success or a short reason. Blocking: call off the main thread.
     */
    fun set(packageName: String?, uri: Uri): String? {
        val resolver = context.contentResolver
        val type = resolver.getType(uri).orEmpty()
        val isVideo = type.startsWith("video/")
        if (!isVideo && !type.startsWith("image/")) return "Pick a picture or a video"
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: if (isVideo) "mp4" else "jpg"
        dir.mkdirs()
        val target = File(dir, UUID.randomUUID().toString() + "." + extension)
        try {
            val input = resolver.openInputStream(uri) ?: return "Could not open that file"
            var total = 0L
            input.use { source ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_BYTES) throw TooLarge()
                        out.write(buffer, 0, read)
                    }
                }
            }
        } catch (e: TooLarge) {
            target.delete()
            return "That file is over 250 MB"
        } catch (e: Exception) {
            target.delete()
            return "Could not copy that file"
        }
        val key = if (packageName == null) KEY_ALL else gameKey(packageName)
        val previous = prefs.getString(key, null)
        prefs.edit().putString(key, (if (isVideo) "video:" else "image:") + target.name).apply()
        previous?.let { File(dir, it.substringAfter(':')).delete() }
        return null
    }

    fun clear(packageName: String?) {
        val key = if (packageName == null) KEY_ALL else gameKey(packageName)
        val previous = prefs.getString(key, null)
        prefs.edit().remove(key).apply()
        previous?.let { File(dir, it.substringAfter(':')).delete() }
    }

    private companion object {
        const val KEY_ALL = "all"
        const val KEY_GAME = "game:"
        const val MAX_BYTES = 250L * 1024L * 1024L
    }
}

/** Decodes a picture no larger than about [maxEdge] px on its long side, upright. Blocking. */
fun decodeBackgroundImage(file: File, maxEdge: Int = 2048): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
    val orientation = runCatching {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (degrees == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/**
 * Muted, looping video that fills its bounds the way a wallpaper does (centre crop). It pauses
 * while the screen is not visible so it does not decode frames in the background.
 */
class LoopingVideoView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var path: String? = null
    private var videoW = 0
    private var videoH = 0

    /** Called on the main thread when the file cannot be played. */
    var onFailed: (() -> Unit)? = null

    init {
        surfaceTextureListener = this
    }

    fun play(file: File) {
        if (path == file.path) return
        path = file.path
        if (isAvailable) start()
    }

    private fun start() {
        release()
        val source = path ?: return
        val texture = surfaceTexture ?: return
        val target = Surface(texture)
        surface = target
        val media = MediaPlayer()
        try {
            media.setDataSource(source)
            media.setSurface(target)
            media.isLooping = true
            media.setVolume(0f, 0f)
            media.setOnVideoSizeChangedListener { _, w, h ->
                videoW = w
                videoH = h
                applyCrop()
            }
            media.setOnPreparedListener { if (windowVisibility == View.VISIBLE) it.start() }
            media.setOnErrorListener { _, _, _ ->
                release()
                onFailed?.invoke()
                true
            }
            media.prepareAsync()
            player = media
        } catch (e: Exception) {
            runCatching { media.release() }
            target.release()
            surface = null
            onFailed?.invoke()
        }
    }

    private fun release() {
        player?.let { current ->
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        player = null
        surface?.release()
        surface = null
    }

    private fun applyCrop() {
        if (videoW <= 0 || videoH <= 0 || width <= 0 || height <= 0) return
        val scale = maxOf(width.toFloat() / videoW, height.toFloat() / videoH)
        val matrix = Matrix()
        matrix.setScale(scale * videoW / width, scale * videoH / height, width / 2f, height / 2f)
        setTransform(matrix)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyCrop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        runCatching { if (visibility == View.VISIBLE) player?.start() else player?.pause() }
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (path != null) start()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = applyCrop()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        release()
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}

/** The dashboard backdrop: the picture or video, cross-fading when it changes. Draws nothing for null. */
@Composable
fun BackgroundMediaLayer(media: BackgroundMedia?, modifier: Modifier = Modifier) {
    Crossfade(targetState = media, animationSpec = tween(450), modifier = modifier, label = "dashboardBackground") { shown ->
        if (shown == null) {
            Box(Modifier.fillMaxSize())
        } else if (shown.isVideo) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    LoopingVideoView(ctx).also { view ->
                        view.onFailed = {
                            Toast.makeText(ctx, "This video can't be played on this phone", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                update = { view -> view.play(shown.file) }
            )
        } else {
            val bitmap by produceState<ImageBitmap?>(initialValue = null, shown.file) {
                value = withContext(Dispatchers.IO) { decodeBackgroundImage(shown.file)?.asImageBitmap() }
            }
            bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
    }
}
