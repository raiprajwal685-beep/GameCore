package com.gamecore.overlay

import java.util.Locale

/** One line of the floating tool readout, for example TIMER 04:32. */
internal data class HudLine(val label: String, val value: String)

/**
 * State of the overlay's timing tools: countdown timer, stopwatch, tap counter and the live ping
 * readout. It holds numbers only (no views, no clocks of its own: the caller passes `now` from
 * SystemClock.elapsedRealtime), so what the floating readout shows is always the real state.
 */
internal class ToolState {
    // Countdown timer ---------------------------------------------------------------------------
    private var timerEndsAt = 0L
    private var timerFinishedAt = 0L

    fun timerRunning(): Boolean = timerEndsAt != 0L

    fun startTimer(minutes: Int, now: Long) {
        timerEndsAt = now + minutes * 60_000L
        timerFinishedAt = 0L
    }

    fun cancelTimer() {
        timerEndsAt = 0L
        timerFinishedAt = 0L
    }

    /** True exactly once, at the moment the countdown reaches zero. */
    fun timerJustFinished(now: Long): Boolean {
        if (timerEndsAt == 0L || now < timerEndsAt) return false
        timerEndsAt = 0L
        timerFinishedAt = now
        return true
    }

    // Stopwatch ---------------------------------------------------------------------------------
    private var watchStart = 0L
    private var watchBase = 0L
    private var watchShown = false

    fun watchRunning(): Boolean = watchStart != 0L

    fun toggleWatch(now: Long) {
        if (watchStart == 0L) {
            watchStart = now
            watchShown = true
        } else {
            watchBase += now - watchStart
            watchStart = 0L
        }
    }

    fun resetWatch() {
        watchStart = 0L
        watchBase = 0L
        watchShown = false
    }

    fun watchTime(now: Long): Long = watchBase + if (watchStart != 0L) now - watchStart else 0L

    // Counter -----------------------------------------------------------------------------------
    var counter = 0
        private set
    private var counterShown = false

    fun counterVisible(): Boolean = counterShown

    fun count() {
        counter += 1
        counterShown = true
    }

    fun resetCounter() {
        counter = 0
        counterShown = false
    }

    // Ping --------------------------------------------------------------------------------------
    var pingOn = false
        private set
    private var pingMs: Long? = null
    private var pingMeasured = false

    fun togglePing(): Boolean {
        pingOn = !pingOn
        pingMs = null
        pingMeasured = false
        return pingOn
    }

    fun setPing(ms: Long?) {
        pingMs = ms
        pingMeasured = true
    }

    // Performance readout (FPS, frame time, CPU and GPU) ------------------------------------------
    var perfOn = false
        private set
    private var perfFps: String? = null
    private var perfLoad: String? = null

    fun togglePerf(): Boolean {
        perfOn = !perfOn
        perfFps = null
        perfLoad = null
        return perfOn
    }

    /** Text for the floating readout; either may be null while a value is unavailable. */
    fun setPerf(fps: String?, load: String?) {
        perfFps = fps
        perfLoad = load
    }

    // Readout -----------------------------------------------------------------------------------

    /** Everything that is active right now, in a fixed order. Empty means the readout is hidden. */
    fun lines(now: Long, recordingSince: Long): List<HudLine> {
        val out = ArrayList<HudLine>()
        if (recordingSince != 0L) out.add(HudLine("REC", clock(now - recordingSince)))
        if (timerEndsAt != 0L) {
            out.add(HudLine("TIMER", clock(timerEndsAt - now + 999L)))
        } else if (timerFinishedAt != 0L && now - timerFinishedAt < DONE_MS) {
            out.add(HudLine("TIMER", "DONE"))
        }
        if (watchShown) out.add(HudLine("WATCH", watch(watchTime(now))))
        if (counterShown) out.add(HudLine("COUNT", counter.toString()))
        if (pingOn) {
            val value = when {
                !pingMeasured -> "\u2026"
                pingMs == null -> "no link"
                else -> "$pingMs ms"
            }
            out.add(HudLine("PING", value))
        }
        if (perfOn) {
            out.add(HudLine("FPS", perfFps ?: "\u2026"))
            perfLoad?.let { out.add(HudLine("LOAD", it)) }
        }
        return out
    }

    companion object {
        private const val DONE_MS = 5_000L

        /** mm:ss, or h:mm:ss from one hour up. */
        fun clock(ms: Long): String {
            val total = (ms.coerceAtLeast(0L)) / 1000L
            val h = total / 3600L
            val m = (total % 3600L) / 60L
            val s = total % 60L
            return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            else String.format(Locale.US, "%02d:%02d", m, s)
        }

        /** mm:ss.t with tenths of a second. */
        fun watch(ms: Long): String {
            val safe = ms.coerceAtLeast(0L)
            val tenths = (safe % 1000L) / 100L
            return clock(safe) + "." + tenths
        }
    }
}
