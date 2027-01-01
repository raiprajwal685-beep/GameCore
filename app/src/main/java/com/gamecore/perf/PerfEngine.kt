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

    /** Newest frame time seen per layer, to tell "no new frame since the last look" without any clock. */
    private val lastNewest = HashMap<String, Long>()

    /**
     * Whether SurfaceFlinger's clock is the app's clock. Learned the first time a frame is seen
     * that is only a moment old; until then the age of a frame is not trusted, because a phone with
     * a different clock would make every game look dead.
     */
    private var clockAgrees = false

    /** Per-game frame data did not work for this game, so whole-screen updates are counted instead. */
    private var useScreen = false
    private var emptyPicks = 0
    private var lastPickNote: String? = null
    private var lastFlipCount: Long? = null
    private var lastFlipAtMs = 0L

    /** The game's frame counters from the last time-statistics read, and when that was. */
    private var lastStatFrames: Map<String, Long>? = null
    private var lastStatAtMs = 0L
    private var statMisses = 0
    private var statRetryAtMs = 0L

    /** Forget the CPU baseline and the chosen game surface. */
    fun reset() {
        previousCpu = null
        previousCpuAtMs = 0L
        gamePackage = null
        layer = null
        lastPickMs = 0L
        idleSamples = 0
        forgetFrames()
    }

    private fun forgetFrames() {
        lastNewest.clear()
        clockAgrees = false
        useScreen = false
        emptyPicks = 0
        lastPickNote = null
        lastFlipCount = null
        lastFlipAtMs = 0L
        lastStatFrames = null
        lastStatAtMs = 0L
        statMisses = 0
        statRetryAtMs = 0L
    }

    /** packageName is the running game, or null when none is (CPU and GPU are still read). */
    fun sample(packageName: String?, via: String?): PerfReading {
        var cpu: Int? = null
        var busiest: Int? = null
        var gpu: Int? = null
        var gpuMhz: Int? = null
        var gpuMaxMhz: Int? = null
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
            val reading = PerfParsers.parseGpu(gpuText)
            gpu = reading.percent
            gpuMhz = reading.mhz
            gpuMaxMhz = reading.maxMhz
            if (gpu == null) {
                gpuNote = if (gpuMhz != null) "This phone has no GPU load file, so the GPU clock is shown"
                else "GPU load is not exposed on this phone"
            }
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
            gpuMhz = gpuMhz,
            gpuMaxMhz = gpuMaxMhz,
            fpsFromScreen = frames?.screenWide == true,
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
            lastPickMs = 0L
            forgetFrames()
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
        // Looking for the game surface is not done more often than every few seconds, so a game
        // with no readable surface is not hammered.
        val now = milliClock()
        val pickDue = lastPickMs == 0L || now - lastPickMs >= REPICK_MS
        if (pickDue) {
            lastPickMs = now
            val picked = pickLayer(packageName)
            if (picked != null) {
                useScreen = false
                emptyPicks = 0
                return picked
            }
        }
        // Second method: the game's own frame counter from SurfaceFlinger's time statistics.
        val counted = measureTimeStats(packageName)
        if (counted != null) return counted to null
        if (useScreen) {
            val screen = measureScreen()
            return screen to (if (screen == null) "Measuring, one more moment" else null)
        }
        return null to (lastPickNote ?: "Looking for the game surface")
    }

    /** The game's own frames, from the best of its surfaces; null (with [lastPickNote]) when none works. */
    private fun pickLayer(packageName: String): Pair<FrameStats?, String?>? {
        val listing = runProbe(PerfCommands.SF_LAYERS, "")
        if (!listing.ok) {
            lastPickNote = reasonFor(listing.text)
            return null
        }
        val candidates = PerfParsers.pickGameLayers(listing.text, packageName)
        if (candidates.isEmpty()) {
            lastPickNote = "No game surface found yet"
            // The game is in front but never shows up by name on this phone: count screen updates.
            emptyPicks++
            if (emptyPicks >= EMPTY_PICKS_BEFORE_SCREEN) useScreen = true
            return null
        }
        var best: Pair<String, FrameStats>? = null
        for (candidate in candidates) {
            val stats = measure(candidate) ?: continue
            if (best == null || stats.fps > best.second.fps) best = candidate to stats
        }
        if (best == null) {
            lastPickNote = "This phone gives no frame data for the game"
            useScreen = true
            return null
        }
        layer = best.first
        return best.second to null
    }

    private fun measure(layerName: String): FrameStats? {
        for (variant in PerfParsers.layerNameVariants(layerName)) {
            val reply = runProbe(PerfCommands.SF_LATENCY, variant)
            if (!reply.ok) continue
            val stats = interpret(layerName, reply.text) ?: continue
            return stats
        }
        return null
    }

    /**
     * Frame numbers from one `--latency` reply, without trusting that the two clocks agree. The age
     * of the newest frame is only used once a fresh frame has proved the clocks match; before that
     * (and on phones where they never match) a game counts as stopped when its newest frame has not
     * moved since the last look.
     */
    private fun interpret(layerName: String, text: String): FrameStats? {
        val raw = PerfParsers.parseFrameStats(text, null) ?: return null
        val age = nanoClock() - raw.newestNs
        if (age in -FRESH_NS..FRESH_NS) clockAgrees = true
        val checked = if (clockAgrees) {
            PerfParsers.parseFrameStats(text, nanoClock()) ?: return null
        } else {
            raw
        }
        val previous = lastNewest.put(layerName, checked.newestNs)
        return if (previous != null && previous == checked.newestNs && checked.fps > 0f) {
            PerfParsers.asStopped(checked)
        } else {
            checked
        }
    }

    /**
     * FPS from how many frames the game's surfaces presented since the last read: the growth of
     * their `totalFrames` counters, divided by the time between the two reads. The first read only
     * sets the baseline. After a few reads that show no counter for this game the method rests for
     * half a minute, so a phone without these statistics is not asked every sample.
     */
    private fun measureTimeStats(packageName: String): FrameStats? {
        val now = milliClock()
        if (now < statRetryAtMs) return null
        val reply = runProbe(PerfCommands.SF_TIMESTATS, "")
        val mine = if (reply.ok) PerfParsers.parseTimeStats(reply.text).filter { PerfParsers.layerBelongsTo(it, packageName) } else emptyList()
        if (mine.isEmpty()) {
            lastStatFrames = null
            statMisses++
            if (statMisses >= STAT_MISSES_BEFORE_REST) {
                statMisses = 0
                statRetryAtMs = now + STAT_REST_MS
            }
            return null
        }
        statMisses = 0
        val current = HashMap<String, Long>()
        for (layer in mine) current[layer.layerName] = layer.totalFrames
        val before = lastStatFrames
        val beforeAt = lastStatAtMs
        lastStatFrames = current
        lastStatAtMs = now
        if (before == null) return null
        val elapsed = now - beforeAt
        if (elapsed < MIN_FLIP_WINDOW_MS || elapsed > MAX_FLIP_WINDOW_MS) return null
        // The busiest surface is the game's picture; the others (a chat overlay, a cursor) tick less.
        var frames = 0L
        var compared = false
        for ((name, total) in current) {
            val was = before[name] ?: continue
            compared = true
            if (total >= was) frames = maxOf(frames, total - was)
        }
        if (!compared) return null
        val fps = (frames * 1000f / elapsed).coerceAtMost(MAX_SCREEN_FPS)
        val frameMs = if (fps > 0f) 1000f / fps else 0f
        return FrameStats(fps, frameMs, frameMs, frames.toInt(), null, 0L)
    }

    /** FPS from how often the whole screen was updated since the last sample. */
    private fun measureScreen(): FrameStats? {
        val reply = runProbe(PerfCommands.SF_FLIPS, "")
        if (!reply.ok) return null
        val count = PerfParsers.parseFlipCount(reply.text) ?: return null
        val now = milliClock()
        val before = lastFlipCount
        val beforeAt = lastFlipAtMs
        lastFlipCount = count
        lastFlipAtMs = now
        if (before == null) return null
        val elapsed = now - beforeAt
        val flips = count - before
        // A baseline from long ago (the per-game path was in use meanwhile) would average minutes.
        if (elapsed < MIN_FLIP_WINDOW_MS || elapsed > MAX_FLIP_WINDOW_MS || flips < 0L) return null
        val fps = (flips * 1000f / elapsed).coerceAtMost(MAX_SCREEN_FPS)
        val frameMs = if (fps > 0f) 1000f / fps else 0f
        return FrameStats(fps, frameMs, frameMs, flips.toInt(), null, 0L, screenWide = true)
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
        const val EMPTY_PICKS_BEFORE_SCREEN = 2
        const val FRESH_NS = 3_000_000_000L
        const val MIN_FLIP_WINDOW_MS = 300L
        const val MAX_FLIP_WINDOW_MS = 6_000L
        const val MAX_SCREEN_FPS = 240f
        const val STAT_MISSES_BEFORE_REST = 3
        const val STAT_REST_MS = 30_000L
    }
}
