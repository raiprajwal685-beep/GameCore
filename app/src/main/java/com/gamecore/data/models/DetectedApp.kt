package com.gamecore.data.models

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable

enum class AppCategory(val title: String) {
    GAME("Games"),
    NORMAL("Normal apps"),
    UNRECOGNIZED("Unrecognized")
}

@Immutable
data class DetectedApp(
    val packageName: String,
    val label: String,
    val category: AppCategory,
    val isManuallyClassified: Boolean,
    val icon: Bitmap
)