package com.gamecore.perf

import android.os.Build
import com.gamecore.BuildConfig
import com.gamecore.core.shizuku.ShizukuController
import com.gamecore.runtime.AccessManager
import com.gamecore.runtime.RootAccess

/**
 * Reads FPS, frame time, CPU and GPU load through the best privileged path available: Shizuku
 * first, then root. A normal app cannot read any of these on Android 8 and later, so with neither
 * path the reading is empty and says so, instead of showing invented numbers.
 *
 * Blocking, and not thread safe: call [sample] from one worker thread, never the UI thread.
 */
class PerfSampler {
    private var path: String? = null
    @Volatile private var rootCache: Boolean? = null
    private var rootCheckedAt = 0L
    private var rootAsked = false
    private val engine = PerfEngine({ id, argument -> probe(id, argument) })

    /** True when a privileged path was usable at the last sample. */
    val hasAccess: Boolean get() = path != null

    /** packageName is the running game, or null when none is running. */
    fun sample(packageName: String?): PerfReading {
        val via = choosePath()
        if (via != path) {
            // A different identity (or none): the old CPU baseline and game surface no longer apply.
            engine.reset()
            path = via
        }
        if (via == null) {
            return PerfReading(
                fpsNote = NEEDS_ACCESS,
                cpuNote = NEEDS_ACCESS,
                gpuNote = NEEDS_ACCESS,
                takenAtMs = System.currentTimeMillis()
            )
        }
        return engine.sample(packageName, via)
    }

    /**
     * A plain-text report of what this phone exposes, for fixing the readers from real data. It names
     * the phone, the access path, the last reading with its reasons, and then runs the fixed
     * read-only [PerfCommands.DIAG] script: GPU files and folders, the game's SurfaceFlinger layers
     * and the first rows of their frame data. Blocking: call from the same worker as [sample].
     */
    fun report(packageName: String?, last: PerfReading?): String {
        val via = choosePath()
        if (via != path) {
            engine.reset()
            path = via
        }
        val out = StringBuilder()
        out.appendLine("GameCore readout report, version ${BuildConfig.VERSION_NAME}")
        out.appendLine("phone: ${Build.MANUFACTURER} ${Build.MODEL}, android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), board ${Build.BOARD}, hardware ${Build.HARDWARE}")
        out.appendLine("access: ${via ?: "none"} | shizuku: ${ShizukuController.describe()} | root: ${RootAccess.cached() ?: "not asked"}")
        out.appendLine("game: ${packageName ?: "none attached"}")
        if (last != null) {
            out.appendLine(
                "last reading: fps=${last.fps} (screen-wide: ${last.fpsFromScreen}) frameMs=${last.frameMs} " +
                    "cpu=${last.cpuPercent} gpuLoad=${last.gpuPercent} gpuMhz=${last.gpuMhz}/${last.gpuMaxMhz}"
            )
            out.appendLine("reasons: fps='${last.fpsNote}' cpu='${last.cpuNote}' gpu='${last.gpuNote}'")
        }
        if (via == null) {
            out.appendLine("No Shizuku or root, so the phone's files cannot be read from here.")
            return out.toString()
        }
        val argument = packageName?.takeIf { PerfCommands.argv(PerfCommands.DIAG, it) != null }.orEmpty()
        val front = foregroundPackage()
        out.appendLine("app in front (from the system dumps): ${front ?: "not readable"}")
        out.appendLine("######## hardware check: what the clocks and screen read right now ########")
        val hardware = hardwareCheck()
        out.appendLine(
            if (hardware.ok) {
                HardwareCheck.plainText(HardwareCheck.lines(HardwareCheck.parse(hardware.text), null, emptyList(), null, last?.gpuMhz, null))
            } else {
                "hardware check failed: ${hardware.text}"
            }
        )
        val identities = ArrayList<String>()
        identities.add(via)
        if (via == "Shizuku" && rootGranted()) identities.add("root")
        for (identity in identities) {
            if (identities.size > 1) out.appendLine("######## read as $identity ########")
            val reply = runVia(identity, PerfCommands.DIAG, argument)
            out.appendLine(if (reply.ok) reply.text.trim() else "report script failed: ${reply.text}")
        }
        return out.toString().take(MAX_REPORT_CHARS)
    }

    /**
     * One read-only look at every CPU cluster's and the GPU's clocks and the screen's refresh
     * settings ([PerfCommands.HW_CHECK]), through root when it was granted (it sees the most), else
     * Shizuku. Not ok when neither is available. Blocking: call from the same worker as [sample].
     */
    fun hardwareCheck(): PerfCommands.Result {
        val via = choosePath()
        if (via != path) {
            engine.reset()
            path = via
        }
        if (via == null) return PerfCommands.Result(false, NEEDS_ACCESS)
        return probe(PerfCommands.HW_CHECK, "")
    }

    /**
     * The package of the app in front, read from the system's own dumps through Shizuku or root, so it
     * works without Usage access and has no 30-second blind spot. Null when it cannot be read.
     * It keeps no state, so it is safe to call from another thread while [sample] runs.
     */
    fun foregroundPackage(): String? {
        val via = lightPath() ?: return null
        val reply = runVia(via, PerfCommands.FOREGROUND, "")
        return if (reply.ok) PerfParsers.parseForegroundPackage(reply.text) else null
    }

    /** True when [foregroundPackage] has a privileged path to use right now. */
    fun canReadForeground(): Boolean = lightPath() != null

    private fun lightPath(): String? = when {
        ShizukuController.isReady() -> "Shizuku"
        rootGranted() -> "root"
        else -> null
    }

    /** Root was granted to GameCore, as seen by the dashboard or by this reader. Never asks. */
    private fun rootGranted(): Boolean = RootAccess.cached() == true || rootCache == true

    private fun runVia(via: String, probeId: String, argument: String): PerfCommands.Result = when (via) {
        "Shizuku" -> ShizukuController.probe(probeId, argument)
        "root" -> PerfCommands.run(probeId, argument, asRoot = true)
        else -> PerfCommands.Result(false, NEEDS_ACCESS)
    }

    /** Forget the cached root answer, for example after the person granted root. */
    fun recheckAccess() {
        rootCache = null
        rootCheckedAt = 0L
    }

    private fun choosePath(): String? {
        if (ShizukuController.isReady()) {
            // Shizuku reads most things, but a shell identity is often not allowed to read the GPU
            // files. Ask root once (the dashboard usually has already), so those can go through it.
            if (!rootAsked && RootAccess.cached() == null && rootCache == null) {
                rootAsked = true
                rootCache = runCatching { RootAccess.check() }.getOrDefault(false)
            }
            return "Shizuku"
        }
        // Running and allowed but not connected yet: connect, and use root for this sample meanwhile.
        ShizukuController.ensureConnected()
        return if (rootAvailable()) "root" else null
    }

    private fun rootAvailable(): Boolean {
        val cached = rootCache
        val now = System.currentTimeMillis()
        // A granted answer stays. A refusal is asked again only now and then, so a root manager
        // that shows a prompt is not asked over and over.
        if (cached == true) return true
        if (cached == false && now - rootCheckedAt < ROOT_RETRY_MS) return false
        val found = AccessManager.checkRoot()
        rootCache = found
        rootCheckedAt = now
        return found
    }

    private fun probe(probeId: String, argument: String): PerfCommands.Result {
        val via = path ?: return PerfCommands.Result(false, NEEDS_ACCESS)
        // CPU and GPU files: root sees more than the shell identity, so use it when it was granted
        // and fall back to Shizuku when it does not answer.
        if (via == "Shizuku" && (probeId == PerfCommands.CPU_GPU || probeId == PerfCommands.HW_CHECK) && rootGranted()) {
            val viaRoot = PerfCommands.run(probeId, argument, asRoot = true)
            if (viaRoot.ok) return viaRoot
        }
        return runVia(via, probeId, argument)
    }

    companion object {
        const val NEEDS_ACCESS = "Needs Shizuku or root"
        private const val ROOT_RETRY_MS = 5 * 60 * 1000L
        private const val MAX_REPORT_CHARS = 14_000
    }
}
