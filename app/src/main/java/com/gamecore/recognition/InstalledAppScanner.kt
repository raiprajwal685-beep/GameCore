package com.gamecore.recognition

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.gamecore.data.local.ManualClassificationStore
import com.gamecore.data.models.DetectedApp

class InstalledAppScanner(private val context: Context) {
    private val packageManager = context.packageManager
    private val classifier = AppClassifier()
    private val overrides = ManualClassificationStore(context)

    fun scan(): List<DetectedApp> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(
                launcherIntent,
                PackageManager.ResolveInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(launcherIntent, 0)
        }

        val manual = overrides.readAll()
        return activities
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .mapNotNull { info ->
                runCatching {
                    val label = packageManager.getApplicationLabel(info).toString()
                    val override = manual[info.packageName]
                    DetectedApp(
                        packageName = info.packageName,
                        label = label,
                        category = override ?: classifier.classify(info),
                        isManuallyClassified = override != null,
                        icon = packageManager.getApplicationIcon(info)
                    )
                }.getOrNull()
            }
            .sortedBy { it.label.lowercase() }
    }
}