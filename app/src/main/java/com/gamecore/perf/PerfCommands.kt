package com.gamecore.perf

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

    data class Result(val ok: Boolean, val text: String)

    private val layerPattern = Regex("^[A-Za-z0-9_.\\[\\]()/#:$ \\-]{1,300}$")

    fun validLayer(name: String): Boolean = layerPattern.matches(name) && !name.startsWith("-")

    /** One shell script that prints /proc/stat plus every GPU load file that can be read. */
    private val cpuGpuScript: String by lazy {
        val paths = PerfParsers.gpuNodes.joinToString(" ") { it.path }
        "echo @@cpu; grep '^cpu' /proc/stat; " +
            "for f in $paths; do if [ -r \"\$f\" ]; then echo \"@@gpu \$f\"; cat \"\$f\" 2>/dev/null; fi; done; " +
            "echo @@end"
    }

    /** The command as an argument list for a plain process (Shizuku), or null when rejected. */
    fun argv(probeId: String, argument: String): List<String>? = when (probeId) {
        CPU_GPU -> listOf("sh", "-c", cpuGpuScript)
        SF_LAYERS -> listOf("dumpsys", "SurfaceFlinger", "--list")
        SF_LATENCY -> if (validLayer(argument)) listOf("dumpsys", "SurfaceFlinger", "--latency", argument) else null
        else -> null
    }

    /** The same command as one string for `su -c`, with the layer name single-quoted. */
    fun rootLine(probeId: String, argument: String): String? = when (probeId) {
        CPU_GPU -> cpuGpuScript
        SF_LAYERS -> "dumpsys SurfaceFlinger --list"
        SF_LATENCY -> if (validLayer(argument)) "dumpsys SurfaceFlinger --latency '$argument'" else null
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
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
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
    private const val MAX_OUTPUT = 64_000
}
