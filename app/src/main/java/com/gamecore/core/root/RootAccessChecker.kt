package com.gamecore.core.root

import java.io.IOException
import java.util.concurrent.TimeUnit

enum class RootCheckStatus {
    GRANTED, DENIED, UNAVAILABLE, TIMEOUT
}

data class RootCheckResult(
    val status: RootCheckStatus,
    val output: String,
    val detail: String
)

/**
 * Performs a read-only root capability check. It never writes to sysfs or settings.
 * The su request is handled by the installed root manager.
 */
object RootAccessChecker {
    fun check(): RootCheckResult {
        return try {
            val process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()

            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return RootCheckResult(
                    RootCheckStatus.TIMEOUT,
                    "su -c id",
                    "No response from the root manager before timeout."
                )
            }

            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            if (process.exitValue() == 0 && output.contains("uid=0")) {
                RootCheckResult(
                    RootCheckStatus.GRANTED,
                    output.ifBlank { "uid=0" },
                    "Root shell access is available."
                )
            } else {
                RootCheckResult(
                    RootCheckStatus.DENIED,
                    output.ifBlank { "No output returned." },
                    "Root was denied, unavailable, or returned a non-root identity."
                )
            }
        } catch (error: IOException) {
            RootCheckResult(
                RootCheckStatus.UNAVAILABLE,
                error.javaClass.simpleName,
                "The su command could not be started."
            )
        } catch (error: SecurityException) {
            RootCheckResult(
                RootCheckStatus.DENIED,
                error.javaClass.simpleName,
                "Android blocked the root process request."
            )
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            RootCheckResult(
                RootCheckStatus.TIMEOUT,
                "Interrupted",
                "The root check was interrupted."
            )
        }
    }
}