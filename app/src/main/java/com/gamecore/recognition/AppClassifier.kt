package com.gamecore.recognition

import android.content.pm.ApplicationInfo
import com.gamecore.data.models.AppCategory
import java.util.Locale

/**
 * Uses Android's game category first, then conservative package/label hints.
 * User overrides are applied by InstalledAppScanner after this classifier.
 */
class AppClassifier {
    private val gameHints = listOf(
        "game", "games", "mobile.legends", "pubg", "freefire", "free.fire",
        "minecraft", "roblox", "genshin", "codm", "callofduty", "clash",
        "brawl", "asphalt", "efootball", "fc.mobile", "pokemon", "stumble"
    )

    fun classify(
        info: ApplicationInfo,
        packageName: String = info.packageName,
        label: String = ""
    ): AppCategory {
        if (info.category == ApplicationInfo.CATEGORY_GAME) return AppCategory.GAME

        val identity = "${packageName.lowercase(Locale.ROOT)} ${label.lowercase(Locale.ROOT)}"
        if (gameHints.any { hint -> identity.contains(hint) }) return AppCategory.GAME

        return if (info.category == ApplicationInfo.CATEGORY_UNDEFINED) {
            AppCategory.UNRECOGNIZED
        } else {
            AppCategory.NORMAL
        }
    }
}