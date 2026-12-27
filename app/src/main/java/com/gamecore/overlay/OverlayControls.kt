package com.gamecore.overlay

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.gamecore.runtime.GameCoreSettings
import com.gamecore.monitoring.AndroidBatteryMonitor
import com.gamecore.monitoring.AndroidBatteryThermalMonitor
import com.gamecore.monitoring.AndroidMemoryMonitor
import com.gamecore.monitoring.MetricAvailability
import kotlin.math.roundToInt

/**
 * Everything the overlay layouts read or change. Telemetry is limited to sources Android
 * exposes to a normal app; FPS, CPU and GPU stay unavailable until a verified source exists.
 * System switches ask for the matching special access instead of failing silently.
 */
class OverlayControls(private val context: Context) {

    data class Snapshot(
        val batteryPercent: Int? = null,
        val charging: Boolean = false,
        val batteryTempC: Float? = null,
        val ramUsedFraction: Float? = null,
        val ramUsedGb: Float? = null
    )

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val batteryMonitor = AndroidBatteryMonitor(context)
    private val thermalMonitor = AndroidBatteryThermalMonitor(context)
    private val memoryMonitor = AndroidMemoryMonitor(context)

    fun snapshot(): Snapshot {
        val battery = runCatching { batteryMonitor.read() }.getOrNull()
        val thermal = runCatching { thermalMonitor.read() }.getOrNull()
        val memory = runCatching { memoryMonitor.read() }.getOrNull()
        var ramFraction: Float? = null
        var ramGb: Float? = null
        if (memory != null && memory.totalBytes > 0L) {
            val used = memory.totalBytes - memory.availableBytes
            ramFraction = used.toFloat() / memory.totalBytes.toFloat()
            ramGb = used / 1073741824f
        }
        val temp = if (thermal != null && thermal.availability == MetricAvailability.AVAILABLE) {
            thermal.temperatureCelsius
        } else {
            null
        }
        return Snapshot(
            batteryPercent = battery?.levelPercent?.takeIf { it >= 0 },
            charging = battery?.isCharging ?: false,
            batteryTempC = temp,
            ramUsedFraction = ramFraction,
            ramUsedGb = ramGb
        )
    }

    // Volume (music stream) ------------------------------------------------------------------

    fun volume(): Float {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return if (max > 0) audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max else 0f
    }

    fun setVolume(fraction: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val step = (fraction * max).roundToInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }

    // Brightness (needs "Modify system settings") ---------------------------------------------

    fun canWriteSettings(): Boolean = Settings.System.canWrite(context)

    fun brightness(): Float {
        val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        return raw.coerceIn(0, 255) / 255f
    }

    fun setBrightness(fraction: Float) {
        if (!canWriteSettings()) return
        val value = (fraction * 255f).roundToInt().coerceIn(1, 255)
        runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        }
    }

    fun requestWriteSettings() {
        openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS, true)
    }

    // Do Not Disturb (needs notification-policy access) ---------------------------------------

    fun hasDndAccess(): Boolean = notifications.isNotificationPolicyAccessGranted

    fun isDnd(): Boolean {
        val filter = notifications.currentInterruptionFilter
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    fun toggleDnd() {
        if (!hasDndAccess()) {
            openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, false)
            return
        }
        val target = if (isDnd()) {
            NotificationManager.INTERRUPTION_FILTER_ALL
        } else {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
        runCatching { notifications.setInterruptionFilter(target) }
    }

    // Vibration (ringer mode) -----------------------------------------------------------------

    fun isVibrate(): Boolean = audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE

    fun toggleVibrate() {
        val target = if (isVibrate()) AudioManager.RINGER_MODE_NORMAL else AudioManager.RINGER_MODE_VIBRATE
        runCatching { audio.ringerMode = target }
    }

    /** Label of the saved mode; it is changed from the overlay and applied to the running game. */
    fun selectedMode(): String? = runCatching { GameCoreSettings(context).load().selectedMode.label }.getOrNull()

    // Mute (music stream). Needs no special access. -----------------------------------------------

    private var mutedByUs = false

    fun isMuted(): Boolean = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

    fun toggleMute() {
        val mute = !isMuted()
        runCatching {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0
            )
        }
        mutedByUs = mute && isMuted()
    }

    // Flashlight (the torch needs no camera permission) ---------------------------------------------

    private val camera = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val torchId: String? = runCatching {
        camera.cameraIdList.firstOrNull { id ->
            val c = camera.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    }.getOrNull()

    @Volatile
    private var torch = false
    private var torchByUs = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) torch = enabled
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchId) torch = false
        }
    }

    init {
        if (torchId != null) runCatching { camera.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper())) }
    }

    fun hasTorch(): Boolean = torchId != null

    fun isTorchOn(): Boolean = torch

    /** Returns false when the phone has no flash or another app holds the camera. */
    fun toggleTorch(): Boolean {
        val id = torchId ?: return false
        val target = !torch
        val ok = runCatching { camera.setTorchMode(id, target) }.isSuccess
        if (ok) {
            torch = target
            torchByUs = target
        }
        return ok
    }

    // Rotation lock and maximum brightness (both need "Modify system settings") -------------------

    private var rotationBefore: Int? = null

    fun isRotationLocked(): Boolean =
        Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0

    /** Returns false (after opening the access screen) when the special access is missing. */
    fun toggleRotationLock(): Boolean {
        if (!canWriteSettings()) {
            requestWriteSettings()
            return false
        }
        val locked = isRotationLocked()
        if (rotationBefore == null) rotationBefore = if (locked) 0 else 1
        return runCatching {
            Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (locked) 1 else 0)
        }.isSuccess
    }

    private var brightnessBefore: Int? = null
    private var brightnessModeBefore: Int? = null

    fun isMaxBrightness(): Boolean = brightnessBefore != null

    fun toggleMaxBrightness(): Boolean {
        if (!canWriteSettings()) {
            requestWriteSettings()
            return false
        }
        val resolver = context.contentResolver
        return runCatching {
            if (brightnessBefore == null) {
                brightnessBefore = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                brightnessModeBefore = Settings.System.getInt(
                    resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                setBrightness(1f)
            } else {
                restoreBrightness()
            }
        }.isSuccess
    }

    private fun restoreBrightness() {
        val value = brightnessBefore ?: return
        val mode = brightnessModeBefore ?: Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        brightnessBefore = null
        brightnessModeBefore = null
        if (!canWriteSettings()) return
        runCatching {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        }
    }

    /**
     * Puts back whatever the tools changed: torch off, sound back on, brightness and rotation as
     * they were. Called when the overlay session ends, in the same spirit as the booster restore.
     */
    fun restoreTools() {
        val id = torchId
        if (torchByUs && id != null) runCatching { camera.setTorchMode(id, false) }
        torchByUs = false
        if (mutedByUs) {
            runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
            mutedByUs = false
        }
        restoreBrightness()
        val rotation = rotationBefore
        rotationBefore = null
        if (rotation != null && canWriteSettings()) {
            runCatching { Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, rotation) }
        }
    }

    /** Stops listening for torch changes. Call once when the service goes away. */
    fun release() {
        if (torchId != null) runCatching { camera.unregisterTorchCallback(torchCallback) }
    }

    private fun openSettings(action: String, withPackage: Boolean) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (withPackage) intent.data = Uri.parse("package:${context.packageName}")
        runCatching { context.startActivity(intent) }
    }

    companion object {
        private const val PREFS = "gamecore_overlay"
    }
}
