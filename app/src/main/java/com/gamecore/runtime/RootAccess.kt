package com.gamecore.runtime

import java.util.concurrent.TimeUnit

/**
 * One shared answer to "does GameCore have root?", so the dashboard dot, the overlay and the
 * Overclock and Diablo gate all agree and `su` is not started over and over.
 *
 * A granted answer is kept. A refusal is asked again only after [RETRY_MS], so a root manager that
 * shows a prompt is not asked every second. The check gives up after [TIMEOUT_S] seconds: the old
 * [AccessManager.checkRoot] waits forever when a root prompt is left unanswered.
 */
object RootAccess {
    private const val TIMEOUT_S = 4L
    private const val RETRY_MS = 5 * 60_000L

    @Volatile private var granted: Boolean? = null
    @Volatile private var checkedAt = 0L

    /** The last answer without asking again, or null if nobody has asked yet. Safe on any thread. */
    fun cached(): Boolean? = granted

    /** Blocking: call from a worker thread. [force] asks again even after a recent refusal. */
    @Synchronized fun check(force: Boolean = false): Boolean {
        val known = granted
        val now = System.currentTimeMillis()
        if (known == true) return true
        if (!force && known == false && now - checkedAt < RETRY_MS) return false
        val found = ask()
        granted = found
        checkedAt = System.currentTimeMillis()
        return found
    }

    private fun ask(): Boolean = try {
        val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        if (!process.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
            process.destroy()
            false
        } else {
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.exitValue() == 0 && output.contains("uid=0")
        }
    } catch (_: Exception) { false }
}
