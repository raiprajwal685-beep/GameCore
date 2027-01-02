package com.gamecore.booster

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Process
import com.gamecore.core.shizuku.ShizukuController
import com.gamecore.runtime.AccessManager
import com.gamecore.runtime.GameMode

/**
 * Game session booster. Every action is optional, reports what it really did, and is undone when
 * the session ends. State is stored on disk so a session that dies with the app is restored the
 * next time GameCore starts.
 *
 * What it does: Do Not Disturb (needs system access), trimming cached background apps (measured
 * before and after), Android's own per-game Game Mode (needs Shizuku or root, Android 12+), and, in
 * Diablo and Overclock with root only, raising the CPU and GPU minimum clock and the screen refresh
 * rate (see [ClockTuning]: recorded first, read back, released when the phone gets hot, restored at
 * the end).
 * What it does not do: raise a clock ceiling, go past the phone's stock top clock, bypass thermal
 * limits, or claim a speed-up it did not measure.
 */
class BoosterEngine(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    data class Options(
        val trimMemory: Boolean = true,
        val gameMode: Boolean = true,
        val doNotDisturb: Boolean = false
    )

    fun options(): Options = Options(
        trimMemory = prefs.getBoolean(OPT_MEMORY, true),
        gameMode = prefs.getBoolean(OPT_GAME_MODE, true),
        doNotDisturb = prefs.getBoolean(OPT_DND, false)
    )

    fun saveOptions(options: Options) {
        prefs.edit()
            .putBoolean(OPT_MEMORY, options.trimMemory)
            .putBoolean(OPT_GAME_MODE, options.gameMode)
            .putBoolean(OPT_DND, options.doNotDisturb)
            .apply()
    }

    fun protectedPackages(): Set<String> = prefs.getStringSet(PROTECTED, null)?.toSet() ?: emptySet()

    fun setProtectedPackages(packages: Set<String>) {
        prefs.edit().putStringSet(PROTECTED, HashSet(packages)).apply()
    }

    fun isActive(): Boolean = prefs.getBoolean(ACTIVE, false)

    fun activePackage(): String? = if (isActive()) prefs.getString(PACKAGE, null) else null

    fun startedAt(): Long = prefs.getLong(STARTED, 0L)

    /** Blocking. Call from a worker thread. */
    @Synchronized
    fun start(gamePackage: String, mode: GameMode): BoostReport {
        if (isActive() || pendingRestore()) stop()
        val options = options()
        val state = prefs.edit()
        val steps = ArrayList<BoostStep>()
        steps.add(doNotDisturbStep(options, state))
        steps.add(if (options.trimMemory) memoryStep() else BoostStep(MEMORY, StepStatus.SKIPPED, "off in booster options"))
        steps.add(gameModeStep(options, mode, gamePackage, state))
        steps.addAll(clockSteps(mode))
        val report = BoostReport(gamePackage, mode, steps)
        state.putBoolean(ACTIVE, true)
            .putString(PACKAGE, gamePackage)
            .putInt(PID, Process.myPid())
            .putLong(STARTED, System.currentTimeMillis())
            .putString(LAST_START, report.details())
            .remove(LAST_STOP)
            .apply()
        return report
    }

    /** What the last session did and undid, for the Booster screen. Null before the first session. */
    fun lastReport(): String? {
        val started = prefs.getString(LAST_START, null) ?: return null
        val restored = prefs.getString(LAST_STOP, null)
        return if (restored == null) {
            "Applied\n$started"
        } else {
            "Applied\n$started\n\nRestored\n$restored"
        }
    }

    /**
     * Applies a different performance mode to the session that is running right now, from the
     * overlay. Only the Game Mode step is redone (the memory trim and Do Not Disturb are one-off
     * session actions). The restore bookkeeping stays correct: Standard hands the game back to the
     * system default and clears the pending reset, any other mode records it so [stop] undoes it.
     *
     * Returns null when no session is running, so the caller only saves the mode for the next
     * launch. Blocking. Call from a worker thread.
     */
    @Synchronized
    fun changeMode(mode: GameMode): BoostReport? {
        val pkg = activePackage() ?: return null
        val options = options()
        val state = prefs.edit()
        val steps = ArrayList<BoostStep>()
        if (mode == GameMode.STANDARD && options.gameMode) {
            if (prefs.getBoolean(GM_SET, false)) {
                val step = restoreGameMode(pkg)
                steps.add(step)
                if (step.status == StepStatus.APPLIED) state.remove(GM_SET)
            } else {
                steps.add(BoostStep(GAME_MODE, StepStatus.SKIPPED, "Standard keeps the system default"))
            }
        } else {
            steps.add(gameModeStep(options, mode, pkg, state))
        }
        steps.addAll(clockSteps(mode))
        state.apply()
        return BoostReport(pkg, mode, steps)
    }

    /** One-off memory trim, used by the overlay Boost button. Blocking: worker thread only. */
    fun boostNow(): BoostReport = BoostReport(activePackage(), null, listOf(memoryStep()))

    /** The clock minimums GameCore wrote and has not yet put back: file, value before, value set. */
    fun savedClocks(): List<ClockTuning.Saved> = ClockTuning.decode(prefs.getString(CLOCK_SNAP, null))

    /**
     * Undoes everything start() changed. Blocking. Call from a worker thread. If Game Mode could
     * not be reset (no Shizuku or root right now) the reset stays pending and is retried by
     * [recoverStale] on the next app start, because Android keeps that setting per game.
     */
    @Synchronized
    fun stop(): BoostReport {
        val pkg = prefs.getString(PACKAGE, null)
        val steps = ArrayList<BoostStep>()
        val edit = prefs.edit().remove(ACTIVE).remove(PID).remove(STARTED)
        if (prefs.getBoolean(DND_SET, false)) {
            steps.add(restoreDoNotDisturb())
            edit.remove(DND_SET).remove(DND_BEFORE)
        }
        if (prefs.getBoolean(CLOCKS_SET, false)) steps.add(restoreClocks())
        if (prefs.getBoolean(RR_SET, false)) steps.add(restoreRefresh())
        if (prefs.getBoolean(GM_SET, false) && pkg != null) {
            val step = restoreGameMode(pkg)
            steps.add(step)
            if (step.status == StepStatus.APPLIED) edit.remove(GM_SET).remove(PACKAGE)
        } else {
            edit.remove(GM_SET).remove(PACKAGE)
        }
        val report = BoostReport(pkg, null, steps)
        if (steps.isNotEmpty()) edit.putString(LAST_STOP, report.details())
        edit.apply()
        return report
    }

    /**
     * Restores a session left behind by a process that no longer exists, or retries a Game Mode
     * reset that failed earlier. Blocking.
     */
    fun recoverStale(): BoostReport? {
        val staleSession = isActive() && prefs.getInt(PID, -1) != Process.myPid()
        val pendingReset = !isActive() && pendingRestore()
        return if (staleSession || pendingReset) stop() else null
    }

    private fun pendingRestore(): Boolean =
        prefs.getBoolean(GM_SET, false) || prefs.getBoolean(CLOCKS_SET, false) || prefs.getBoolean(RR_SET, false)

    // Clocks and refresh rate (root only) -------------------------------------------------------------

    /** True while the CPU and GPU minimum clocks are raised. Cheap; safe on any thread. */
    fun clocksPinned(): Boolean = prefs.getBoolean(CLOCKS_SET, false)

    /**
     * Diablo and Overclock raise the clock floors and the refresh rate (root only). Any other mode
     * puts back whatever an earlier mode raised, and says nothing when there was nothing to put back.
     */
    private fun clockSteps(mode: GameMode): List<BoostStep> {
        val level = when (mode) {
            GameMode.OVERCLOCK -> ClockTuning.Level.OVERCLOCK
            GameMode.DIABLO -> ClockTuning.Level.DIABLO
            else -> {
                val undo = ArrayList<BoostStep>()
                if (prefs.getBoolean(CLOCKS_SET, false)) undo.add(restoreClocks())
                if (prefs.getBoolean(RR_SET, false)) undo.add(restoreRefresh())
                return undo
            }
        }
        if (!rootAvailable()) {
            return listOf(
                BoostStep(
                    CLOCKS,
                    StepStatus.SKIPPED,
                    "needs root; Shizuku cannot write CPU or GPU clocks, so only Game Mode performance was requested"
                )
            )
        }
        return listOf(raiseClocks(level), raiseRefresh())
    }

    @Synchronized
    private fun raiseClocks(level: ClockTuning.Level): BoostStep {
        // Switching between Diablo and Overclock starts again from the phone's own values.
        if (prefs.getBoolean(CLOCKS_SET, false)) restoreClocks()
        val probe = ClockTuning.runRoot(ClockTuning.PROBE_SCRIPT)
        if (!probe.ok) return BoostStep(CLOCKS, StepStatus.FAILED, "could not read the frequency files: " + probe.text.trim().take(80))
        val plan = ClockTuning.plan(ClockTuning.parseInventory(probe.text), level)
        if (plan.writes.isEmpty()) return BoostStep(CLOCKS, StepStatus.SKIPPED, plan.notes.joinToString("; "))
        val script = ClockTuning.applyScript(plan.writes)
            ?: return BoostStep(CLOCKS, StepStatus.FAILED, "a path failed the safety check, nothing was written")
        // Record the originals first: if the app dies half-way, the next start can still put them back.
        val saved = ClockTuning.merge(ClockTuning.decode(prefs.getString(CLOCK_SNAP, null)), plan.writes)
        prefs.edit().putString(CLOCK_SNAP, ClockTuning.encode(saved)).putBoolean(CLOCKS_SET, true).commit()
        val run = ClockTuning.runRoot(script)
        val outcomes = ClockTuning.parseOutcomes(plan.writes, run.text)
        if (outcomes.none { it.accepted }) {
            val undo = restoreClocks()
            return BoostStep(
                CLOCKS,
                StepStatus.FAILED,
                "the kernel did not accept the new minimums (" + outcomes.joinToString(", ") {
                    it.write.domain + " reads " + (it.now?.let { v -> ClockTuning.mhz(v, it.write.unit) } ?: "nothing")
                } + "); " + undo.detail
            )
        }
        val detail = outcomes.joinToString("; ") {
            it.write.domain + " " + ClockTuning.mhz(it.write.before, it.write.unit) + " -> " +
                (if (it.accepted) ClockTuning.mhz(it.now ?: it.write.value, it.write.unit) + " (read back)"
                else "refused, reads " + (it.now?.let { v -> ClockTuning.mhz(v, it.write.unit) } ?: "nothing"))
        }
        val skipped = plan.notes.filter { n -> plan.writes.none { w -> n.startsWith(w.domain) } }
        return BoostStep(
            CLOCKS,
            StepStatus.APPLIED,
            "root, minimum clock raised: " + detail +
                (if (skipped.isNotEmpty()) "; " + skipped.joinToString("; ") else "") +
                ". The ceilings and the thermal limits stay as they are; released early if the phone gets hot"
        )
    }

    @Synchronized
    private fun restoreClocks(): BoostStep {
        val saved = ClockTuning.decode(prefs.getString(CLOCK_SNAP, null))
        if (saved.isEmpty()) {
            prefs.edit().remove(CLOCKS_SET).remove(CLOCK_SNAP).commit()
            return BoostStep(CLOCKS, StepStatus.SKIPPED, "nothing was recorded to put back")
        }
        if (!rootAvailable()) {
            return BoostStep(
                CLOCKS,
                StepStatus.FAILED,
                "no root to put the clocks back; they reset at the next restart and GameCore retries at its next start"
            )
        }
        val script = ClockTuning.restoreScript(saved)
            ?: return BoostStep(CLOCKS, StepStatus.FAILED, "the saved record failed the safety check, left as it is")
        val run = ClockTuning.runRoot(script)
        val results = ClockTuning.restored(saved, run.text)
        val failed = results.count { !it.second }
        if (failed == 0) {
            prefs.edit().remove(CLOCKS_SET).remove(CLOCK_SNAP).commit()
            return BoostStep(CLOCKS, StepStatus.APPLIED, "minimum clocks back to the phone's own values (" + saved.size + " files, read back)")
        }
        return BoostStep(CLOCKS, StepStatus.FAILED, "$failed of ${saved.size} clock files did not read back, retried at the next start")
    }

    @Synchronized
    private fun raiseRefresh(): BoostStep {
        if (prefs.getBoolean(RR_SET, false)) {
            return BoostStep(REFRESH, StepStatus.APPLIED, "already set to " + prefs.getInt(RR_VALUE, 0) + " Hz")
        }
        val probe = ClockTuning.runRoot(ClockTuning.REFRESH_PROBE)
        if (!probe.ok) return BoostStep(REFRESH, StepStatus.FAILED, "could not read the screen modes: " + probe.text.trim().take(80))
        val read = ClockTuning.parseRefreshProbe(probe.text)
        val target = ClockTuning.refreshTarget(read.rates)
            ?: return BoostStep(
                REFRESH,
                StepStatus.SKIPPED,
                if (read.rates.isEmpty()) "the screen modes could not be read" else "this screen goes up to " + read.rates.max() + " Hz, nothing above 90 Hz to switch to"
            )
        val peak = read.peak?.toFloatOrNull()
        val low = read.min?.toFloatOrNull()
        if (peak != null && low != null && peak >= target - 0.5f && low >= target - 0.5f) {
            return BoostStep(REFRESH, StepStatus.SKIPPED, "already set to $target Hz")
        }
        val script = ClockTuning.refreshApplyScript(target)
            ?: return BoostStep(REFRESH, StepStatus.FAILED, "rejected by the safety check")
        prefs.edit()
            .putString(RR_PEAK_BEFORE, read.peak ?: "null")
            .putString(RR_MIN_BEFORE, read.min ?: "null")
            .putInt(RR_VALUE, target)
            .putBoolean(RR_SET, true)
            .commit()
        val run = ClockTuning.runRoot(script)
        if (!ClockTuning.refreshApplied(run.text, target)) {
            val undo = restoreRefresh()
            return BoostStep(REFRESH, StepStatus.FAILED, "Android did not accept $target Hz; " + undo.detail)
        }
        return BoostStep(
            REFRESH,
            StepStatus.APPLIED,
            "$target Hz asked for (screen supports " + read.rates.joinToString("/") + " Hz). " +
                "Some phone makers have their own refresh menu that can override it. Android can only limit a game's frame rate, so the game's own FPS setting decides how high it renders"
        )
    }

    @Synchronized
    private fun restoreRefresh(): BoostStep {
        val rate = prefs.getInt(RR_VALUE, 0)
        val peakBefore = prefs.getString(RR_PEAK_BEFORE, null)
        val minBefore = prefs.getString(RR_MIN_BEFORE, null)
        val clear = { prefs.edit().remove(RR_SET).remove(RR_VALUE).remove(RR_PEAK_BEFORE).remove(RR_MIN_BEFORE).commit() }
        if (!rootAvailable()) {
            return BoostStep(REFRESH, StepStatus.FAILED, "no root to put the refresh rate back, retried at the next start")
        }
        // If the person changed it themselves during the game, leave their choice alone.
        val now = ClockTuning.runRoot(ClockTuning.REFRESH_PROBE)
        if (now.ok && rate > 0 && !ClockTuning.refreshApplied(now.text, rate)) {
            clear()
            return BoostStep(REFRESH, StepStatus.SKIPPED, "you changed the refresh rate during the game, left as it is")
        }
        val script = ClockTuning.refreshRestoreScript(peakBefore, minBefore)
            ?: return BoostStep(REFRESH, StepStatus.FAILED, "the saved values failed the safety check, left as they are")
        val run = ClockTuning.runRoot(script)
        if (rate > 0 && ClockTuning.refreshApplied(run.text, rate)) {
            return BoostStep(REFRESH, StepStatus.FAILED, "the refresh rate did not go back, retried at the next start")
        }
        clear()
        return BoostStep(REFRESH, StepStatus.APPLIED, "refresh rate back to what it was")
    }

    /**
     * Called every few seconds by the overlay while the clocks are raised. Puts them back when the
     * battery is hot or Android reports thermal throttling, so the raised floor never fights the
     * phone's own protection. Null when there is nothing to do. Blocking: worker thread only.
     */
    @Synchronized
    fun guardClocks(batteryTempC: Float?, thermalStatus: Int?): BoostStep? {
        if (!clocksPinned()) return null
        val batteryHot = batteryTempC != null && batteryTempC >= HOT_BATTERY_C
        val throttled = thermalStatus != null && thermalStatus >= THERMAL_MODERATE
        if (!batteryHot && !throttled) return null
        val why = if (batteryHot) "battery at " + batteryTempC + " C" else "Android reports thermal throttling"
        val undo = restoreClocks()
        return BoostStep(CLOCKS, undo.status, "released early ($why): " + undo.detail)
    }

    // Steps -------------------------------------------------------------------------------------

    private fun doNotDisturbStep(options: Options, state: SharedPreferences.Editor): BoostStep {
        if (!options.doNotDisturb) {
            return BoostStep(DND, StepStatus.SKIPPED, "off in booster options; the overlay DND switch still works")
        }
        if (!notifications.isNotificationPolicyAccessGranted) {
            return BoostStep(DND, StepStatus.SKIPPED, "needs Do Not Disturb access in system settings")
        }
        val before = notifications.currentInterruptionFilter
        if (before != NotificationManager.INTERRUPTION_FILTER_ALL) {
            return BoostStep(DND, StepStatus.SKIPPED, "Do Not Disturb was already on, left as it is")
        }
        val changed = runCatching {
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }.isSuccess
        if (!changed) return BoostStep(DND, StepStatus.FAILED, "Android refused the change")
        state.putInt(DND_BEFORE, before).putBoolean(DND_SET, true)
        return BoostStep(DND, StepStatus.APPLIED, "priority interruptions only until the game closes")
    }

    private fun memoryStep(): BoostStep = try {
        val result = MemoryBooster.trim(app, protectedPackages())
        BoostStep(MEMORY, StepStatus.APPLIED, result.describe())
    } catch (error: Exception) {
        BoostStep(MEMORY, StepStatus.FAILED, error.javaClass.simpleName + ": " + error.message.orEmpty())
    }

    private fun gameModeStep(
        options: Options,
        mode: GameMode,
        pkg: String,
        state: SharedPreferences.Editor
    ): BoostStep {
        if (!options.gameMode) return BoostStep(GAME_MODE, StepStatus.SKIPPED, "off in booster options")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return BoostStep(GAME_MODE, StepStatus.SKIPPED, "needs Android 12 or newer")
        }
        val target = when (mode) {
            GameMode.OVERCLOCK, GameMode.DIABLO, GameMode.PERFORMANCE -> GameModeCommands.PERFORMANCE
            GameMode.POWER_SAVER, GameMode.ULTRA_POWER_SAVER -> GameModeCommands.BATTERY
            GameMode.STANDARD -> return BoostStep(GAME_MODE, StepStatus.SKIPPED, "Standard keeps the system default")
        }
        val result = privileged(
            viaShizuku = { ShizukuController.setGameMode(target, pkg) },
            viaRoot = { GameModeCommands.run(GameModeCommands.planSet(target, pkg), asRoot = true) }
        ) ?: return BoostStep(GAME_MODE, StepStatus.SKIPPED, "needs Shizuku or root access")
        if (!result.ok) {
            return BoostStep(GAME_MODE, StepStatus.FAILED, result.via + ": " + result.detail)
        }
        state.putBoolean(GM_SET, true)
        return BoostStep(GAME_MODE, StepStatus.APPLIED, target + " for " + pkg + " via " + result.via)
    }

    private fun restoreDoNotDisturb(): BoostStep {
        val before = prefs.getInt(DND_BEFORE, NotificationManager.INTERRUPTION_FILTER_ALL)
        if (!notifications.isNotificationPolicyAccessGranted) {
            return BoostStep(DND, StepStatus.FAILED, "access was removed, could not restore")
        }
        if (notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
            return BoostStep(DND, StepStatus.SKIPPED, "you changed it during the game, left as it is")
        }
        val restored = runCatching { notifications.setInterruptionFilter(before) }.isSuccess
        return if (restored) {
            BoostStep(DND, StepStatus.APPLIED, "restored")
        } else {
            BoostStep(DND, StepStatus.FAILED, "Android refused the change")
        }
    }

    private fun restoreGameMode(pkg: String): BoostStep {
        val result = privileged(
            viaShizuku = { ShizukuController.resetGameMode(pkg) },
            viaRoot = { GameModeCommands.run(GameModeCommands.planReset(pkg), asRoot = true) }
        ) ?: return BoostStep(GAME_MODE, StepStatus.FAILED, "no Shizuku or root access to reset it")
        return if (result.ok) {
            BoostStep(GAME_MODE, StepStatus.APPLIED, "reset to the system default via " + result.via)
        } else {
            BoostStep(GAME_MODE, StepStatus.FAILED, result.via + ": " + result.detail)
        }
    }

    // Privileged path -----------------------------------------------------------------------------

    private class PrivilegedResult(val ok: Boolean, val detail: String, val via: String)

    private fun privileged(
        viaShizuku: () -> Pair<Boolean, String>,
        viaRoot: () -> GameModeCommands.Exec
    ): PrivilegedResult? {
        if (ShizukuController.isReady()) {
            val reply = viaShizuku()
            return PrivilegedResult(reply.first, reply.second, "Shizuku")
        }
        ShizukuController.ensureConnected()
        if (rootAvailable()) {
            val reply = viaRoot()
            return PrivilegedResult(reply.ok, reply.detail, "root")
        }
        return null
    }

    private fun rootAvailable(): Boolean {
        val cached = rootCache
        if (cached != null) return cached
        val found = AccessManager.checkRoot()
        rootCache = found
        return found
    }

    companion object {
        private const val PREFS = "gamecore_booster"
        private const val OPT_MEMORY = "opt_memory"
        private const val OPT_GAME_MODE = "opt_game_mode"
        private const val OPT_DND = "opt_dnd"
        private const val PROTECTED = "protected_packages"
        private const val ACTIVE = "active"
        private const val PACKAGE = "package"
        private const val PID = "pid"
        private const val STARTED = "started_at"
        private const val DND_SET = "dnd_set"
        private const val DND_BEFORE = "dnd_before"
        private const val GM_SET = "game_mode_set"
        private const val LAST_START = "last_start_report"
        private const val LAST_STOP = "last_stop_report"

        private const val DND = "Do Not Disturb"
        private const val MEMORY = "Background apps"
        private const val GAME_MODE = "Game Mode"
        private const val CLOCKS = "CPU/GPU clocks"
        private const val REFRESH = "Refresh rate"
        private const val CLOCKS_SET = "clocks_set"
        private const val CLOCK_SNAP = "clock_snapshot"
        private const val RR_SET = "refresh_set"
        private const val RR_VALUE = "refresh_value"
        private const val RR_PEAK_BEFORE = "refresh_peak_before"
        private const val RR_MIN_BEFORE = "refresh_min_before"
        private const val HOT_BATTERY_C = 44f
        private const val THERMAL_MODERATE = 2

        @Volatile
        private var rootCache: Boolean? = null
    }
}
