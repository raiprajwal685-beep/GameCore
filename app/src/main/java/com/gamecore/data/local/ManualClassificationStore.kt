package com.gamecore.data.local

import android.content.Context
import com.gamecore.data.models.AppCategory

class ManualClassificationStore(context: Context) {
    private val preferences = context.getSharedPreferences("game_library", Context.MODE_PRIVATE)

    fun readAll(): Map<String, AppCategory> = preferences.all.mapNotNull { (key, value) ->
        val category = (value as? String)?.let { runCatching { AppCategory.valueOf(it) }.getOrNull() }
        if (category == null) null else key to category
    }.toMap()

    fun set(packageName: String, category: AppCategory) {
        preferences.edit().putString(packageName, category.name).apply()
    }

    fun clear(packageName: String) {
        preferences.edit().remove(packageName).apply()
    }
}