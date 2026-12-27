package com.gamecore.ui.dashboard

import android.app.usage.UsageStatsManager
import android.content.Context
import android.graphics.Bitmap
import android.text.format.DateUtils
import com.gamecore.data.models.DetectedApp
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * What the dashboard shows about the selected game. Every field comes from Android's package
 * records; a field Android does not give us is null and shows as a dash, never a made-up value.
 */
data class GameDetails(
    val label: String,
    val packageName: String,
    val icon: Bitmap?,
    val versionName: String?,
    val targetSdk: Int?,
    val apkSizeBytes: Long?,
    val installedAt: Long?,
    val updatedAt: Long?,
    /** Needs Usage Access; null when it is not granted or the game was never opened in the window. */
    val lastUsedAt: Long?
)

private const val USAGE_WINDOW_MS = 90L * 24L * 60L * 60L * 1000L

/** Reads the details for [app]. Call it off the main thread: it touches the disk and the usage database. */
fun loadGameDetails(context: Context, app: DetectedApp, usageAccess: Boolean): GameDetails {
    @Suppress("DEPRECATION")
    val info = runCatching { context.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
    val applicationInfo = info?.applicationInfo

    val apkBytes = applicationInfo?.let { appInfo ->
        val files = listOfNotNull(appInfo.sourceDir) + (appInfo.splitSourceDirs?.toList() ?: emptyList())
        val total = files.sumOf { path -> runCatching { File(path).length() }.getOrDefault(0L) }
        if (total > 0L) total else null
    }

    val lastUsed = if (usageAccess) {
        runCatching {
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            manager.queryAndAggregateUsageStats(now - USAGE_WINDOW_MS, now)[app.packageName]?.lastTimeUsed
        }.getOrNull()?.takeIf { it > 0L }
    } else {
        null
    }

    return GameDetails(
        label = app.label,
        packageName = app.packageName,
        icon = app.icon,
        versionName = info?.versionName?.takeIf { it.isNotBlank() },
        targetSdk = applicationInfo?.targetSdkVersion,
        apkSizeBytes = apkBytes,
        installedAt = info?.firstInstallTime?.takeIf { it > 0L },
        updatedAt = info?.lastUpdateTime?.takeIf { it > 0L },
        lastUsedAt = lastUsed
    )
}

fun formatApkSize(bytes: Long?): String {
    if (bytes == null) return "—"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0) else String.format(Locale.US, "%.0f MB", mb)
}

fun formatDate(millis: Long?): String =
    if (millis == null) "—" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(millis))

/** "5 minutes ago" for something recent, the date for anything older than a week. */
fun formatLastUsed(millis: Long?): String {
    if (millis == null) return "—"
    val now = System.currentTimeMillis()
    return if (now - millis < DateUtils.WEEK_IN_MILLIS) {
        DateUtils.getRelativeTimeSpanString(millis, now, DateUtils.MINUTE_IN_MILLIS).toString()
    } else {
        formatDate(millis)
    }
}
