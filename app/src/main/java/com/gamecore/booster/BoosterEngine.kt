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
 * before and after), and Android's own per-game Game Mode (needs Shizuku or root, Android 12+).
 * What it does not do: write CPU/GPU clocks, bypass thermal limits, or claim a speed-up it did
 * not measure.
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
        if (isActive() || prefs.getBoolean(GM_SET, false)) stop()
        val options = options()
        val state = prefs.edit()
        val steps = ArrayList<BoostStep>()
        steps.add(doNotDisturbStep(options, state))
        steps.add(if (options.trimMemory) memoryStep() else BoostStep(MEMORY, StepStatus.SKIPPED, "off in booster options"))
        steps.add(gameModeStep(options, mode, gamePackage, state))
        if (mode == GameMode.OVERCLOCK || mode == GameMode.DIABLO) steps.add(clocksNote())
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
        if (mode == GameMode.OVERCLOCK || mode == GameMode.DIABLO) steps.add(clocksNote())
        state.apply()
        return BoostReport(pkg, mode, steps)
    }

    private fun clocksNote() = BoostStep(
        CLOCKS,
        StepStatus.SKIPPED,
        "GameCore requests Game Mode performance only; it does not write CPU or GPU clock nodes"
    )

    /** One-off memory trim, used by the overlay Boost button. Blocking: worker thread only. */
    fun boostNow(): BoostReport = BoostReport(activePackage(), null, listOf(memoryStep()))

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
        val pendingReset = !isActive() && prefs.getBoolean(GM_SET, false)
        return if (staleSession || pendingReset) stop() else null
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

        @Volatile
        private var rootCache: Boolean? = null
    }
}
