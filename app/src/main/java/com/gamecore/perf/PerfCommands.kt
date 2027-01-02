package com.gamecore.perf

import com.gamecore.booster.ClockTuning
import com.gamecore.booster.GameModeCommands
import java.util.concurrent.TimeUnit

/**
 * The only commands the performance readout can run, all read-only. A caller names a probe from
 * the closed list below; nothing typed by a person ever reaches a shell. The one free argument is
 * a SurfaceFlinger layer name, which must pass a strict character whitelist and is single-quoted on
 * the root path. Shared by the root path and the Shizuku UserService.
 */
object PerfCommands {
    const val CPU_GPU = "cpu_gpu"
    const val SF_LAYERS = "sf_layers"
    const val SF_LATENCY = "sf_latency"
    /** Whole-screen update counter (one read-only SurfaceFlinger debug call); the FPS fallback. */
    const val SF_FLIPS = "sf_flips"
    /**
     * Per-layer frame counters SurfaceFlinger keeps (a read-only dump; nothing is switched on). The
     * game's counter, read twice, gives its frame rate when `--latency` has nothing to say.
     */
    const val SF_TIMESTATS = "sf_timestats"
    /** Fixed read-only report of what this phone exposes for GPU load and game frames. */
    const val DIAG = "diag"
    /** Which app is in front, read from the system's own activity and window dumps (no Usage access needed). */
    const val FOREGROUND = "foreground"
    /**
     * The hardware check: every CPU cluster's and the GPU's current, minimum and maximum clock and
     * governor, and the screen's refresh settings. Files are only read, never written.
     */
    const val HW_CHECK = "hw_check"

    data class Result(val ok: Boolean, val text: String)

    // '@' matters: Android puts the window hash in game layer names ("...MobaGameActivity@1a2b3c@0").
    // None of these characters means anything to a shell inside single quotes, and the Shizuku path
    // passes the name as one argument with no shell at all. Quotes, semicolons, pipes and backticks
    // stay out.
    private val layerPattern = Regex("^[A-Za-z0-9_.\\[\\]()/#:$@=,+ \\-]{1,300}$")

    fun validLayer(name: String): Boolean = layerPattern.matches(name) && !name.startsWith("-")

    /**
     * One shell script that prints /proc/stat plus every GPU load, clock and top-clock file that can
     * be read. The paths may hold `*`, which the shell expands; a pattern with no match is skipped.
     * Each file is cut at 200 bytes and followed by a blank line, so a file without a final newline
     * cannot run into the next marker.
     */
    private val cpuGpuScript: String by lazy {
        fun reader(marker: String, patterns: List<String>) =
            "for f in ${patterns.joinToString(" ")}; do if [ -r \"\$f\" ]; then " +
                "echo \"@@$marker \$f\"; head -c 200 \"\$f\" 2>/dev/null; echo; fi; done; "
        "echo @@cpu; grep '^cpu' /proc/stat; " +
            reader("gpu", PerfParsers.gpuNodes.map { it.path }) +
            reader("gpuclk", PerfParsers.gpuClockFiles) +
            reader("gpumax", PerfParsers.gpuMaxFiles) +
            gpuScanLoop("@@gpuscan \$f", "head -c 200 \"\$f\" 2>/dev/null; echo") +
            "echo @@end"
    }

    /**
     * A look through the GPU folders of the known vendors for the few file names that hold a load
     * (see [PerfParsers.gpuScanNames]), for phones whose file is not on the fixed list. Nothing is
     * written; a file is only read when it exists and is readable. [print] runs once per such file.
     */
    private fun gpuScanLoop(header: String, print: String): String =
        "for d in ${PerfParsers.gpuScanFolders.joinToString(" ")}; do for f in \"\$d\"/*; do " +
            "case \"\${f##*/}\" in ${PerfParsers.gpuScanNames.joinToString("|")}) " +
            "if [ -f \"\$f\" ] && [ -r \"\$f\" ]; then echo \"$header\"; $print; fi;; esac; done; done; "

    /**
     * Every GPU file worth knowing about, for the report only. The live reader still uses just the
     * verified [PerfParsers.gpuNodes]; this list exists to find out what a given phone has.
     */
    private val reportGpuFiles = listOf(
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", "/sys/class/kgsl/kgsl-3d0/gpubusy",
        "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load", "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
        "/sys/class/misc/mali0/device/utilization", "/sys/class/misc/mali0/device/utilisation",
        "/sys/class/misc/mali0/device/clock", "/sys/devices/platform/*mali*/utilization",
        "/sys/devices/platform/*mali*/clock", "/sys/devices/platform/soc/*mali*/utilization",
        "/sys/kernel/gpu/gpu_busy", "/sys/kernel/gpu/gpu_clock",
        "/sys/kernel/ged/hal/gpu_utilization", "/sys/kernel/ged/hal/current_freqency",
        "/sys/module/ged/parameters/gpu_loading", "/proc/mali/utilization", "/proc/mtk_mali/utilization",
        "/proc/gpufreq/gpufreq_var_dump", "/sys/kernel/debug/ged/hal/gpu_utilization",
        "/sys/class/devfreq/*gpu*/cur_freq", "/sys/class/devfreq/*gpu*/load",
        "/sys/class/devfreq/*mali*/cur_freq", "/sys/class/devfreq/*mali*/load"
    )

    /**
     * Read-only shell text for [DIAG]. The package (already checked against [validPackage]) is the
     * only thing put into it, single-quoted. Prints sections that begin with "== ".
     */
    private fun diagScript(pkg: String): String {
        val files = reportGpuFiles.joinToString(" ")
        val gpuNodes = PerfParsers.gpuNodes.joinToString(" ") { it.path }
        return listOf(
            "PKG='$pkg'",
            "echo '== device'",
            "for k in ro.product.brand ro.product.model ro.product.device ro.board.platform ro.hardware " +
                "ro.hardware.chipname ro.soc.manufacturer ro.soc.model ro.build.version.release " +
                "ro.build.version.sdk ro.hardware.egl ro.hardware.vulkan; do echo \"\$k=\$(getprop \$k)\"; done",
            "echo '== gpu files (path => first 160 bytes)'",
            "for f in $gpuNodes $files; do if [ -e \"\$f\" ]; then if [ -r \"\$f\" ]; then " +
                "echo \"\$f => \$(head -c 160 \"\$f\" 2>&1 | tr '\\n' ' ')\"; else echo \"\$f (exists, not readable)\"; fi; fi; done",
            "echo '== gpu load files found by the folder scan (path => first 160 bytes)'",
            gpuScanLoop("\$f => \$(head -c 160 \"\$f\" 2>&1 | tr '\\n' ' ')", ":").trimEnd().removeSuffix(";"),
            "echo '== files in the gpu folders (names only)'",
            "for d in /sys/kernel/ged/hal /sys/kernel/gpu /sys/module/ged/parameters /proc/mali /proc/mtk_mali " +
                "/sys/class/kgsl/kgsl-3d0 /sys/class/misc/mali0/device; do if [ -d \"\$d\" ]; then " +
                "echo \"\$d: \$(ls \"\$d\" 2>&1 | tr '\\n' ' ' | head -c 600)\"; fi; done",
            "echo '== gpu folders'",
            "ls -d /sys/class/kgsl/* /sys/class/misc/mali* /sys/kernel/ged /sys/kernel/gpu /sys/module/ged " +
                "/sys/module/mali* /proc/mali /proc/gpufreq /proc/mtk_mali /sys/devices/platform/*mali* " +
                "/sys/devices/platform/*gpu* 2>/dev/null | head -40",
            "echo '== devfreq gpu'",
            "for d in /sys/class/devfreq/*; do n=\$(basename \"\$d\"); case \"\$n\" in *gpu*|*mali*|*kgsl*) " +
                "echo \"\$n: cur=\$(cat \"\$d/cur_freq\" 2>/dev/null) max=\$(cat \"\$d/max_freq\" 2>/dev/null) " +
                "governor=\$(cat \"\$d/governor\" 2>/dev/null)\";; esac; done",
            "echo '== surfaceflinger layers of the game'",
            "if [ -n \"\$PKG\" ]; then dumpsys SurfaceFlinger --list 2>&1 | grep -F \"\$PKG\" | head -8; " +
                "else dumpsys SurfaceFlinger --list 2>&1 | grep SurfaceView | head -12; fi",
            "echo '== frame data (first rows of --latency)'",
            "if [ -n \"\$PKG\" ]; then dumpsys SurfaceFlinger --list 2>&1 | grep -F \"\$PKG\" | head -4 | " +
                "while IFS= read -r L; do echo \"-- \$L\"; dumpsys SurfaceFlinger --latency \"\$L\" 2>&1 | head -5; done; fi",
            "echo '== screen update counter (service call SurfaceFlinger 1013, read twice 1 s apart)'",
            "service call SurfaceFlinger 1013 2>&1 | head -2; sleep 1; service call SurfaceFlinger 1013 2>&1 | head -2",
            "echo '== gpu clock and ceiling files'",
            "for f in ${PerfParsers.gpuClockFiles.joinToString(" ")} ${PerfParsers.gpuMaxFiles.joinToString(" ")}; do " +
                "if [ -r \"\$f\" ]; then echo \"\$f => \$(head -c 120 \"\$f\" 2>&1 | tr '\\n' ' ')\"; fi; done",
            "echo '== timestats (per-layer frame counters, if the phone has them on)'",
            "dumpsys SurfaceFlinger --timestats -dump 2>&1 | head -4",
            "if [ -n \"\$PKG\" ]; then dumpsys SurfaceFlinger --timestats -dump 2>&1 | grep -F -A4 \"\$PKG\" | head -14; fi",
            "echo '== end'"
        ).joinToString("\n")
    }

    /** Fixed text, no argument: only the layer name, package and frame count lines of the time statistics. */
    private const val TIMESTATS_SCRIPT =
        "dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep -E '^(layerName|packageName|totalFrames) ='"

    /** Fixed text, no argument: the lines of the system dumps that name the resumed and focused activity. */
    private const val FOREGROUND_SCRIPT =
        "dumpsys activity activities 2>/dev/null | grep -m4 ResumedActivity; " +
            "dumpsys window 2>/dev/null | grep -m3 -E 'mCurrentFocus|mFocusedApp'"

    /**
     * Fixed text, no argument. The same folders the clock tuning looks at, but only `cat` is used on
     * them, plus the read-only refresh-rate probe.
     */
    private val hwCheckScript: String by lazy {
        "for p in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do [ -d \"\$p\" ] || continue; echo \"@@hwcpu \$p\"; " +
            "for f in scaling_cur_freq scaling_min_freq scaling_max_freq cpuinfo_max_freq scaling_governor; do " +
            "echo \"\$f=\$(cat \"\$p/\$f\" 2>/dev/null)\"; done; done; " +
            "for d in /sys/class/devfreq/*; do [ -d \"\$d\" ] || continue; case \"\${d##*/}\" in " +
            "*gpu*|*mali*|*kgsl*|*bifrost*|*valhall*) ;; *) continue;; esac; echo \"@@hwgpu \$d\"; " +
            "for f in cur_freq min_freq max_freq governor; do echo \"\$f=\$(cat \"\$d/\$f\" 2>/dev/null)\"; done; " +
            "echo \"available_frequencies=\$(cat \"\$d/available_frequencies\" 2>/dev/null)\"; done; " +
            ClockTuning.REFRESH_PROBE
    }

    /** The command as an argument list for a plain process (Shizuku), or null when rejected. */
    fun argv(probeId: String, argument: String): List<String>? = when (probeId) {
        HW_CHECK -> listOf("sh", "-c", hwCheckScript)
        CPU_GPU -> listOf("sh", "-c", cpuGpuScript)
        SF_LAYERS -> listOf("dumpsys", "SurfaceFlinger", "--list")
        SF_FLIPS -> listOf("service", "call", "SurfaceFlinger", "1013")
        SF_TIMESTATS -> listOf("sh", "-c", TIMESTATS_SCRIPT)
        FOREGROUND -> listOf("sh", "-c", FOREGROUND_SCRIPT)
        SF_LATENCY -> if (validLayer(argument)) listOf("dumpsys", "SurfaceFlinger", "--latency", argument) else null
        DIAG -> if (argument.isEmpty() || validPackage(argument)) listOf("sh", "-c", diagScript(argument)) else null
        else -> null
    }

    /** The same command as one string for `su -c`, with the layer name single-quoted. */
    fun rootLine(probeId: String, argument: String): String? = when (probeId) {
        HW_CHECK -> hwCheckScript
        CPU_GPU -> cpuGpuScript
        SF_LAYERS -> "dumpsys SurfaceFlinger --list"
        SF_FLIPS -> "service call SurfaceFlinger 1013"
        SF_TIMESTATS -> TIMESTATS_SCRIPT
        FOREGROUND -> FOREGROUND_SCRIPT
        SF_LATENCY -> if (validLayer(argument)) "dumpsys SurfaceFlinger --latency '$argument'" else null
        DIAG -> if (argument.isEmpty() || validPackage(argument)) diagScript(argument) else null
        else -> null
    }

    /** Blocking: call from a worker thread. */
    fun run(probeId: String, argument: String, asRoot: Boolean): Result {
        val command = if (asRoot) rootLine(probeId, argument)?.let { listOf("su", "-c", it) } else argv(probeId, argument)
        if (command == null) return Result(false, "Rejected: unknown probe or invalid argument")
        return try {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val buffer = StringBuilder()
            // Read while the command runs, so a chatty command can never fill the pipe and stall.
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
            if (!process.waitFor(if (probeId == DIAG) DIAG_TIMEOUT_SECONDS else TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return Result(false, "Timed out")
            }
            reader.join(1000L)
            val text = buffer.toString()
            val exit = process.exitValue()
            if (exit == 0) Result(true, text) else Result(false, text.trim().take(200).ifBlank { "exit $exit" })
        } catch (error: Exception) {
            Result(false, error.javaClass.simpleName + ": " + error.message.orEmpty())
        }
    }

    /** Wire format used over the Shizuku binder: "ok: <text>" or "error: <reason>". */
    fun encode(result: Result): String = (if (result.ok) "ok: " else "error: ") + result.text

    fun decode(reply: String): Result = when {
        reply.startsWith("ok: ") -> Result(true, reply.removePrefix("ok: "))
        reply.startsWith("ok:") -> Result(true, reply.removePrefix("ok:"))
        else -> Result(false, reply.removePrefix("error:").trim())
    }

    /** Re-exported so callers can check a package name without importing the booster package. */
    fun validPackage(name: String): Boolean = GameModeCommands.validPackage(name)

    private const val TIMEOUT_SECONDS = 4L
    private const val DIAG_TIMEOUT_SECONDS = 15L
    private const val MAX_OUTPUT = 64_000
}
