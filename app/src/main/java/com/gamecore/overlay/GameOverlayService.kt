package com.gamecore.overlay

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating HUD with four layouts. Telemetry is deliberately shown as — until
 * real device/game metrics are connected; the overlay never invents readings.
 */
class GameOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var params: WindowManager.LayoutParams? = null

    private enum class Mode(val title: String) {
        CORE("Core Mode"), COMPACT("Compact"), X_MODE("X Mode"), NOSTALGIA("Nostalgia");
        fun next() = entries[(ordinal + 1) % entries.size]
    }

    private val prefs by lazy { getSharedPreferences("gamecore_overlay", MODE_PRIVATE) }
    private var mode: Mode
        get() = runCatching {
            Mode.valueOf(prefs.getString(KEY_MODE, Mode.CORE.name) ?: Mode.CORE.name)
        }.getOrDefault(Mode.CORE)
        set(value) { prefs.edit().putString(KEY_MODE, value.name).apply() }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (overlayView == null) attachOverlay() else render()
        return START_NOT_STICKY
    }

    private fun attachOverlay() {
        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(18)
            y = dp(90)
        }
        params = windowParams
        render()
    }

    private fun render() {
        overlayView?.let { old -> runCatching { windowManager.removeView(old) } }
        val accent = when (mode) {
            Mode.CORE -> Color.rgb(220, 20, 60)
            Mode.COMPACT -> Color.rgb(225, 225, 235)
            Mode.X_MODE -> Color.rgb(255, 75, 95)
            Mode.NOSTALGIA -> Color.rgb(70, 235, 150)
        }
        val panel = when (mode) {
            Mode.CORE -> Color.argb(242, 19, 10, 15)
            Mode.COMPACT -> Color.argb(238, 18, 19, 24)
            Mode.X_MODE -> Color.argb(242, 17, 10, 15)
            Mode.NOSTALGIA -> Color.argb(240, 5, 17, 18)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(panel, accent, dp(16))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("GAMECORE", accent, 11f, true), LinearLayout.LayoutParams(0, dp(28), 1f))
        header.addView(text("×", Color.WHITE, 21f, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { stopSelf() }
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        root.addView(header)

        when (mode) {
            Mode.CORE -> {
                root.addView(text("CORE MODE", Color.WHITE, 15f, true))
                root.addView(gap(6))
                val metrics = horizontal()
                metrics.addView(metric("FPS", "—", accent), weighted())
                metrics.addView(metric("CPU", "—", Color.WHITE), weighted())
                metrics.addView(metric("GPU", "—", Color.WHITE), weighted())
                root.addView(metrics)
            }
            Mode.COMPACT -> {
                val metrics = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
                metrics.addView(text("FPS  —", Color.WHITE, 12f, true), weighted())
                metrics.addView(text("CPU  —", accent, 12f, true), weighted())
                metrics.addView(text("GPU  —", Color.WHITE, 12f, true), weighted())
                root.addView(metrics)
            }
            Mode.X_MODE -> {
                root.addView(text("X MODE  /  PERFORMANCE HUD", Color.WHITE, 14f, true))
                root.addView(gap(6))
                root.addView(metric("FRAME RATE", "— FPS", accent))
                val metrics = horizontal()
                metrics.addView(metric("CPU", "—", Color.WHITE), weighted())
                metrics.addView(metric("GPU", "—", Color.WHITE), weighted())
                root.addView(metrics)
            }
            Mode.NOSTALGIA -> {
                root.addView(text("NOSTALGIA", Color.WHITE, 14f, true))
                root.addView(text("◉", accent, 34f, true).apply { gravity = Gravity.CENTER })
                root.addView(text("FPS  —       STATUS  READY", accent, 10f, true))
                val rails = horizontal()
                repeat(2) {
                    rails.addView(View(this).apply { background = rounded(accent, accent, dp(3)) },
                        LinearLayout.LayoutParams(0, dp(3), 1f).apply { setMargins(dp(5), dp(7), dp(5), dp(5)) })
                }
                root.addView(rails)
            }
        }

        root.addView(gap(8))
        root.addView(text("↻  SWITCH OVERLAY  •  NEXT: ${mode.next().title.uppercase()}", accent, 11f, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(10), dp(9), dp(10))
            background = rounded(Color.argb(35, Color.red(accent), Color.green(accent), Color.blue(accent)), accent, dp(10))
            setOnClickListener {
                mode = mode.next()
                render()
            }
        })
        root.setOnTouchListener(dragListener())
        overlayView = root
        params?.let { windowParams -> runCatching { windowManager.addView(root, windowParams) } }
    }

    private fun dragListener(): View.OnTouchListener {
        var downRawX = 0f
        var downRawY = 0f
        var downX = 0
        var downY = 0
        return View.OnTouchListener { view, event ->
        val windowParams = params ?: return@OnTouchListener false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                downX = windowParams.x
                downY = windowParams.y
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX).toInt()
                val dy = (event.rawY - downRawY).toInt()
                windowParams.x = (downX - dx).coerceAtLeast(0)
                windowParams.y = (downY + dy).coerceAtLeast(0)
                runCatching { windowManager.updateViewLayout(view, windowParams) }
                true
            }
            else -> false
        }
        }
    }

    private fun horizontal() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun metric(name: String, value: String, accent: Int) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(name, accent, 9f, true))
            addView(text(value, Color.WHITE, 14f, true))
        }
    private fun text(value: String, color: Int, size: Float, bold: Boolean) =
        TextView(this).apply {
            text = value
            setTextColor(color)
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }
    private fun gap(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }
    private fun weighted() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun rounded(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), stroke)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.gamecore.overlay.STOP"
        private const val KEY_MODE = "selected_mode"
    }
}
