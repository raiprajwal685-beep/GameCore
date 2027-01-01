package com.gamecore.perf

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure text parsers for the performance readouts. They contain no Android code on purpose, so they
 * can be run on a laptop against sample output. Every parser returns null when the text does not
 * hold a usable value, and the caller then shows a dash with a reason instead of a made-up number.
 */

/** One reading of the phone. A null number means "not available", the matching note says why. */
data class PerfReading(
    val fps: Float? = null,
    val frameMs: Float? = null,
    val worstFrameMs: Float? = null,
    val refreshHz: Float? = null,
    val cpuPercent: Int? = null,
    val busiestCorePercent: Int? = null,
    val gpuPercent: Int? = null,
    /** GPU clock in MHz and the highest clock it can reach, when the phone exposes them. */
    val gpuMhz: Int? = null,
    val gpuMaxMhz: Int? = null,
    /** True when FPS was counted from whole-screen updates because per-game frame data was missing. */
    val fpsFromScreen: Boolean = false,
    /** "Shizuku" or "root"; null when no privileged path was used. */
    val via: String? = null,
    val fpsNote: String? = null,
    val cpuNote: String? = null,
    val gpuNote: String? = null,
    val takenAtMs: Long = 0L
) {
    val hasAnyNumber: Boolean get() = fps != null || cpuPercent != null || gpuPercent != null || gpuMhz != null

    /**
     * What to print for the GPU: a load like "47%", or, only when the phone has no load file, its
     * clock like "612M" (MHz). The two are never mixed up: a clock is not a load, and the tap
     * explanation says which one is shown.
     */
    val gpuShown: String? get() = gpuPercent?.let { "$it%" } ?: gpuMhz?.let { "${it}M" }

    /** 0..1 for a gauge: the load, or the clock as a share of the highest clock. */
    val gpuBar: Float?
        get() {
            val load = gpuPercent
            if (load != null) return load / 100f
            val now = gpuMhz
            val top = gpuMaxMhz
            return if (now != null && top != null && top > 0) (now.toFloat() / top).coerceIn(0f, 1f) else null
        }
}

/** Frame numbers taken from SurfaceFlinger's per-layer present timestamps. */
data class FrameStats(
    val fps: Float,
    val avgFrameMs: Float,
    val worstFrameMs: Float,
    val frames: Int,
    val refreshHz: Float?,
    /** Newest frame time in SurfaceFlinger's clock; a later sample is compared with it to see motion. */
    val newestNs: Long = 0L,
    /** Counted from whole-screen updates, not from the game's own surface. */
    val screenWide: Boolean = false
)

/** A GPU reading. Load is a percentage; the clock is only used when the phone has no load file. */
data class GpuReading(val percent: Int?, val mhz: Int?, val maxMhz: Int?)

/** One layer's frame count since SurfaceFlinger started keeping time statistics. */
data class LayerFrames(val layerName: String, val packageName: String?, val totalFrames: Long)

data class CpuTimes(val total: Long, val idle: Long)

data class CpuLoad(val overallPercent: Int, val busiestCorePercent: Int)

enum class GpuKind { PERCENT, BUSY_OVER_TOTAL }

data class GpuNode(val path: String, val kind: GpuKind)

object PerfParsers {

    private const val SECOND_NS = 1_000_000_000L
    private const val MAX_STALE_NS = 30 * SECOND_NS
    private const val STALE_AFTER_NS = SECOND_NS + SECOND_NS / 2

    /**
     * GPU load files that exist on some phones. Each is only read when present; whether the shell
     * identity may read it depends on the phone's SELinux policy, so a missing value is normal.
     * The formats are the commonly seen ones and are NOT confirmed on every device: a file whose
     * content is not a plain 0 to 100 number is ignored rather than guessed at.
     */
    val gpuNodes: List<GpuNode> = listOf(
        GpuNode("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", GpuKind.PERCENT),
        GpuNode("/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load", GpuKind.PERCENT),
        GpuNode("/sys/class/kgsl/kgsl-3d0/gpubusy", GpuKind.BUSY_OVER_TOTAL),
        GpuNode("/sys/class/misc/mali0/device/utilization", GpuKind.PERCENT),
        GpuNode("/sys/class/misc/mali0/device/utilisation", GpuKind.PERCENT),
        GpuNode("/sys/devices/platform/*mali*/utilization", GpuKind.PERCENT),
        GpuNode("/sys/devices/platform/*mali*/utilisation", GpuKind.PERCENT),
        GpuNode("/sys/devices/platform/soc/*mali*/utilization", GpuKind.PERCENT),
        GpuNode("/sys/kernel/gpu/gpu_busy", GpuKind.PERCENT),
        GpuNode("/sys/kernel/ged/hal/gpu_utilization", GpuKind.PERCENT),
        GpuNode("/sys/module/ged/parameters/gpu_loading", GpuKind.PERCENT),
        GpuNode("/sys/class/devfreq/*gpu*/load", GpuKind.PERCENT),
        GpuNode("/sys/class/devfreq/*mali*/load", GpuKind.PERCENT),
        GpuNode("/sys/class/devfreq/*kgsl*/gpu_load", GpuKind.PERCENT),
        GpuNode("/proc/mali/utilization", GpuKind.PERCENT),
        GpuNode("/proc/mtk_mali/utilization", GpuKind.PERCENT)
    )

    /**
     * Folders the GPU file scan looks in when none of [gpuNodes] gave a load. The scan reads only
     * files whose name is in [gpuScanNames]; a "*" stands for any one folder name.
     */
    val gpuScanFolders: List<String> = listOf(
        "/sys/class/kgsl/kgsl-3d0", "/sys/class/kgsl/kgsl-3d0/devfreq", "/sys/kernel/ged/hal", "/sys/kernel/gpu",
        "/sys/module/ged/parameters", "/proc/mali", "/proc/mtk_mali", "/sys/class/misc/mali0/device",
        "/sys/devices/platform/*mali*", "/sys/devices/platform/soc/*mali*", "/sys/devices/platform/*gpu*",
        "/sys/class/devfreq/*gpu*", "/sys/class/devfreq/*mali*", "/sys/class/devfreq/*kgsl*"
    )

    /** The only file names the scan treats as a GPU load. Names such as "*_threshold" or "*_interval" are not on it. */
    val gpuScanNames: List<String> = listOf(
        "utilization", "utilisation", "gpu_utilization", "gpu_utilisation", "gpu_busy", "gpu_busy_percentage",
        "busy_percentage", "gpu_load", "gpu_loading", "load", "loading", "gpubusy", "gpu_activity"
    )

    private val scanFolderPatterns: List<Regex> by lazy {
        gpuScanFolders.map { folder -> Regex(folder.split("*").joinToString("[^/]*") { Regex.escape(it) }) }
    }

    private fun scanPathOk(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (name !in gpuScanNames) return false
        val folder = path.substringBeforeLast('/', "")
        return scanFolderPatterns.any { it.matches(folder) }
    }

    /** Where a phone may publish the current GPU clock (the unit differs, see [toMhz]). */
    val gpuClockFiles: List<String> = listOf(
        "/sys/class/kgsl/kgsl-3d0/gpuclk",
        "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
        "/sys/kernel/gpu/gpu_clock",
        "/sys/kernel/ged/hal/current_freqency",
        "/sys/class/misc/mali0/device/clock",
        "/sys/devices/platform/*mali*/clock",
        "/sys/class/devfreq/*gpu*/cur_freq",
        "/sys/class/devfreq/*mali*/cur_freq",
        "/sys/class/devfreq/*kgsl*/cur_freq"
    )

    /** Where a phone may publish the highest GPU clock; the largest value found is used. */
    val gpuMaxFiles: List<String> = listOf(
        "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
        "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
        "/sys/kernel/gpu/gpu_max_clock",
        "/sys/class/devfreq/*gpu*/max_freq",
        "/sys/class/devfreq/*gpu*/available_frequencies",
        "/sys/class/devfreq/*mali*/max_freq",
        "/sys/class/devfreq/*mali*/available_frequencies",
        "/sys/class/devfreq/*kgsl*/max_freq"
    )

    // Game surface -------------------------------------------------------------------------------

    /**
     * Picks the SurfaceFlinger layers most likely to carry the game's frames, best first (at most
     * three). Games normally draw into a SurfaceView; the activity's own layer is the fallback.
     * Helper layers (backgrounds, bounds, window tokens) never carry frames and are skipped.
     */
    fun pickGameLayers(listOutput: String, packageName: String): List<String> {
        if (packageName.isBlank()) return emptyList()
        val own = Regex("(^|[^A-Za-z0-9_.])" + Regex.escape(packageName) + "/")
        val ranked = ArrayList<Pair<Int, String>>()
        for (raw in listOutput.lineSequence()) {
            val name = raw.trim()
            if (name.isEmpty() || name.length > 300) continue
            if (name.startsWith("Background for") || name.startsWith("Bounds for")) continue
            if (name.contains("ActivityRecord{") || name.contains("WindowToken{")) continue
            if (!own.containsMatchIn(name)) continue
            val rank = when {
                name.startsWith("SurfaceView") && name.contains("(BLAST)") -> 0
                name.startsWith("SurfaceView") -> 1
                else -> 2
            }
            if (ranked.none { it.second == name }) ranked.add(rank to name)
        }
        return ranked.sortedBy { it.first }.map { it.second }.take(3)
    }

    private val resumedPackage = Regex("\\bu\\d+\\s+([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+)/")

    /**
     * The package of the app in front, from lines such as
     * `topResumedActivity=ActivityRecord{1a2b u0 com.mobile.legends/.MainActivity t58}` or
     * `mCurrentFocus=Window{1a2b u0 com.mobile.legends/com.mobile.legends.MainActivity}`.
     * Entries with no `/activity` part (the notification shade, the status bar) are skipped.
     */
    fun parseForegroundPackage(text: String): String? {
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.length > 400) continue
            val match = resumedPackage.find(line) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    /** The name as printed, then the same name without its trailing "#number", for older builds. */
    fun layerNameVariants(layer: String): List<String> {
        val stripped = layer.replace(Regex("#\\d+$"), "")
        return if (stripped != layer && stripped.isNotEmpty()) listOf(layer, stripped) else listOf(layer)
    }

    // Frame statistics -----------------------------------------------------------------------------

    /**
     * Reads the output of `dumpsys SurfaceFlinger --latency <layer>`. The first line is the refresh
     * period in nanoseconds; every following line holds three timestamps: desired present, actual
     * present, frame ready. Rows that are zero or Long.MAX_VALUE are frames still in flight.
     *
     * FPS is counted over the newest second of "actual present" times. nowNs is the caller's own
     * System.nanoTime(), used only to notice that the frames stopped coming (a paused game).
     * Returns null when the text has no usable rows.
     */
    fun parseFrameStats(output: String, nowNs: Long?): FrameStats? {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null
        val period = lines.first().takeIf { it.all(Char::isDigit) }?.toLongOrNull()
        val refreshHz = if (period != null && period in 1_000_000L..100_000_000L) 1e9f / period else null

        val rows = lines.drop(1).map { it.split(Regex("\\s+")) }.filter { it.size >= 3 }
        fun column(index: Int): List<Long> = rows
            .mapNotNull { it[index].toLongOrNull() }
            .filter { it > 0L && it != Long.MAX_VALUE }
        // "Actual present" is the right column. Some builds leave it empty for their frames; the
        // frame-ready and desired-present columns then still tick once per frame.
        val candidates = listOf(column(1), column(2), column(0))
        val times = ArrayList(candidates.firstOrNull { it.size >= 2 } ?: candidates.firstOrNull { it.size == 1 } ?: emptyList())
        if (times.size < 2) {
            return if (times.size == 1) staleOrNull(times[0], nowNs, refreshHz) else null
        }
        times.sort()
        val newest = times.last()

        var windowStart = times.indexOfFirst { it >= newest - SECOND_NS }
        if (windowStart < 0 || times.size - windowStart < 2) windowStart = times.size - 2
        val window = times.subList(windowStart, times.size)
        val span = window.last() - window.first()
        if (span <= 0L) return null

        if (nowNs != null) {
            val age = nowNs - newest
            // A clock that is off by more than this is not the same clock; do not guess then.
            if (age in (STALE_AFTER_NS + 1)..MAX_STALE_NS) return stoppedStats(refreshHz, newest)
            if (age > MAX_STALE_NS) return null
        }

        var worst = 0L
        for (i in 1 until window.size) worst = max(worst, window[i] - window[i - 1])
        val frames = window.size - 1
        return FrameStats(
            fps = frames * 1e9f / span,
            avgFrameMs = span / frames / 1e6f,
            worstFrameMs = worst / 1e6f,
            frames = window.size,
            refreshHz = refreshHz,
            newestNs = newest
        )
    }

    private fun staleOrNull(newest: Long, nowNs: Long?, refreshHz: Float?): FrameStats? {
        if (nowNs == null) return null
        val age = nowNs - newest
        return if (age in (STALE_AFTER_NS + 1)..MAX_STALE_NS) stoppedStats(refreshHz, newest) else null
    }

    private fun stoppedStats(refreshHz: Float?, newestNs: Long) = FrameStats(0f, 0f, 0f, 0, refreshHz, newestNs)

    /** The same stats, read as "no new frame since the last look": the game is paused or stuck. */
    fun asStopped(stats: FrameStats) = stoppedStats(stats.refreshHz, stats.newestNs)

    /**
     * Whole-screen update counter from `service call SurfaceFlinger 1013`, which prints something
     * like "Result: Parcel(00000000 0000a2bd   '........')": a status word, then the count.
     * Null when the call failed or the text is not that.
     */
    fun parseFlipCount(text: String): Long? {
        val match = Regex("Parcel\\(\\s*([0-9a-fA-F]{8})\\s+([0-9a-fA-F]{8})").find(text) ?: return null
        if (match.groupValues[1].toLongOrNull(16) != 0L) return null
        return match.groupValues[2].toLongOrNull(16)
    }

    /**
     * Reads the layer blocks of `dumpsys SurfaceFlinger --timestats -dump`, which repeat
     * `layerName = ...`, `packageName = ...`, `totalFrames = N`. A `totalFrames` before the first
     * layer is the whole-screen figure and is skipped. The format is the one AOSP prints but has
     * not been confirmed on every phone; text that does not look like it gives an empty list.
     */
    fun parseTimeStats(text: String): List<LayerFrames> {
        val result = ArrayList<LayerFrames>()
        var name: String? = null
        var pkg: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val eq = line.indexOf('=')
            if (eq <= 0 || line.length > 400) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            when (key) {
                "layerName" -> {
                    name = value.takeIf { it.isNotEmpty() }
                    pkg = null
                }
                "packageName" -> if (name != null) pkg = value.takeIf { it.isNotEmpty() }
                "totalFrames" -> {
                    val layerName = name
                    val frames = value.toLongOrNull()
                    if (layerName != null && frames != null && frames >= 0L) result.add(LayerFrames(layerName, pkg, frames))
                    name = null
                    pkg = null
                }
            }
        }
        return result
    }

    /** True when a time-statistics layer is one of [packageName]'s own surfaces. */
    fun layerBelongsTo(layer: LayerFrames, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (layer.packageName == packageName) return true
        val own = Regex("(^|[^A-Za-z0-9_.])" + Regex.escape(packageName) + "/")
        return own.containsMatchIn(layer.layerName)
    }

    // CPU load -------------------------------------------------------------------------------------

    /** Reads `/proc/stat` lines of the form "cpu ..." and "cpuN ...". Keys are "cpu", "cpu0", ... */
    fun parseCpuTimes(text: String): Map<String, CpuTimes> {
        val result = LinkedHashMap<String, CpuTimes>()
        for (raw in text.lineSequence()) {
            val parts = raw.trim().split(Regex("\\s+"))
            val key = parts.firstOrNull() ?: continue
            if (!key.startsWith("cpu") || parts.size < 5) continue
            if (key.length > 3 && !key.substring(3).all(Char::isDigit)) continue
            val values = parts.drop(1).take(8).map { it.toLongOrNull() ?: return@map null }
            if (values.any { it == null }) continue
            val numbers = values.filterNotNull()
            // user nice system idle iowait irq softirq steal; guest time is already inside user.
            val idle = numbers[3] + numbers.getOrElse(4) { 0L }
            result[key] = CpuTimes(numbers.sum(), idle)
        }
        return result
    }

    /** Load between two readings. Null when no core advanced (for example the very first reading). */
    fun cpuLoad(previous: Map<String, CpuTimes>?, current: Map<String, CpuTimes>): CpuLoad? {
        if (previous == null) return null
        val overall = loadOf(previous["cpu"], current["cpu"]) ?: return null
        var busiest = overall
        for ((key, now) in current) {
            if (key == "cpu") continue
            val core = loadOf(previous[key], now) ?: continue
            busiest = max(busiest, core)
        }
        return CpuLoad(overall, busiest)
    }

    private fun loadOf(before: CpuTimes?, now: CpuTimes?): Int? {
        if (before == null || now == null) return null
        val total = now.total - before.total
        val idle = now.idle - before.idle
        if (total <= 0L || idle < 0L) return null
        return min(100, max(0, ((total - idle) * 100.0 / total).roundToInt()))
    }

    // GPU load and clock ---------------------------------------------------------------------------

    private class Section(val tag: String, val path: String, val body: String)

    /** Splits probe output into "@@gpu <path>", "@@gpuclk <path>" and "@@gpumax <path>" sections. */
    private fun gpuSections(output: String): List<Section> {
        val result = ArrayList<Section>()
        var tag: String? = null
        var path = ""
        var body = StringBuilder()
        fun close() {
            val t = tag
            if (t != null) result.add(Section(t, path, body.toString()))
            tag = null
            body = StringBuilder()
        }
        for (line in output.lineSequence()) {
            if (line.startsWith("@@")) {
                close()
                val head = line.substringBefore(' ')
                if (head == "@@gpu" || head == "@@gpuclk" || head == "@@gpumax" || head == "@@gpuscan") {
                    tag = head
                    path = line.substringAfter(' ', "").trim()
                }
            } else if (tag != null) {
                body.append(line).append('\n')
            }
        }
        close()
        return result
    }

    /**
     * Reads the GPU part of the probe script. The first load file (in script order) holding a valid
     * value wins. Returns null when the phone exposes no readable GPU load file.
     */
    fun parseGpuBusyPercent(output: String): Int? {
        for (section in gpuSections(output)) {
            if (section.tag != "@@gpu" || !matchesAny(section.path, gpuNodes.map { it.path })) continue
            val value = when (kindOf(section.path)) {
                GpuKind.PERCENT -> parsePercent(section.body)
                GpuKind.BUSY_OVER_TOTAL -> parseBusyOverTotal(section.body)
            }
            if (value != null) return value
        }
        // None of the fixed files had a load: the folder scan, for a file this list does not know.
        for (section in gpuSections(output)) {
            if (section.tag != "@@gpuscan" || !scanPathOk(section.path)) continue
            val value = if (section.path.substringAfterLast('/') == "gpubusy") parseBusyOverTotal(section.body)
            else parsePercent(section.body)
            if (value != null) return value
        }
        return null
    }

    /** The GPU load if any file has one, plus the GPU clock and its ceiling if the phone shows them. */
    fun parseGpu(output: String): GpuReading {
        val sections = gpuSections(output)
        val clock = sections.firstNotNullOfOrNull { s ->
            if (s.tag == "@@gpuclk" && matchesAny(s.path, gpuClockFiles)) firstClockMhz(s.body) else null
        }
        val top = sections
            .filter { it.tag == "@@gpumax" && matchesAny(it.path, gpuMaxFiles) }
            .mapNotNull { maxClockMhz(it.body) }
            .maxOrNull()
        return GpuReading(parseGpuBusyPercent(output), clock, if (clock != null && top != null && top >= clock) top else null)
    }

    /** A path from the script counts only if it matches one of the known patterns ("*" is any folder name). */
    private fun matchesAny(path: String, patterns: List<String>): Boolean = patterns.any { pattern ->
        Regex(pattern.split("*").joinToString("[^/]*") { Regex.escape(it) }).matches(path)
    }

    private fun kindOf(path: String): GpuKind =
        if (path.substringAfterLast('/') == "gpubusy") GpuKind.BUSY_OVER_TOTAL else GpuKind.PERCENT

    /**
     * Clock files differ in unit: Hz (800000000), kHz (800000) or MHz (800). Anything that does not
     * land between 50 and 3500 MHz is not a GPU clock and is ignored.
     */
    fun toMhz(raw: Long): Int? {
        val mhz = when {
            raw >= 10_000_000L -> raw / 1_000_000L
            raw >= 10_000L -> raw / 1_000L
            else -> raw
        }
        return if (mhz in 50L..3500L) mhz.toInt() else null
    }

    private fun numbers(body: String): List<Long> =
        Regex("\\d+").findAll(body.take(400)).mapNotNull { it.value.toLongOrNull() }.toList()

    private fun firstClockMhz(body: String): Int? {
        val firstLine = body.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        return numbers(firstLine).firstNotNullOfOrNull { toMhz(it) }
    }

    private fun maxClockMhz(body: String): Int? = numbers(body).mapNotNull { toMhz(it) }.maxOrNull()

    private fun parsePercent(body: String): Int? {
        val line = body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        // A plain number, or "name: number" / "name=number". Anything fancier is not guessed at.
        val match = Regex("^(?:[A-Za-z_][A-Za-z0-9_ ]*[:=]\\s*)?(\\d{1,3})(?:\\.\\d+)?\\s*%?(?:\\s|$)").find(line)
            // Mali's own form: "gpu/cljs0/cljs1=14/9/5", the first figure being the overall load.
            ?: Regex("^[A-Za-z0-9_]+(?:/[A-Za-z0-9_]+)*=\\s*(\\d{1,3})(?:/|\\s|$)").find(line)
            ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        return if (value in 0..100) value else null
    }

    private fun parseBusyOverTotal(body: String): Int? {
        val numbers = Regex("\\d+").findAll(body).mapNotNull { it.value.toLongOrNull() }.toList()
        if (numbers.size < 2) return null
        val busy = numbers[0]
        val total = numbers[1]
        if (total <= 0L || busy < 0L) return null
        return min(100, max(0, (busy * 100.0 / total).roundToInt()))
    }

    // Probe script sections ------------------------------------------------------------------------

    /** Splits the combined probe output into the "/proc/stat" part and the GPU part. */
    fun splitCpuGpu(output: String): Pair<String, String> {
        val cpu = StringBuilder()
        val gpu = StringBuilder()
        var target: StringBuilder? = null
        for (line in output.lineSequence()) {
            when {
                line.startsWith("@@cpu") -> target = cpu
                line.startsWith("@@gpu") -> { target = gpu; gpu.append(line).append('\n') }
                line.startsWith("@@end") -> target = null
                else -> target?.append(line)?.append('\n')
            }
        }
        return cpu.toString() to gpu.toString()
    }
}
