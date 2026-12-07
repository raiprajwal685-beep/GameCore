package com.gamecore.recognition

import android.content.pm.ApplicationInfo
import com.gamecore.data.models.AppCategory

class AppClassifier {
    fun classify(info: ApplicationInfo): AppCategory = when {
        info.category == ApplicationInfo.CATEGORY_GAME -> AppCategory.GAME
        info.category != ApplicationInfo.CATEGORY_UNDEFINED -> AppCategory.NORMAL
        else -> AppCategory.UNRECOGNIZED
    }
}