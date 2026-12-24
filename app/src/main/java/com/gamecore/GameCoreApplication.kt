package com.gamecore

import android.app.Application
import com.gamecore.core.shizuku.ShizukuController

class GameCoreApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ShizukuController.initialize(this)
    }
}
