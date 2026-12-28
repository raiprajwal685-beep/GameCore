package com.gamecore.perf

/**
 * Turns raw probe output into one [PerfReading]. It holds the state that spans samples (the
 * previous /proc/stat reading, the game surface it settled on) and has no Android code, so the
 * whole thing runs on a laptop with fake probe output. Not thread safe: use one worker thread.
 *
 * Honest by construction: a value that could not be read stays null and carries a short reason.
 */
class PerfEngine(
    private val runProbe: (probeId: String, argument: String) -> PerfCommands.Result,
    private val nanoClock: () -> Long = { System.nanoTime() },
    private val milliClock: () -> Long = { System.currentTimeMillis() }
) {
    private var previousCpu: Map<String, CpuTimes>? = null
    private var previousCpuAtMs = 0L
    private var gamePackage: String? = null
    private var layer: String? = null
    private var lastPickMs = 0L
    private var idleSamples = 0

    /** Forget the CPU baseline and the chosen game surface. */
    fun reset() {
        previousCpu = null
        previousCpuAtMs = 0L
        gamePackage = null
        layer = null
        lastPickMs = 0L
        idleSamples = 0
    }

    /** packageName is the running game, or null when none is (CPU and GPU are still read). */
    fun sample(packageName: String?, via: String?): PerfReading {
        var cpu: Int? = null
        var busiest: Int? = null
        var gpu: Int? = null
        var cpuNote: String? = null
        var gpuNote: String? = null

        val system = runProbe(PerfCommands.CPU_GPU, "")
        if (!system.ok) {
            val why = reasonFor(system.text)
            cpuNote = why
            gpuNote = why
        } else {
            val (cpuText, gpuText) = PerfParsers.splitCpuGpu(system.text)
            val now = PerfParsers.parseCpuTimes(cpuText)
            val clockMs = milliClock()
            // After a long pause the old reading would average minutes of load, so start over.
            if (clockMs - previousCpuAtMs > CPU_BASELINE_MAX_MS) previousCpu = null
            if (now["cpu"] == null) {
                cpuNote = "This phone does not let the shell read CPU time"
            } else {
                val load = PerfParsers.cpuLoad(previousCpu, now)
                if (load == null) {
                    cpuNote = "Measuring, one more moment"
                } else {
                    cpu = load.overallPercent
                    busiest = load.busiestCorePercent
                }
                previousCpu = now
                previousCpuAtMs = clockMs
            }
            gpu = PerfParsers.parseGpuBusyPercent(gpuText)
            if (gpu == null) gpuNote = "GPU load is not exposed on this phone"
        }

        var stats: FrameStats? = null
        var fpsNote: String? = null
        if (packageName == null) {
            fpsNote = "Start a game to see FPS"
        } else if (!PerfCommands.validPackage(packageName)) {
            fpsNote = "Unsupported package name"
        } else {
            val outcome = measureGame(packageName)
            stats = outcome.first
            fpsNote = outcome.second
        }

        val frames = stats
        val moving = frames != null && frames.fps > 0f
        return PerfReading(
            fps = frames?.fps,
            frameMs = if (moving) frames?.avgFrameMs else null,
            worstFrameMs = if (moving) frames?.worstFrameMs else null,
            refreshHz = frames?.refreshHz,
            cpuPercent = cpu,
            busiestCorePercent = busiest,
            gpuPercent = gpu,
            via = via,
            fpsNote = if (frames != null) null else fpsNote,
            cpuNote = cpuNote,
            gpuNote = gpuNote,
            takenAtMs = milliClock()
        )
    }

    private fun measureGame(packageName: String): Pair<FrameStats?, String?> {
        if (packageName != gamePackage) {
            gamePackage = packageName
            layer = null
            idleSamples = 0
        }
        val known = layer
        if (known != null) {
            val stats = measure(known)
            if (stats == null) {
                layer = null
            } else if (stats.fps > 0f) {
                idleSamples = 0
                return stats to null
            } else {
                // Frames stopped: the game may be paused, or may have switched surface.
                idleSamples++
                if (idleSamples < IDLE_BEFORE_REPICK) return stats to null
                layer = null
                idleSamples = 0
            }
        }
        // Not more often than every few seconds, so a game with no readable surface is not hammered.
        val now = milliClock()
        if (now - lastPickMs < REPICK_MS && lastPickMs != 0L) {
            return null to "Looking for the game surface"
        }
        lastPickMs = now
        val listing = runProbe(PerfCommands.SF_LAYERS, "")
        if (!listing.ok) return null to reasonFor(listing.text)
        val candidates = PerfParsers.pickGameLayers(listing.text, packageName)
        if (candidates.isEmpty()) return null to "No game surface found yet"
        var best: Pair<String, FrameStats>? = null
        for (candidate in candidates) {
            val stats = measure(candidate) ?: continue
            if (best == null || stats.fps > best.second.fps) best = candidate to stats
        }
        if (best == null) return null to "This phone gives no frame data for the game"
        layer = best.first
        return best.second to null
    }

    private fun measure(layerName: String): FrameStats? {
        for (variant in PerfParsers.layerNameVariants(layerName)) {
            val reply = runProbe(PerfCommands.SF_LATENCY, variant)
            if (!reply.ok) continue
            val stats = PerfParsers.parseFrameStats(reply.text, nanoClock())
            if (stats != null) return stats
        }
        return null
    }

    private fun reasonFor(text: String): String = when {
        text.contains("Needs Shizuku or root", ignoreCase = true) -> "Needs Shizuku or root"
        text.contains("not connected", ignoreCase = true) -> "Shizuku is not connected"
        text.contains("Timed out", ignoreCase = true) -> "The phone took too long to answer"
        else -> "Could not read it: " + text.trim().take(80)
    }

    private companion object {
        const val REPICK_MS = 8_000L
        const val IDLE_BEFORE_REPICK = 3
        const val CPU_BASELINE_MAX_MS = 6_000L
    }
}
