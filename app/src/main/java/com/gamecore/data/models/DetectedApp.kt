package com.gamecore.data.models

import android.graphics.drawable.Drawable

enum class AppCategory(val title: String) {
    GAME("Games"),
    NORMAL("Normal apps"),
    UNRECOGNIZED("Unrecognized")
}

data class DetectedApp(
    val packageName: String,
    val label: String,
    val category: AppCategory,
    val isManuallyClassified: Boolean,
    val icon: Drawable
)