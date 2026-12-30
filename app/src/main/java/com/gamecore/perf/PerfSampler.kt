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
    private var rootCache: Boolean? = null
    private var rootCheckedAt = 0L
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
        val reply = probe(PerfCommands.DIAG, argument)
        out.appendLine(if (reply.ok) reply.text.trim() else "report script failed: ${reply.text}")
        return out.toString().take(MAX_REPORT_CHARS)
    }

    /** Forget the cached root answer, for example after the person granted root. */
    fun recheckAccess() {
        rootCache = null
        rootCheckedAt = 0L
    }

    private fun choosePath(): String? {
        if (ShizukuController.isReady()) return "Shizuku"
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

    private fun probe(probeId: String, argument: String): PerfCommands.Result = when (path) {
        "Shizuku" -> ShizukuController.probe(probeId, argument)
        "root" -> PerfCommands.run(probeId, argument, asRoot = true)
        else -> PerfCommands.Result(false, NEEDS_ACCESS)
    }

    companion object {
        const val NEEDS_ACCESS = "Needs Shizuku or root"
        private const val ROOT_RETRY_MS = 5 * 60 * 1000L
        private const val MAX_REPORT_CHARS = 7_000
    }
}
