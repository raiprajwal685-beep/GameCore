package com.gamecore.booster

import android.os.SystemClock
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Network latency as the time one TCP connect takes. Blocking: call from a worker thread.
 * Returns null when there is no connection, so the UI shows a dash instead of a made-up number.
 */
object PingProbe {
    fun measureMs(host: String = "1.1.1.1", port: Int = 443, timeoutMs: Int = 2000): Long? = runCatching {
        Socket().use { socket ->
            val start = SystemClock.elapsedRealtime()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            SystemClock.elapsedRealtime() - start
        }
    }.getOrNull()
}
