package com.gamecore.overlay
import android.app.Service
import android.content.Intent
import android.os.IBinder
/** Overlay implementation is deferred until permission and lifecycle handling are ready. */
class GameOverlayService:Service() { override fun onBind(intent:Intent?):IBinder?=null }
