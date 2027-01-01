package com.gamecore.perf

import com.gamecore.booster.ClockTuning

/**
 * What the phone's CPU, GPU and screen are doing right now, read back from the kernel and turned
 * into plain lines, so a person can see for themselves whether a mode really changed anything.
 * Nothing here runs a command: [PerfCommands.HW_CHECK] prints the files (read-only) and this parses
 * that text. A value the phone does not show is said to be unreadable, never guessed.
 */
object HardwareCheck {
    /** One CPU cluster or the GPU. Frequencies are in the file's own unit; [unit] is units per MHz. */
    data class Clock(
        val name: String,
        val cur: Long?,
        val min: Long?,
        val max: Long?,
        val top: Long?,
        val governor: String?,
        val unit: Long
    ) {
        /** The lowest clock the phone may drop to, as a share of its top clock. */
        val floorPercent: Int?
            get() = if (min != null && top != null && top > 0L) (min * 100L / top).toInt() else null
    }

    data class Snapshot(
        val cpu: List<Clock>,
        val gpu: List<Clock>,
        val rates: List<Int>,
        val peak: String?,
        val min: String?,
        /** Every value read, by full file path, so a saved setting can be looked up again. */
        val files: Map<String, Long>
    )

    enum class Kind { HEADING, ROW, GOOD, WARN, NOTE }

    data class Line(val kind: Kind, val label: String, val value: String = "")

    /** A clock floor at or above this share of the top clock counts as raised. */
    const val RAISED_PERCENT = 75

    private val cpuDir = Regex("^/sys/devices/system/cpu/cpufreq/policy[0-9]{1,2}$")
    private val gpuDir = Regex("^/sys/class/devfreq/[A-Za-z0-9_][A-Za-z0-9_.,@-]{0,63}$")

    fun parse(text: String): Snapshot {
        val cpu = ArrayList<Clock>()
        val gpu = ArrayList<Clock>()
        val files = HashMap<String, Long>()
        var isCpu = false
        var active = false
        var dir = ""
        val values = HashMap<String, String>()

        fun flush() {
            if (!active) return
            active = false
            for ((key, value) in values) value.toLongOrNull()?.let { files["$dir/$key"] = it }
            fun number(key: String): Long? = values[key]?.toLongOrNull()?.takeIf { it > 0L }
            val name = dir.substringAfterLast('/')
            if (isCpu) {
                val clock = Clock(
                    "CPU $name", number("scaling_cur_freq"), number("scaling_min_freq"), number("scaling_max_freq"),
                    number("cpuinfo_max_freq") ?: number("scaling_max_freq"), values["scaling_governor"]?.takeIf { it.isNotBlank() }, 1_000L
                )
                if (clock.min != null || clock.cur != null || clock.max != null) cpu.add(clock)
            } else {
                val steps = (values["available_frequencies"] ?: "").split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
                val probe = number("max_freq") ?: number("cur_freq") ?: 0L
                val unit = if (probe >= 10_000_000L) 1_000_000L else 1_000L
                val clock = Clock(
                    "GPU $name", number("cur_freq"), number("min_freq"), number("max_freq"),
                    maxOf(steps.maxOrNull() ?: 0L, probe).takeIf { it > 0L }, values["governor"]?.takeIf { it.isNotBlank() }, unit
                )
                if (clock.min != null || clock.cur != null || clock.max != null) gpu.add(clock)
            }
            values.clear()
        }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("@@hwcpu ") -> {
                    flush()
                    dir = line.removePrefix("@@hwcpu ").trim()
                    isCpu = true
                    active = cpuDir.matches(dir)
                }
                line.startsWith("@@hwgpu ") -> {
                    flush()
                    dir = line.removePrefix("@@hwgpu ").trim()
                    isCpu = false
                    active = gpuDir.matches(dir)
                }
                line.startsWith("@@") -> flush()
                active -> {
                    val at = line.indexOf('=')
                    if (at > 0) values[line.substring(0, at)] = line.substring(at + 1).trim()
                }
            }
        }
        flush()
        val refresh = ClockTuning.parseRefreshProbe(text)
        val clusters = cpu.sortedBy { it.name.filter(Char::isDigit).toIntOrNull() ?: 0 }
        return Snapshot(clusters, gpu, refresh.rates, refresh.peak, refresh.min, files)
    }

    private fun mhz(value: Long?, unit: Long): String = if (value == null) "?" else (value / unit).toString()

    private fun oneDecimalOrWhole(text: String): String = text.removeSuffix(".0").removeSuffix(".00")

    /**
     * The whole check as lines. [liveHz] is the rate Android itself reports for the screen right now,
     * [saved] is what GameCore wrote and must still find there, [mode] the mode picked, [gpuNowMhz] a GPU
     * clock from the live readout when no GPU file could be read, and [note] how it was read.
     */
    fun lines(
        snap: Snapshot?,
        liveHz: Float?,
        saved: List<ClockTuning.Saved>,
        mode: String?,
        gpuNowMhz: Int?,
        note: String?
    ): List<Line> {
        val out = ArrayList<Line>()

        out.add(Line(Kind.HEADING, "Screen"))
        val topRate = snap?.rates?.maxOrNull()
        if (liveHz != null) {
            val shown = Math.round(liveHz)
            out.add(Line(Kind.ROW, "Refresh rate right now", "$shown Hz"))
            if (topRate != null) {
                out.add(
                    if (shown >= topRate - 1) Line(Kind.GOOD, "The screen is running at its top rate ($topRate Hz).")
                    else Line(Kind.NOTE, "The screen is below its top rate of $topRate Hz. Battery saving and the phone maker's own refresh menu can hold it there.")
                )
            }
        } else {
            out.add(Line(Kind.ROW, "Refresh rate right now", "not readable"))
        }
        if (snap != null) {
            if (snap.rates.isNotEmpty()) out.add(Line(Kind.ROW, "Screen can run", snap.rates.joinToString(" / ") + " Hz"))
            val settings = when {
                snap.peak != null && snap.min != null -> "peak ${oneDecimalOrWhole(snap.peak)}, min ${oneDecimalOrWhole(snap.min)}"
                snap.peak != null -> "peak ${oneDecimalOrWhole(snap.peak)}"
                snap.min != null -> "min ${oneDecimalOrWhole(snap.min)}"
                else -> "not set"
            }
            out.add(Line(Kind.ROW, "Android refresh settings", settings))
        }

        if (snap == null) {
            out.add(Line(Kind.HEADING, "CPU and GPU"))
            out.add(Line(Kind.WARN, "The clocks cannot be read without Shizuku or root." + (note?.let { " ($it)" } ?: "")))
            return out
        }

        out.add(Line(Kind.HEADING, "CPU"))
        if (snap.cpu.isEmpty()) out.add(Line(Kind.NOTE, "No CPU clock files could be read on this phone."))
        snap.cpu.forEachIndexed { index, clock ->
            val size = when {
                snap.cpu.size < 2 -> ""
                index == 0 -> " (small cores)"
                index == snap.cpu.size - 1 -> " (big cores)"
                else -> " (mid cores)"
            }
            out.add(clockLine(clock, size))
        }

        out.add(Line(Kind.HEADING, "GPU"))
        if (snap.gpu.isEmpty()) {
            out.add(Line(Kind.NOTE, "No GPU clock files found. This phone keeps them somewhere GameCore does not look."))
            if (gpuNowMhz != null) out.add(Line(Kind.ROW, "GPU clock now", "$gpuNowMhz MHz (from the live readout)"))
        }
        for (clock in snap.gpu) out.add(clockLine(clock, ""))

        val withFloor = (snap.cpu + snap.gpu).filter { it.floorPercent != null }
        val raised = withFloor.count { (it.floorPercent ?: 0) >= RAISED_PERCENT }

        if (saved.isNotEmpty()) {
            out.add(Line(Kind.HEADING, "Set by GameCore"))
            for (entry in saved) {
                val unit = if (entry.file.contains("/cpufreq/")) 1_000L else 1_000_000L
                val folder = entry.file.substringBeforeLast('/').substringAfterLast('/')
                val which = if (entry.file.endsWith("min_freq")) "minimum" else "setting"
                val label = "$folder $which"
                val now = snap.files[entry.file]
                val text = "was ${entry.before / unit}, set ${entry.pinned / unit}, reads ${mhz(now, unit)} MHz"
                out.add(
                    when {
                        now == null -> Line(Kind.NOTE, label, "$text (could not be read now)")
                        now >= entry.pinned * 98L / 100L -> Line(Kind.GOOD, label, "$text: holding")
                        else -> Line(Kind.WARN, label, "$text: the phone put it back")
                    }
                )
            }
        }

        out.add(Line(Kind.HEADING, "Verdict"))
        val wantsBoost = mode == "Diablo" || mode == "Overclock"
        when {
            withFloor.isEmpty() -> out.add(Line(Kind.NOTE, "No minimum clocks could be read, so nothing can be confirmed."))
            raised == withFloor.size ->
                out.add(Line(Kind.GOOD, "Clock floors are raised: every CPU cluster and the GPU is held at $RAISED_PERCENT% or more of its top clock."))
            raised > 0 ->
                out.add(Line(Kind.WARN, "Only $raised of ${withFloor.size} clock floors are raised. The rest are at their normal low minimum."))
            wantsBoost ->
                out.add(Line(Kind.WARN, "$mode is selected but no clock floor is raised. It needs root, and it starts when a game starts from GameCore or when the mode is changed inside a running game."))
            else ->
                out.add(Line(Kind.NOTE, "Clocks are at stock: the minimums are low, so no clock boost is active. That is normal in every mode except Diablo and Overclock."))
        }
        if (raised > 0 && !wantsBoost && mode != null) {
            out.add(Line(Kind.NOTE, "Floors are raised although $mode is selected. They stay until the game ends or a lower mode is chosen."))
        }
        if (note != null) out.add(Line(Kind.NOTE, note))
        return out
    }

    private fun clockLine(clock: Clock, suffix: String): Line {
        val floor = clock.floorPercent
        val text = buildString {
            append("now ").append(mhz(clock.cur, clock.unit))
            append("  min ").append(mhz(clock.min, clock.unit))
            append("  max ").append(mhz(clock.max, clock.unit))
            append("  top ").append(mhz(clock.top, clock.unit)).append(" MHz")
            if (floor != null) append("  (floor ").append(floor).append("% of top)")
            if (clock.governor != null) append("  ").append(clock.governor)
        }
        return Line(if (floor != null && floor >= RAISED_PERCENT) Kind.GOOD else Kind.ROW, clock.name + suffix, text)
    }

    /** The same lines as plain text, for the readout report. */
    fun plainText(lines: List<Line>): String = lines.joinToString("\n") { line ->
        when (line.kind) {
            Kind.HEADING -> "== " + line.label.lowercase()
            else -> if (line.value.isEmpty()) line.label else line.label + ": " + line.value
        }
    }
}
