package com.gamecore.booster

import java.util.concurrent.TimeUnit

/**
 * Root-only clock raising for the Diablo and Overclock modes, kept free of Android code so the whole
 * decision runs on a laptop with fake probe output.
 *
 * What it does: reads the CPU clusters and the GPU frequency range the kernel reports, raises each
 * one's MINIMUM frequency (Diablo: the first real step at or above 90% of the top clock, Overclock:
 * the top clock) and reads every value back. It also asks the screen for its highest refresh rate up
 * to 120 Hz.
 *
 * What it never does: raise a ceiling (the kernel's thermal limits keep working and a floor is never
 * set above the ceiling in force), go past the phone's stock top clock (so "Overclock" means "stock
 * maximum held", not clocks beyond stock), touch thermal files, or write a path that is not on the
 * closed lists below. Every value it changes is recorded first and put back when the game ends, when
 * the phone gets hot, or at the next start if the app died in between.
 */
object ClockTuning {
    enum class Kind { CPU, GPU }

    /** One CPU cluster or the GPU as the kernel reports it. Frequencies are in the file's own unit. */
    data class Domain(
        val kind: Kind,
        val name: String,
        val minFile: String,
        val min: Long,
        /** The ceiling in force right now (scaling_max_freq or max_freq). */
        val ceiling: Long,
        /** The hardware's top clock. */
        val top: Long,
        val steps: List<Long>,
        /** Units per megahertz: 1000 for kHz files, 1,000,000 for Hz files. */
        val unit: Long
    )

    data class Write(val domain: String, val file: String, val value: Long, val before: Long, val unit: Long)

    data class Plan(val writes: List<Write>, val notes: List<String>)

    /** One written value and what the file said afterwards (null: could not be read). */
    data class Outcome(val write: Write, val now: Long?) {
        /** The kernel may round a minimum to a real step, so a hair under counts as accepted. */
        val accepted: Boolean get() = now != null && now >= write.value * 98L / 100L
    }

    enum class Level(val percentOfTop: Long) { DIABLO(90L), OVERCLOCK(100L) }

    // Paths: only these shapes are ever written ---------------------------------------------------------

    private val cpuDir = Regex("^/sys/devices/system/cpu/cpufreq/policy[0-9]{1,2}$")
    private val gpuDir = Regex("^/sys/class/devfreq/[A-Za-z0-9_][A-Za-z0-9_.,@-]{0,63}$")
    private val gpuWords = listOf("gpu", "mali", "kgsl", "bifrost", "valhall")

    fun writableFile(path: String): Boolean {
        if (path.length > 120 || path.contains("..")) return false
        return when {
            path.endsWith("/scaling_min_freq") -> cpuDir.matches(path.removeSuffix("/scaling_min_freq"))
            path.endsWith("/min_freq") -> {
                val dir = path.removeSuffix("/min_freq")
                gpuDir.matches(dir) && gpuWords.any { dir.substringAfterLast('/').lowercase().contains(it) }
            }
            else -> false
        }
    }

    // Reading the phone -----------------------------------------------------------------------------------

    /** Read-only. Prints `@@cpu <dir>` and `@@gpu <dir>` sections of `key=value` lines. */
    val PROBE_SCRIPT: String = listOf(
        "for p in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do [ -d \"\$p\" ] || continue; " +
            "echo \"@@cpu \$p\"; for f in scaling_min_freq scaling_max_freq cpuinfo_max_freq scaling_available_frequencies; do " +
            "echo \"\$f=\$(cat \"\$p/\$f\" 2>/dev/null)\"; done; done",
        "for d in /sys/class/devfreq/*; do [ -d \"\$d\" ] || continue; case \"\${d##*/}\" in " +
            "*gpu*|*mali*|*kgsl*|*bifrost*|*valhall*) ;; *) continue;; esac; " +
            "echo \"@@gpu \$d\"; for f in min_freq max_freq available_frequencies; do " +
            "echo \"\$f=\$(cat \"\$d/\$f\" 2>/dev/null)\"; done; done",
        "echo @@end"
    ).joinToString("\n")

    fun parseInventory(text: String): List<Domain> {
        val out = ArrayList<Domain>()
        var kind: Kind? = null
        var dir: String? = null
        val values = HashMap<String, String>()

        fun flush() {
            val k = kind
            val d = dir
            if (k != null && d != null) buildDomain(k, d, values)?.let { out.add(it) }
            kind = null
            dir = null
            values.clear()
        }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("@@cpu ") -> { flush(); kind = Kind.CPU; dir = line.removePrefix("@@cpu ").trim() }
                line.startsWith("@@gpu ") -> { flush(); kind = Kind.GPU; dir = line.removePrefix("@@gpu ").trim() }
                line == "@@end" -> flush()
                kind != null -> {
                    val at = line.indexOf('=')
                    if (at > 0) values[line.substring(0, at)] = line.substring(at + 1).trim()
                }
            }
        }
        flush()
        return out
    }

    private fun buildDomain(kind: Kind, dir: String, v: Map<String, String>): Domain? {
        val minKey: String
        val maxKey: String
        val stepsKey: String
        val unit: Long
        val name: String
        val low: Long
        val high: Long
        when (kind) {
            Kind.CPU -> {
                if (!cpuDir.matches(dir)) return null
                minKey = "scaling_min_freq"; maxKey = "scaling_max_freq"; stepsKey = "scaling_available_frequencies"
                unit = 1_000L; low = 200_000L; high = 6_000_000L
                name = "CPU " + dir.substringAfterLast('/')
            }
            Kind.GPU -> {
                if (!gpuDir.matches(dir)) return null
                val base = dir.substringAfterLast('/')
                if (gpuWords.none { base.lowercase().contains(it) }) return null
                minKey = "min_freq"; maxKey = "max_freq"; stepsKey = "available_frequencies"
                unit = 1_000_000L; low = 50_000_000L; high = 3_500_000_000L
                name = "GPU $base"
            }
        }
        val min = v[minKey]?.toLongOrNull() ?: return null
        val ceiling = v[maxKey]?.toLongOrNull() ?: return null
        val steps = (v[stepsKey] ?: "").split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            .filter { it in low..high }.distinct().sorted()
        val top = maxOf(v["cpuinfo_max_freq"]?.toLongOrNull() ?: 0L, steps.lastOrNull() ?: 0L, ceiling)
        if (top !in low..high || min <= 0L || ceiling <= 0L) return null
        return Domain(kind, name, "$dir/$minKey", min, ceiling, top, steps, unit)
    }

    // Deciding ---------------------------------------------------------------------------------------------

    fun mhz(value: Long, unit: Long): String = (value / unit).toString() + " MHz"

    /**
     * The minimum to ask for in each domain. The floor is the first real step at or above
     * [Level.percentOfTop] of the top clock, never above the ceiling in force, never raised past it,
     * and a domain already at or above its target is left alone.
     */
    fun plan(domains: List<Domain>, level: Level): Plan {
        val writes = ArrayList<Write>()
        val notes = ArrayList<String>()
        if (domains.isEmpty()) {
            notes.add("this phone shows no CPU or GPU frequency files that can be changed")
            return Plan(writes, notes)
        }
        for (d in domains) {
            val wanted = d.top * level.percentOfTop / 100L
            val target = floorFor(d, wanted)
            when {
                target == null -> notes.add(d.name + ": ceiling " + mhz(d.ceiling, d.unit) + " is below any useful floor, left alone")
                target <= d.min -> notes.add(d.name + ": already at " + mhz(d.min, d.unit) + " or higher")
                else -> {
                    writes.add(Write(d.name, d.minFile, target, d.min, d.unit))
                    val capped = if (d.ceiling < wanted) " (system ceiling " + mhz(d.ceiling, d.unit) + " respected)" else ""
                    notes.add(d.name + ": minimum " + mhz(d.min, d.unit) + " -> " + mhz(target, d.unit) + capped)
                }
            }
        }
        if (domains.none { it.kind == Kind.GPU }) {
            notes.add("GPU: no standard GPU frequency file on this phone, so only the CPU is raised")
        }
        return Plan(writes, notes)
    }

    private fun floorFor(d: Domain, wanted: Long): Long? {
        val usable = d.steps.filter { it <= d.ceiling }
        if (usable.isEmpty()) {
            val plain = minOf(wanted, d.ceiling)
            return if (plain > 0L) plain else null
        }
        // First real step at or above the wish; when the system ceiling is lower, the best step under it.
        return usable.firstOrNull { it >= wanted } ?: usable.last()
    }

    // Writing ----------------------------------------------------------------------------------------------

    private const val WRITER =
        "w() { echo \"\$2\" > \"\$1\" 2>/dev/null; echo \"@@now \$1 \$(cat \"\$1\" 2>/dev/null)\"; }"

    /** Null when any write fails the path or number check, so nothing odd ever reaches a shell. */
    fun applyScript(writes: List<Write>): String? {
        if (writes.isEmpty() || writes.any { !writableFile(it.file) || it.value <= 0L }) return null
        return (listOf(WRITER) + writes.map { "w '" + it.file + "' " + it.value } + "echo @@end").joinToString("\n")
    }

    /** `@@now <file> <value>` lines as a map; a file that could not be read maps to null. */
    private fun readNow(text: String): Map<String, Long?> {
        val now = HashMap<String, Long?>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("@@now ")) continue
            val parts = line.removePrefix("@@now ").trim().split(Regex("\\s+"))
            if (parts.isNotEmpty()) now[parts[0]] = parts.getOrNull(1)?.toLongOrNull()
        }
        return now
    }

    fun parseOutcomes(writes: List<Write>, text: String): List<Outcome> {
        val now = readNow(text)
        return writes.map { Outcome(it, now[it.file]) }
    }

    // Undoing -----------------------------------------------------------------------------------------------

    /** One recorded value: the file, what it held before, and what GameCore put there. */
    data class Saved(val file: String, val before: Long, val pinned: Long)

    fun encode(saved: List<Saved>): String = saved.joinToString("\n") { it.file + " " + it.before + " " + it.pinned }

    fun decode(text: String?): List<Saved> {
        if (text.isNullOrBlank()) return emptyList()
        val out = ArrayList<Saved>()
        for (raw in text.lineSequence()) {
            val p = raw.trim().split(' ')
            if (p.size != 3) continue
            val before = p[1].toLongOrNull() ?: continue
            val pinned = p[2].toLongOrNull() ?: continue
            if (writableFile(p[0]) && before > 0L && pinned > 0L) out.add(Saved(p[0], before, pinned))
        }
        return out
    }

    /**
     * Keeps the ORIGINAL value of a file when a second mode raises it again (Diablo then Overclock),
     * so the restore always goes back to what the phone had before GameCore.
     */
    fun merge(existing: List<Saved>, writes: List<Write>): List<Saved> {
        val byFile = LinkedHashMap<String, Saved>()
        for (s in existing) byFile[s.file] = s
        for (w in writes) {
            val original = byFile[w.file]?.before ?: w.before
            byFile[w.file] = Saved(w.file, original, w.value)
        }
        return byFile.values.toList()
    }

    fun restoreScript(saved: List<Saved>): String? {
        if (saved.isEmpty() || saved.any { !writableFile(it.file) }) return null
        return (listOf(WRITER) + saved.map { "w '" + it.file + "' " + it.before } + "echo @@end").joinToString("\n")
    }

    /**
     * Whether each file is back. A value that still reads exactly what GameCore pinned is a failure
     * (it will be retried); a value that reads something else, even higher than before, is somebody
     * else's boost and is left to them.
     */
    fun restored(saved: List<Saved>, text: String): List<Pair<Saved, Boolean>> {
        val now = readNow(text)
        return saved.map { s ->
            val value = now[s.file]
            s to (value != null && (value != s.pinned || s.pinned == s.before))
        }
    }

    // Screen refresh rate ------------------------------------------------------------------------------------

    /** Read-only. Supported modes, then the two Android settings that steer the refresh rate. */
    const val REFRESH_PROBE =
        "echo @@modes; dumpsys display 2>/dev/null | grep -o 'fps=[0-9.]*' | sort -u; " +
            "echo @@peak; settings get system peak_refresh_rate 2>/dev/null; " +
            "echo @@min; settings get system min_refresh_rate 2>/dev/null; echo @@end"

    data class RefreshProbe(val rates: List<Int>, val peak: String?, val min: String?)

    private val settingValue = Regex("^[0-9]{1,3}(\\.[0-9]{1,6})?$")

    fun parseRefreshProbe(text: String): RefreshProbe {
        val rates = java.util.TreeSet<Int>()
        var section = ""
        var peak: String? = null
        var min: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("@@") -> section = line
                section == "@@modes" && line.startsWith("fps=") ->
                    line.removePrefix("fps=").toFloatOrNull()?.let { if (it in 20f..400f) rates.add(Math.round(it)) }
                section == "@@peak" && line.isNotEmpty() && peak == null -> peak = line
                section == "@@min" && line.isNotEmpty() && min == null -> min = line
            }
        }
        fun clean(value: String?): String? = value?.takeIf { settingValue.matches(it) }
        return RefreshProbe(rates.toList(), clean(peak), clean(min))
    }

    /** The highest supported rate up to 120 Hz and from 90 Hz; the lowest one above 120 when none fits; else null. */
    fun refreshTarget(rates: List<Int>): Int? =
        rates.filter { it in 90..120 }.maxOrNull() ?: rates.filter { it > 120 }.minOrNull()

    fun refreshApplyScript(target: Int): String? {
        if (target !in 60..240) return null
        return "settings put system peak_refresh_rate $target.0; settings put system min_refresh_rate $target.0; " +
            "echo @@peak; settings get system peak_refresh_rate; echo @@min; settings get system min_refresh_rate; echo @@end"
    }

    /** A saved settings value is "null" (unset) or a plain number; anything else is not restored. */
    fun refreshRestoreScript(peakBefore: String?, minBefore: String?): String? {
        fun one(key: String, before: String?): String? = when {
            before == null || before == "null" -> "settings delete system $key"
            settingValue.matches(before) -> "settings put system $key $before"
            else -> null
        }
        val peak = one("peak_refresh_rate", peakBefore) ?: return null
        val min = one("min_refresh_rate", minBefore) ?: return null
        return "$peak; $min; echo @@peak; settings get system peak_refresh_rate; echo @@min; " +
            "settings get system min_refresh_rate; echo @@end"
    }

    /** True when both settings read at least [target] (the system reads back a float such as 120.0). */
    fun refreshApplied(text: String, target: Int): Boolean {
        val probe = parseRefreshProbe(text)
        val peak = probe.peak?.toFloatOrNull()
        val min = probe.min?.toFloatOrNull()
        return peak != null && min != null && peak >= target - 0.5f && min >= target - 0.5f
    }

    // Running a script as root ---------------------------------------------------------------------------------

    data class Run(val ok: Boolean, val text: String)

    /** Blocking: worker thread only. The script is one of the fixed texts above, never typed by a person. */
    fun runRoot(script: String, timeoutSeconds: Long = 8L): Run = try {
        val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        val buffer = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { input ->
                    val chunk = CharArray(4096)
                    while (true) {
                        val count = input.read(chunk)
                        if (count < 0) break
                        if (buffer.length < MAX_OUTPUT) buffer.append(chunk, 0, minOf(count, MAX_OUTPUT - buffer.length))
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            Run(false, "Timed out")
        } else {
            reader.join(1000L)
            Run(process.exitValue() == 0, buffer.toString())
        }
    } catch (error: Exception) {
        Run(false, error.javaClass.simpleName + ": " + error.message.orEmpty())
    }

    private const val MAX_OUTPUT = 40_000
}
