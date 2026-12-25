package com.gamecore.booster

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Asks Android to drop background processes of user-installed apps, then measures what changed.
 * Android decides what is really "background" and may restart apps later, so the result is
 * reported as measured: it can be small or zero. System apps, the launcher, the keyboard,
 * GameCore and anything on the protected list are never touched.
 */
object MemoryBooster {

    data class Result(val attempted: Int, val availableBeforeMb: Long, val availableAfterMb: Long) {
        val changeMb: Long get() = availableAfterMb - availableBeforeMb

        fun describe(): String {
            val change = changeMb
            val sign = if (change > 0L) "+" else ""
            val verdict = if (change >= MEANINGFUL_MB) {
                "freed about $change MB"
            } else {
                "little to free right now"
            }
            return "Asked Android to trim $attempted apps, $verdict " +
                "(available RAM $availableBeforeMb to $availableAfterMb MB, $sign$change MB)"
        }
    }

    fun availableMb(context: Context): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.availMem / BYTES_PER_MB
    }

    /** Blocking (about one second). Call from a worker thread. */
    @Suppress("DEPRECATION")
    fun trim(context: Context, protectedPackages: Set<String>): Result {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val skip = HashSet<String>(protectedPackages)
        skip.add(context.packageName)
        homePackage(context)?.let { skip.add(it) }
        keyboardPackage(context)?.let { skip.add(it) }

        val before = availableMb(context)
        var attempted = 0
        for (app in context.packageManager.getInstalledApplications(0)) {
            if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
            if (app.packageName in skip) continue
            val done = runCatching { manager.killBackgroundProcesses(app.packageName) }.isSuccess
            if (done) attempted += 1
        }
        Thread.sleep(SETTLE_MS)
        return Result(attempted, before, availableMb(context))
    }

    private fun homePackage(context: Context): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }

    private fun keyboardPackage(context: Context): String? {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return raw?.substringBefore('/')?.takeIf { it.isNotBlank() }
    }

    private const val BYTES_PER_MB = 1_048_576L
    private const val MEANINGFUL_MB = 50L
    private const val SETTLE_MS = 800L
}
