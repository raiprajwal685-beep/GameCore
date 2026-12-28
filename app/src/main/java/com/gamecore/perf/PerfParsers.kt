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
    /** "Shizuku" or "root"; null when no privileged path was used. */
    val via: String? = null,
    val fpsNote: String? = null,
    val cpuNote: String? = null,
    val gpuNote: String? = null,
    val takenAtMs: Long = 0L
) {
    val hasAnyNumber: Boolean get() = fps != null || cpuPercent != null || gpuPercent != null
}

/** Frame numbers taken from SurfaceFlinger's per-layer present timestamps. */
data class FrameStats(
    val fps: Float,
    val avgFrameMs: Float,
    val worstFrameMs: Float,
    val frames: Int,
    val refreshHz: Float?
)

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
        GpuNode("/sys/kernel/gpu/gpu_busy", GpuKind.PERCENT),
        GpuNode("/sys/kernel/ged/hal/gpu_utilization", GpuKind.PERCENT)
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

        val times = ArrayList<Long>()
        for (line in lines.drop(1)) {
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 3) continue
            val present = parts[1].toLongOrNull() ?: continue
            if (present <= 0L || present == Long.MAX_VALUE) continue
            times.add(present)
        }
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
            if (age in (STALE_AFTER_NS + 1)..MAX_STALE_NS) return stoppedStats(refreshHz)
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
            refreshHz = refreshHz
        )
    }

    private fun staleOrNull(newest: Long, nowNs: Long?, refreshHz: Float?): FrameStats? {
        if (nowNs == null) return null
        val age = nowNs - newest
        return if (age in (STALE_AFTER_NS + 1)..MAX_STALE_NS) stoppedStats(refreshHz) else null
    }

    private fun stoppedStats(refreshHz: Float?) = FrameStats(0f, 0f, 0f, 0, refreshHz)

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

    // GPU load -------------------------------------------------------------------------------------

    /**
     * Reads the output of the GPU part of the probe script: sections that start with a line
     * "@@gpu <path>" followed by the file's content. The first node holding a valid value wins.
     * Returns null when the phone exposes no readable GPU load file.
     */
    fun parseGpuBusyPercent(output: String): Int? {
        val sections = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in output.lineSequence()) {
            if (line.startsWith("@@gpu ")) {
                current = StringBuilder()
                sections[line.removePrefix("@@gpu ").trim()] = current
            } else if (line.startsWith("@@")) {
                current = null
            } else {
                current?.append(line)?.append('\n')
            }
        }
        for (node in gpuNodes) {
            val body = sections[node.path]?.toString() ?: continue
            val value = when (node.kind) {
                GpuKind.PERCENT -> parsePercent(body)
                GpuKind.BUSY_OVER_TOTAL -> parseBusyOverTotal(body)
            }
            if (value != null) return value
        }
        return null
    }

    private fun parsePercent(body: String): Int? {
        val match = Regex("^\\s*(\\d{1,3})(?:\\.\\d+)?\\s*%?\\s*(?:\\s|$)").find(body) ?: return null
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
                line.startsWith("@@gpu ") -> { target = gpu; gpu.append(line).append('\n') }
                line.startsWith("@@end") -> target = null
                else -> target?.append(line)?.append('\n')
            }
        }
        return cpu.toString() to gpu.toString()
    }
}
