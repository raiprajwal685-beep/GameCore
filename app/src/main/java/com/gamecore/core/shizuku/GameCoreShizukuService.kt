package com.gamecore.core.shizuku

import android.system.Os
import androidx.annotation.Keep
import java.util.concurrent.TimeUnit

/**
 * Runs inside Shizuku's UserService process with the identity granted by Shizuku.
 * Only named read-only diagnostics are exposed; callers cannot submit shell text.
 */
@Keep
class GameCoreShizukuService : IGameCoreShizukuService.Stub() {
    override fun destroy() { System.exit(0) }
    override fun getProcessUid(): Int = Os.getuid()

    override fun runDiagnostic(commandId: String): String {
        val command = when (commandId) {
            "device_properties" -> arrayOf("getprop")
            "thermal_status" -> arrayOf("dumpsys", "thermalservice")
            "battery_status" -> arrayOf("dumpsys", "battery")
            else -> return "Unsupported diagnostic: $commandId"
        }
        return try {
            val child = ProcessBuilder(*command).redirectErrorStream(true).start()
            if (!child.waitFor(5, TimeUnit.SECONDS)) {
                child.destroyForcibly()
                "Command timed out."
            } else {
                val output = child.inputStream.bufferedReader().use { it.readText() }
                if (child.exitValue() == 0) output.take(MAX_OUTPUT_CHARS)
                else "Command failed (${child.exitValue()}):\n" + output.take(MAX_OUTPUT_CHARS)
            }
        } catch (error: Exception) {
            "Command error: ${'$'}{error.javaClass.simpleName}: ${'$'}{error.message.orEmpty()}"
        }
    }

    private companion object { const val MAX_OUTPUT_CHARS = 12_000 }
}
