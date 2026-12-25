package com.gamecore.booster

import java.util.concurrent.TimeUnit

/**
 * Fixed, validated `cmd game` invocations for Android's own Game Mode service (Android 12+).
 * Nothing user-typed ever reaches a shell: the mode comes from a closed list and the package
 * name must match the Android package-name grammar. Shared by the root path and the Shizuku
 * UserService, which both run these as a privileged shell identity.
 */
object GameModeCommands {
    const val STANDARD = "standard"
    const val PERFORMANCE = "performance"
    const val BATTERY = "battery"

    data class Exec(val ok: Boolean, val detail: String)

    private val packagePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun validPackage(name: String): Boolean = name.length <= 255 && packagePattern.matches(name)

    private fun numeric(mode: String): String? = when (mode) {
        STANDARD -> "1"
        PERFORMANCE -> "2"
        BATTERY -> "3"
        else -> null
    }

    /** Android 13+ syntax first, then the Android 12 syntax. */
    fun planSet(mode: String, packageName: String): List<List<String>> {
        val number = numeric(mode) ?: return emptyList()
        if (!validPackage(packageName)) return emptyList()
        return listOf(
            listOf("cmd", "game", "set", "--mode", mode, packageName),
            listOf("cmd", "game", "mode", number, packageName)
        )
    }

    fun planReset(packageName: String): List<List<String>> {
        if (!validPackage(packageName)) return emptyList()
        return listOf(
            listOf("cmd", "game", "reset", packageName),
            listOf("cmd", "game", "set", "--mode", STANDARD, packageName)
        )
    }

    /** Runs each alternative until one exits 0. Blocking: call from a worker thread. */
    fun run(plan: List<List<String>>, asRoot: Boolean): Exec {
        if (plan.isEmpty()) return Exec(false, "Rejected: unsupported mode or invalid package name")
        var last = Exec(false, "No command ran")
        for (command in plan) {
            last = exec(command, asRoot)
            if (last.ok) return last
        }
        return last
    }

    private fun exec(command: List<String>, asRoot: Boolean): Exec = try {
        val argv = if (asRoot) listOf("su", "-c", command.joinToString(" ")) else command
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            Exec(false, "Command timed out")
        } else {
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim().take(MAX_OUTPUT)
            Exec(process.exitValue() == 0, output.ifBlank { "exit " + process.exitValue() })
        }
    } catch (error: Exception) {
        Exec(false, error.javaClass.simpleName + ": " + error.message.orEmpty())
    }

    private const val TIMEOUT_SECONDS = 6L
    private const val MAX_OUTPUT = 400
}
