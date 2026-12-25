package com.gamecore.overlay

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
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

    /** Label of the mode picked on the dashboard; the booster applies it when a game is launched. */
    fun selectedMode(): String? = runCatching { GameCoreSettings(context).load().selectedMode.label }.getOrNull()

    // Small popups: only the preference is stored; the notification listener is not built yet -----

    fun popupsEnabled(): Boolean = prefs.getBoolean(KEY_POPUPS, false)

    fun togglePopups() {
        prefs.edit().putBoolean(KEY_POPUPS, !popupsEnabled()).apply()
    }

    private fun openSettings(action: String, withPackage: Boolean) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (withPackage) intent.data = Uri.parse("package:${context.packageName}")
        runCatching { context.startActivity(intent) }
    }

    companion object {
        private const val PREFS = "gamecore_overlay"
        private const val KEY_POPUPS = "small_popups"
    }
}
