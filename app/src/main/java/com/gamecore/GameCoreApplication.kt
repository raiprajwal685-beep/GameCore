package com.gamecore

import android.app.Application
import com.gamecore.booster.BoosterEngine
import com.gamecore.core.shizuku.ShizukuController

class GameCoreApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ShizukuController.initialize(this)
        // If a game session died with the app, put Do Not Disturb and Game Mode back. The short wait
        // gives the Shizuku binder time to connect before the reset is attempted.
        Thread {
            runCatching {
                Thread.sleep(2_000L)
                BoosterEngine(this).recoverStale()
            }
        }.apply { isDaemon = true }.start()
    }
}
