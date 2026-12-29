package com.gamecore.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.gamecore.overlay.GameOverlayService
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Local-only runtime foundation. Device controls are capability-gated; this
 * module never disables Android/vendor thermal protection or writes clock nodes.
 */
enum class GameMode(val label: String) {
    OVERCLOCK("Overclock"), DIABLO("Diablo"), PERFORMANCE("Performance"),
    STANDARD("Standard"), POWER_SAVER("Power Saver"), ULTRA_POWER_SAVER("Ultra Power Saver")
}

enum class OverlayStyle(val label: String) {
    CORE("Core Mode"), COMPACT("Compact"), X_MODE("X Mode"), NOSTALGIA("Nostalgia")
}

data class TemperatureReading(val source: String, val celsius: Float)
data class DeviceTelemetry(
    val cpuUsagePercent: Int?,
    val ramUsedMb: Long,
    val ramTotalMb: Long,
    val batteryPercent: Int?,
    val batteryTemperatureC: Float?,
    val temperatures: List<TemperatureReading>,
    val androidThermalStatus: Int?,
    val fps: Float? = null,
    val gpuUsagePercent: Int? = null,
    val pingMs: Long? = null
)

data class GameCorePreferences(
    val selectedMode: GameMode = GameMode.STANDARD,
    val overlayStyle: OverlayStyle = OverlayStyle.CORE,
    val overlayEnabled: Boolean = true,
    val showFps: Boolean = true,
    val showCpu: Boolean = true,
    val showGpu: Boolean = true,
    val showRam: Boolean = true,
    val showTemperature: Boolean = true,
    val showBattery: Boolean = true,
    val overlayOpacity: Float = 0.92f,
    val overlayScale: Float = 1f,
    val vibrationOnAlerts: Boolean = true,
    val doNotDisturbShortcut: Boolean = false,
    val autoLaunchOverlay: Boolean = true,
    val warningTemperatureC: Int = 45
)

class GameCoreSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("gamecore_settings", Context.MODE_PRIVATE)

    fun load(): GameCorePreferences = GameCorePreferences(
        selectedMode = enumValue(prefs.getString("mode", null), GameMode.STANDARD),
        overlayStyle = enumValue(prefs.getString("style", null), OverlayStyle.CORE),
        overlayEnabled = prefs.getBoolean("overlay", true),
        showFps = prefs.getBoolean("fps", true),
        showCpu = prefs.getBoolean("cpu", true),
        showGpu = prefs.getBoolean("gpu", true),
        showRam = prefs.getBoolean("ram", true),
        showTemperature = prefs.getBoolean("temp", true),
        showBattery = prefs.getBoolean("battery", true),
        overlayOpacity = prefs.getFloat("opacity", .92f).coerceIn(.35f, 1f),
        overlayScale = prefs.getFloat("scale", 1f).coerceIn(.7f, 1.5f),
        vibrationOnAlerts = prefs.getBoolean("vibration", true),
        doNotDisturbShortcut = prefs.getBoolean("dnd", false),
        autoLaunchOverlay = prefs.getBoolean("auto_overlay", true),
        warningTemperatureC = prefs.getInt("warning_temp", 45).coerceIn(40, 55)
    )

    fun save(value: GameCorePreferences) {
        prefs.edit()
            .putString("mode", value.selectedMode.name)
            .putString("style", value.overlayStyle.name)
            .putBoolean("overlay", value.overlayEnabled)
            .putBoolean("fps", value.showFps)
            .putBoolean("cpu", value.showCpu)
            .putBoolean("gpu", value.showGpu)
            .putBoolean("ram", value.showRam)
            .putBoolean("temp", value.showTemperature)
            .putBoolean("battery", value.showBattery)
            .putFloat("opacity", value.overlayOpacity.coerceIn(.35f, 1f))
            .putFloat("scale", value.overlayScale.coerceIn(.7f, 1.5f))
            .putBoolean("vibration", value.vibrationOnAlerts)
            .putBoolean("dnd", value.doNotDisturbShortcut)
            .putBoolean("auto_overlay", value.autoLaunchOverlay)
            .putInt("warning_temp", value.warningTemperatureC.coerceIn(40, 55))
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumValue(raw: String?, fallback: T): T =
        if (raw == null) fallback else runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
}

data class AccessSnapshot(val rootAvailable: Boolean, val shizukuInstalled: Boolean, val shizukuBinderAlive: Boolean, val shizukuPermissionGranted: Boolean) {
    val hasElevatedAccess: Boolean get() = rootAvailable || (shizukuBinderAlive && shizukuPermissionGranted)
}

object AccessManager {
    fun checkRoot(): Boolean = runCatching {
        val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor() == 0 && output.contains("uid=0")
    }.getOrDefault(false)

    fun check(context: Context): AccessSnapshot {
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= 33) context.packageManager.getPackageInfo("moe.shizuku.privileged.api", PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        }.isSuccess
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val permission = alive && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        return AccessSnapshot(checkRoot(), installed, alive, permission)
    }

    fun requestShizukuPermission(requestCode: Int = 4102): Boolean {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return false
        if (runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)) return true
        return runCatching { Shizuku.requestPermission(requestCode); true }.getOrDefault(false)
    }
}

object TelemetryReader {
    private val previousCpuTotal = AtomicLong(-1)
    private val previousCpuIdle = AtomicLong(-1)

    fun read(context: Context): DeviceTelemetry {
        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        activity.getMemoryInfo(memory)
        val totalMb = memory.totalMem / 1024 / 1024
        val usedMb = (memory.totalMem - memory.availMem).coerceAtLeast(0) / 1024 / 1024
        val battery = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else null
        val batteryTemp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.let { if (it >= 0) it / 10f else null }
        val temps = readThermalZones()
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= 29) runCatching { power.currentThermalStatus }.getOrNull() else null
        return DeviceTelemetry(readCpuUsage(), usedMb, totalMb, batteryPct, batteryTemp, temps, thermal)
    }

    private fun readCpuUsage(): Int? = runCatching {
        val fields = File("/proc/stat").bufferedReader().use { it.readLine().trim().split(Regex("\\s+")) }
        val values = fields.drop(1).map { it.toLong() }
        val idle = values[3] + (values.getOrNull(4) ?: 0L)
        val total = values.sum()
        val oldTotal = previousCpuTotal.getAndSet(total)
        val oldIdle = previousCpuIdle.getAndSet(idle)
        if (oldTotal < 0 || total <= oldTotal) null
        else (((total - oldTotal - (idle - oldIdle)).toFloat() / (total - oldTotal)) * 100f).roundToInt().coerceIn(0, 100)
    }.getOrNull()

    private fun readThermalZones(): List<TemperatureReading> = runCatching {
        File("/sys/class/thermal").listFiles().orEmpty()
            .filter { it.name.startsWith("thermal_zone") }
            .mapNotNull { zone ->
                val raw = runCatching { File(zone, "temp").readText().trim().toFloat() }.getOrNull() ?: return@mapNotNull null
                val c = if (raw > 1000f) raw / 1000f else raw
                if (c !in -20f..150f) return@mapNotNull null
                val type = runCatching { File(zone, "type").readText().trim() }.getOrDefault(zone.name)
                TemperatureReading(type.ifBlank { zone.name }, c)
            }.distinctBy { it.source to it.celsius }
    }.getOrDefault(emptyList())
}

/** 45°C is an early warning only; Android/vendor thermal status remains authoritative. */
data class ThermalDecision(val warning: Boolean, val reducePerformance: Boolean, val reason: String?)
object ThermalGuard {
    fun evaluate(reading: DeviceTelemetry, warningAtC: Int = 45): ThermalDecision {
        val hottest = (reading.temperatures.map { it.celsius } + listOfNotNull(reading.batteryTemperatureC)).maxOrNull()
        val androidStatus = reading.androidThermalStatus ?: 0
        val warning = hottest != null && hottest >= warningAtC
        val throttling = androidStatus >= PowerManager.THERMAL_STATUS_MODERATE
        val critical = androidStatus >= PowerManager.THERMAL_STATUS_SEVERE
        val reason = when {
            critical -> "Android reports a severe thermal condition"
            throttling -> "Android thermal management reports elevated heat"
            warning -> "A temperature sensor crossed the early-warning threshold"
            else -> null
        }
        return ThermalDecision(warning || throttling, throttling || critical, reason)
    }
}

data class ModePolicy(val mode: GameMode, val requiresRoot: Boolean, val requiresSystemAccess: Boolean, val description: String)
object PerformanceProfiles {
    fun policy(mode: GameMode): ModePolicy = when (mode) {
        GameMode.OVERCLOCK -> ModePolicy(mode, true, false, "Aggressive performance request; vendor thermal protection remains enabled.")
        GameMode.DIABLO -> ModePolicy(mode, true, false, "Balanced high-performance profile; device limits and thermal protection remain enabled.")
        GameMode.PERFORMANCE -> ModePolicy(mode, false, true, "Use supported Android game and system APIs.")
        GameMode.STANDARD -> ModePolicy(mode, false, false, "Default device behavior.")
        GameMode.POWER_SAVER -> ModePolicy(mode, false, true, "Use supported Android battery and game controls.")
        GameMode.ULTRA_POWER_SAVER -> ModePolicy(mode, false, true, "Prioritize battery life and reduce GameCore background work.")
    }
    fun canActivate(mode: GameMode, access: AccessSnapshot): Boolean = when (mode) {
        GameMode.OVERCLOCK, GameMode.DIABLO -> access.rootAvailable
        GameMode.PERFORMANCE, GameMode.POWER_SAVER, GameMode.ULTRA_POWER_SAVER -> access.hasElevatedAccess
        GameMode.STANDARD -> true
    }
}

/** Launchable apps can be selected locally; game classification is user-confirmed. */
data class LaunchableApp(val packageName: String, val label: String)
object GameLibrary {
    fun installedLaunchableApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
                LaunchableApp(packageName, info.loadLabel(pm).toString())
            }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }
    fun setGame(context: Context, packageName: String, isGame: Boolean) {
        context.getSharedPreferences("gamecore_games", Context.MODE_PRIVATE)
            .edit().putBoolean(packageName, isGame).apply()
    }
    fun isGame(context: Context, packageName: String): Boolean =
        context.getSharedPreferences("gamecore_games", Context.MODE_PRIVATE).getBoolean(packageName, false)
}

class GameSessionTracker {
    private var startedAt: Long? = null
    fun start(now: Long = System.currentTimeMillis()) { if (startedAt == null) startedAt = now }
    fun stop(now: Long = System.currentTimeMillis()): Long {
        val start = startedAt ?: return 0L
        startedAt = null
        return (now - start).coerceAtLeast(0L)
    }
    fun elapsed(now: Long = System.currentTimeMillis()): Long? = startedAt?.let { (now - it).coerceAtLeast(0L) }
    val isRunning: Boolean get() = startedAt != null
}

class QuickTools {
    private var stopwatchStarted: Long? = null
    private var accumulated = 0L
    var counter: Int = 0
        private set
    fun incrementCounter() { counter++ }
    fun resetCounter() { counter = 0 }
    fun startStopwatch(now: Long = System.currentTimeMillis()) { if (stopwatchStarted == null) stopwatchStarted = now }
    fun pauseStopwatch(now: Long = System.currentTimeMillis()) {
        stopwatchStarted?.let { accumulated += (now - it).coerceAtLeast(0L) }
        stopwatchStarted = null
    }
    fun resetStopwatch() { stopwatchStarted = null; accumulated = 0L }
    fun stopwatchElapsed(now: Long = System.currentTimeMillis()): Long =
        accumulated + (stopwatchStarted?.let { (now - it).coerceAtLeast(0L) } ?: 0L)
}

object OverlayController {
    fun hasPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Opens GameCore's own "display over other apps" page, not the generic app list. */
    fun requestPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /** True while the overlay service is alive in this process. */
    fun isRunning(): Boolean = GameOverlayService.running

    /**
     * Starts the overlay as a foreground service so Android keeps it alive over a game. With a
     * [gamePackage] it also starts the booster session for that game, which works without the
     * overlay permission too (the overlay just stays hidden).
     */
    fun start(context: Context, gamePackage: String? = null, armOnly: Boolean = false): Boolean {
        if (gamePackage == null && !hasPermission(context)) return false
        val intent = Intent(context, GameOverlayService::class.java)
        if (gamePackage != null) intent.putExtra(GameOverlayService.EXTRA_GAME_PACKAGE, gamePackage)
        if (armOnly) intent.putExtra(GameOverlayService.EXTRA_ARM_ONLY, true)
        return runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
    }

    /**
     * Starts the overlay waiting for a game, with nothing on screen. Used when GameCore opens and
     * the OVERLAY switch is on, so the next game the person opens gets the overlay.
     */
    fun arm(context: Context): Boolean = start(context, armOnly = true)

    /** The OVERLAY switch: remembered, so it also decides whether GameCore arms itself when it opens. */
    fun setAuto(context: Context, on: Boolean) {
        val settings = GameCoreSettings(context)
        settings.save(settings.load().copy(autoLaunchOverlay = on))
    }

    /** Closes the overlay and restores whatever the booster changed. */
    fun stop(context: Context) {
        val intent = Intent(context, GameOverlayService::class.java).setAction(GameOverlayService.ACTION_STOP)
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }
}

/** PiP is the supported floating-window mechanism for GameCore's own activity. */
object FloatingWindowSupport {
    fun isPictureInPictureAvailable(): Boolean = Build.VERSION.SDK_INT >= 26
    fun canDrawOverApps(context: Context): Boolean = Settings.canDrawOverlays(context)
}
