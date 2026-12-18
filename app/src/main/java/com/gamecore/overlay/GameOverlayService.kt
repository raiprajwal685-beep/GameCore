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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Small, draggable floating HUD. It deliberately uses a WRAP_CONTENT window so
 * transparent game areas remain touchable. Telemetry fields remain unavailable
 * until connected to the device monitoring pipeline.
 */
class GameOverlayService : Service() {
    private lateinit var windows: WindowManager
    private var root: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var compactTab = "MONITOR"
    private var drawerExpanded = false

    private enum class Overlay(val label: String) {
        CORE("Core Mode"), COMPACT("Compact"), X_MODE("X Mode"), NOSTALGIA("Nostalgia");
        fun next() = entries[(ordinal + 1) % entries.size]
    }

    private val prefs by lazy { getSharedPreferences("gamecore_overlay", MODE_PRIVATE) }
    private var overlay: Overlay
        get() = runCatching { Overlay.valueOf(prefs.getString(KEY_OVERLAY, Overlay.CORE.name) ?: Overlay.CORE.name) }
            .getOrDefault(Overlay.CORE)
        set(value) { prefs.edit().putString(KEY_OVERLAY, value.name).apply() }

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (root == null) attach() else render()
        return START_NOT_STICKY
    }

    private fun attach() {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(34)
        }
        windowParams = lp
        render()
    }

    private fun render() {
        root?.let { old -> runCatching { windows.removeView(old) } }
        val accent = if (overlay == Overlay.NOSTALGIA) GREEN else RED
        val surface = when (overlay) {
            Overlay.NOSTALGIA -> Color.argb(242, 5, 17, 18)
            Overlay.COMPACT -> Color.argb(244, 18, 17, 23)
            Overlay.X_MODE -> Color.argb(244, 17, 8, 14)
            Overlay.CORE -> Color.argb(244, 19, 8, 14)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(10))
            background = shape(surface, accent, dp(15))
            elevation = dp(12).toFloat()
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("GAMECORE  /  ${overlay.label.uppercase()}", accent, 10f, true), LinearLayout.LayoutParams(0, dp(26), 1f))
        header.addView(action("×", Color.WHITE) { stopSelf() }, LinearLayout.LayoutParams(dp(30), dp(26)))
        card.addView(header)

        when (overlay) {
            Overlay.CORE -> renderCore(card, accent)
            Overlay.COMPACT -> renderCompact(card, accent)
            Overlay.X_MODE -> renderXMode(card, accent)
            Overlay.NOSTALGIA -> renderNostalgia(card, accent)
        }

        card.addView(gap(7))
        card.addView(action("↻   SWITCH OVERLAY   •   NEXT: ${overlay.next().label.uppercase()}", accent) {
            overlay = overlay.next()
            render()
        }.apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = shape(Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent)), accent, dp(9))
        })
        card.setOnTouchListener(dragListener())
        root = card
        val lp = windowParams ?: return
        runCatching { windows.addView(card, lp) }
    }

    private fun renderCore(card: LinearLayout, accent: Int) {
        val top = horizontal()
        top.addView(metric("FPS", "—", accent), weighted())
        top.addView(metric("FRAME", "— ms", Color.WHITE), weighted())
        top.addView(metric("RAM", "—", Color.WHITE), weighted())
        card.addView(top)
        card.addView(gap(6))
        val bottom = horizontal()
        bottom.addView(metric("CPU", "—", accent), weighted())
        bottom.addView(metric("GPU", "—", Color.WHITE), weighted())
        bottom.addView(metric("TEMP", "— °C", Color.WHITE), weighted())
        card.addView(bottom)
        card.addView(gap(5))
        card.addView(label("MONITOR  •  TOOLS  •  QUICK SWITCHES", MUTED, 9f, false))
    }

    private fun renderCompact(card: LinearLayout, accent: Int) {
        val tabs = horizontal()
        listOf("MONITOR", "TOOLS", "QUICK", "LEVELS").forEach { tab ->
            tabs.addView(action(tab, if (compactTab == tab) accent else MUTED) {
                compactTab = tab
                render()
            }, LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        card.addView(tabs)
        card.addView(gap(7))
        when (compactTab) {
            "MONITOR" -> {
                val row = horizontal()
                row.addView(metric("FPS", "—", accent), weighted())
                row.addView(metric("CPU", "—", Color.WHITE), weighted())
                row.addView(metric("GPU", "—", Color.WHITE), weighted())
                card.addView(row)
            }
            "TOOLS" -> card.addView(label("SCREENSHOT   RECORD   TIMER   COUNTER", Color.WHITE, 10f, true))
            "QUICK" -> card.addView(label("DND: —     VIBRATION: —     POPUPS: —", Color.WHITE, 10f, true))
            else -> card.addView(label("VOLUME: SYSTEM CONTROL     BRIGHTNESS: SYSTEM CONTROL", Color.WHITE, 9f, true))
        }
    }

    private fun renderXMode(card: LinearLayout, accent: Int) {
        val top = horizontal()
        top.addView(metric("CPU", "—", accent), weighted())
        top.addView(metric("FPS", "—", Color.WHITE), weighted())
        top.addView(metric("GPU", "—", accent), weighted())
        card.addView(top)
        card.addView(gap(5))
        card.addView(action(if (drawerExpanded) "PERFORMANCE  ▲" else "PERFORMANCE  ▼", accent) {
            drawerExpanded = !drawerExpanded
            render()
        }.apply { gravity = Gravity.CENTER })
        if (drawerExpanded) {
            card.addView(gap(5))
            card.addView(label("RAM —     BATTERY —     TEMP —", Color.WHITE, 10f, true))
            card.addView(label("SCREENSHOT   RECORD   TIMER   COUNTER", MUTED, 9f, false))
        }
    }

    private fun renderNostalgia(card: LinearLayout, accent: Int) {
        card.addView(label("NOSTALGIA  /  ENERGY CUBE STYLE", accent, 10f, true))
        val gauge = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(64)) }
        val ring = label("◉", accent, 42f, true).apply { gravity = Gravity.CENTER }
        gauge.addView(ring, FrameLayout.LayoutParams(-1, -1))
        gauge.addView(label("FPS  —      STATUS  UNAVAILABLE", Color.WHITE, 9f, true).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }, FrameLayout.LayoutParams(-1, -1))
        card.addView(gauge)
        val rails = horizontal()
        rails.addView(label("CPU  —", accent, 10f, true), weighted())
        rails.addView(label("GPU  —", accent, 10f, true), weighted())
        card.addView(rails)
    }

    private fun dragListener(): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        return View.OnTouchListener { view, event ->
            val lp = windowParams ?: return@OnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = lp.x; startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (event.rawX - downX).toInt()
                    lp.y = (startY + (event.rawY - downY).toInt()).coerceAtLeast(0)
                    runCatching { windows.updateViewLayout(view, lp) }
                    true
                }
                else -> false
            }
        }
    }

    private fun horizontal() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun metric(name: String, value: String, tint: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(name, tint, 9f, true))
        addView(label(value, Color.WHITE, 15f, true))
    }
    private fun label(value: String, tint: Int, size: Float, bold: Boolean) = TextView(this).apply {
        text = value; setTextColor(tint); textSize = size; gravity = Gravity.CENTER_VERTICAL
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun action(value: String, tint: Int, onClick: () -> Unit) = TextView(this).apply {
        text = value; setTextColor(tint); textSize = 10f; setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER; isClickable = true; setOnClickListener { onClick() }
    }
    private fun gap(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }
    private fun weighted() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun shape(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = radius.toFloat(); setStroke(dp(1), stroke)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        root?.let { runCatching { windows.removeView(it) } }
        root = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.gamecore.overlay.STOP"
        private const val KEY_OVERLAY = "selected_overlay"
        private val RED = Color.rgb(255, 77, 99)
        private val GREEN = Color.rgb(70, 235, 150)
        private val MUTED = Color.rgb(185, 174, 178)
    }
}
