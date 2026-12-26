package com.gamecore.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.gamecore.booster.BoosterEngine
import com.gamecore.capture.CaptureActivity
import com.gamecore.recognition.ForegroundAppTracker
import com.gamecore.runtime.GameCoreSettings
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * In-game overlay with four live-switching layouts (Core, Compact, X Mode, Nostalgia).
 *
 * It runs as a foreground service so Android does not kill it once a game takes the screen, and it
 * owns the booster session: started with [EXTRA_GAME_PACKAGE] it applies the booster, watches for
 * the game closing, and restores everything it changed when the session ends or the service dies.
 *
 * Every layout uses a WRAP_CONTENT window, so transparent areas stay touchable for the game.
 * Telemetry that Android does not expose to a normal app (FPS, CPU, GPU) shows a dash instead
 * of an invented number.
 */
class GameOverlayService : Service() {
    private lateinit var windows: WindowManager
    private lateinit var controls: OverlayControls
    private val handler = Handler(Looper.getMainLooper())
    private val roots = ArrayList<View>()
    private val refreshers = ArrayList<() -> Unit>()
    private var snap = OverlayControls.Snapshot()

    private var compactTab = CompactTab.MONITOR
    private var drawerExpanded = false
    private var coreLeftOpen = true
    private var coreRightOpen = true
    private var counter = 0
    private var stopwatchStart = 0L

    private lateinit var booster: BoosterEngine
    private lateinit var tracker: ForegroundAppTracker
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private var gamePackage: String? = null
    private var sessionStartedAt = 0L
    private var gameSeen = false
    private var leftSince = 0L
    private var checking = false
    private var ending = false
    private var destroyed = false

    private enum class Overlay(val label: String) {
        CORE("Core Mode"), COMPACT("Compact"), X_MODE("X Mode"), NOSTALGIA("Nostalgia");

        fun next() = entries[(ordinal + 1) % entries.size]
    }

    private enum class CompactTab(val label: String, val icon: String) {
        MONITOR("Monitor", OverlayIcons.PULSE),
        TOOLS("Tools", OverlayIcons.GRID),
        QUICK("Quick", OverlayIcons.BOLT),
        LEVELS("Levels", OverlayIcons.LEVELS)
    }

    private enum class Tool(val label: String, val icon: String, val primary: Boolean) {
        SCREENSHOT("Screenshot", OverlayIcons.SCREENSHOT, true),
        RECORD("Record", OverlayIcons.RECORD, true),
        TIMER("Timer", OverlayIcons.TIMER, false),
        COUNTER("Counter", OverlayIcons.COUNTER, false),
        STOPWATCH("Stopwatch", OverlayIcons.STOPWATCH, false),
        BOOST("Boost", OverlayIcons.BOOST, false)
    }

    private enum class Toggle(val label: String, val short: String, val icon: String) {
        DND("Do not disturb", "DND", OverlayIcons.DND),
        VIBRATION("Vibration", "Vibration", OverlayIcons.VIBRATION),
        POPUPS("Small popups", "Popups", OverlayIcons.POPUPS)
    }

    private enum class Level(val label: String, val icon: String) {
        VOLUME("Volume", OverlayIcons.VOLUME),
        BRIGHTNESS("Brightness", OverlayIcons.BRIGHTNESS)
    }

    private val prefs by lazy { getSharedPreferences("gamecore_overlay", MODE_PRIVATE) }
    private var overlay: Overlay
        get() = runCatching { Overlay.valueOf(prefs.getString(KEY_OVERLAY, Overlay.CORE.name) ?: Overlay.CORE.name) }
            .getOrDefault(Overlay.CORE)
        set(value) {
            prefs.edit().putString(KEY_OVERLAY, value.name).apply()
        }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WINDOW_SERVICE) as WindowManager
        controls = OverlayControls(this)
        booster = BoosterEngine(this)
        tracker = ForegroundAppTracker(this)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires this within seconds of startForegroundService(), so it comes first.
        startOverlayForeground()

        if (intent?.action == ACTION_STOP) {
            endSession("Overlay closed", closeOverlay = true)
            return START_NOT_STICKY
        }

        val requested = intent?.getStringExtra(EXTRA_GAME_PACKAGE)
        if (requested != null && !ending) beginSession(requested)

        if (Settings.canDrawOverlays(this)) {
            render()
        } else if (gamePackage != null) {
            // No overlay permission, but the booster session still needs its restore-on-exit watcher.
            clearWindows()
            startTicker()
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // Window management -----------------------------------------------------------------------

    private fun render() {
        clearWindows()
        snap = controls.snapshot()
        when (overlay) {
            Overlay.CORE -> buildCore()
            Overlay.COMPACT -> addWindow(buildCompact(), Gravity.TOP or Gravity.START, dp(36), dp(28), true)
            Overlay.X_MODE -> addWindow(buildXMode(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, false)
            Overlay.NOSTALGIA -> addWindow(buildNostalgia(), Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 0, false)
        }
        startTicker()
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, TICK_MS)
    }

    private fun clearWindows() {
        for (view in roots) runCatching { windows.removeView(view) }
        roots.clear()
        refreshers.clear()
    }

    private fun addWindow(view: View, grav: Int, x: Int, y: Int, draggable: Boolean) {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = grav
        lp.x = x
        lp.y = y
        // Stay inside the safe area so no part of the overlay ends up under the camera cutout.
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        if (draggable) view.setOnTouchListener(dragListener(lp))
        val added = runCatching { windows.addView(view, lp) }
        if (added.isSuccess) roots.add(view)
    }

    private fun dragListener(lp: WindowManager.LayoutParams): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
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

    // Live updates ----------------------------------------------------------------------------

    /** Runs [block] now and again on every tick so the widget follows the latest readings. */
    private fun live(block: () -> Unit) {
        block()
        refreshers.add(block)
    }

    private fun tick() {
        snap = controls.snapshot()
        for (refresh in refreshers.toList()) runCatching { refresh() }
        watchSession()
    }

    // Actions ---------------------------------------------------------------------------------

    private fun isOn(toggle: Toggle): Boolean = when (toggle) {
        Toggle.DND -> controls.isDnd()
        Toggle.VIBRATION -> controls.isVibrate()
        Toggle.POPUPS -> controls.popupsEnabled()
    }

    private fun flip(toggle: Toggle) {
        when (toggle) {
            Toggle.DND -> controls.toggleDnd()
            Toggle.VIBRATION -> controls.toggleVibrate()
            Toggle.POPUPS -> controls.togglePopups()
        }
        handler.postDelayed({ tick() }, 300L)
    }

    private fun onTool(tool: Tool) {
        when (tool) {
            Tool.COUNTER -> {
                counter += 1
                toast("Counter: $counter")
            }
            Tool.STOPWATCH -> {
                if (stopwatchStart == 0L) {
                    stopwatchStart = SystemClock.elapsedRealtime()
                    toast("Stopwatch started")
                } else {
                    val seconds = (SystemClock.elapsedRealtime() - stopwatchStart) / 1000L
                    stopwatchStart = 0L
                    toast(String.format(Locale.US, "Stopwatch: %02d:%02d", seconds / 60L, seconds % 60L))
                }
            }
            Tool.SCREENSHOT -> openCapture(screenshot = true)
            Tool.RECORD -> openCapture(screenshot = false)
            Tool.BOOST -> boostNow()
            Tool.TIMER -> toast("Timer is not available yet")
        }
    }

    private fun toast(message: String, long: Boolean = false) {
        if (destroyed) return
        Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    private fun openCapture(screenshot: Boolean) {
        val capture = Intent(this, CaptureActivity::class.java)
            .putExtra(CaptureActivity.EXTRA_SCREENSHOT, screenshot)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(capture) }.onFailure { toast("Could not open screen capture") }
    }

    // Booster session -------------------------------------------------------------------------

    private fun beginSession(pkg: String) {
        gamePackage = pkg
        sessionStartedAt = SystemClock.elapsedRealtime()
        gameSeen = false
        leftSince = 0L
        val mode = GameCoreSettings(this).load().selectedMode
        worker.execute {
            val report = runCatching { booster.start(pkg, mode) }.getOrNull()
            handler.post {
                if (report != null) toast("Boost: ${report.summary()}", long = true)
                else toast("Boost could not start")
            }
        }
    }

    /** One-off background trim from the Boost button. The toast shows what was really measured. */
    private fun boostNow() {
        toast("Trimming background apps\u2026")
        worker.execute {
            val step = runCatching { booster.boostNow().steps.firstOrNull() }.getOrNull()
            handler.post { toast(step?.detail ?: "Boost failed", long = true) }
        }
    }

    /** Ends the session when the game has been out of the foreground for a while. */
    private fun watchSession() {
        val game = gamePackage ?: return
        if (ending || checking || !tracker.hasUsageAccess()) return
        checking = true
        worker.execute {
            val current = runCatching { tracker.currentForegroundPackage() }.getOrNull()
            handler.post {
                checking = false
                onForeground(game, current)
            }
        }
    }

    private fun onForeground(game: String, current: String?) {
        if (ending || destroyed || game != gamePackage) return
        val now = SystemClock.elapsedRealtime()
        when {
            // Screen off, or a long-running foreground app produced no recent event: unknown, keep going.
            current == null -> Unit
            current == game -> {
                gameSeen = true
                leftSince = 0L
            }
            // Notification shade, permission and capture dialogs.
            current == SYSTEM_UI -> Unit
            gameSeen -> {
                if (leftSince == 0L) leftSince = now
                if (now - leftSince >= LEAVE_GRACE_MS) endSession("Game closed", closeOverlay = true)
            }
            now - sessionStartedAt >= NEVER_STARTED_MS -> endSession("Game did not start", closeOverlay = true)
        }
    }

    /** Restores what the booster changed, then optionally closes the overlay. Safe to call twice. */
    private fun endSession(reason: String, closeOverlay: Boolean) {
        if (ending) return
        ending = true
        handler.removeCallbacks(ticker)
        worker.execute {
            val report = runCatching { booster.stop() }.getOrNull()
            handler.post {
                val restored = report?.takeIf { it.steps.isNotEmpty() }
                toast(if (restored != null) "$reason. Restored: ${restored.summary()}" else reason)
                if (closeOverlay) stopSelf()
            }
        }
    }

    private fun startOverlayForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "GameCore overlay", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop = Intent(this, GameOverlayService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 7304, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("GameCore overlay active")
            .setContentText("Tap Stop to close the overlay and restore your settings.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPending).build())
        packageManager.getLaunchIntentForPackage(packageName)?.let { open ->
            builder.setContentIntent(
                PendingIntent.getActivity(
                    this, 7303, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        val notification = builder.build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    // Formatting ------------------------------------------------------------------------------

    private fun pct(value: Int?): String = if (value != null) "$value%" else DASH

    private fun gb(value: Float?): String = if (value != null) String.format(Locale.US, "%.1fG", value) else DASH

    private fun temp(value: Float?): String = if (value != null) String.format(Locale.US, "%.1f\u00b0", value) else DASH

    private fun percent(fraction: Float): String = (fraction * 100f).roundToInt().toString()

    private fun modeLabel(): String = (controls.selectedMode() ?: DASH).uppercase()

    // View helpers ----------------------------------------------------------------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpf(value: Float): Float = value * resources.displayMetrics.density

    private fun fixedFrame(w: Int, h: Int): FrameLayout {
        val frame = FrameLayout(this)
        frame.minimumWidth = dp(w)
        frame.minimumHeight = dp(h)
        return frame
    }

    private fun FrameLayout.put(child: View, x: Int, y: Int, w: Int, h: Int) {
        val lp = FrameLayout.LayoutParams(dp(w), dp(h))
        lp.leftMargin = dp(x)
        lp.topMargin = dp(y)
        addView(child, lp)
    }

    private fun tv(
        value: String,
        sp: Float,
        color: Int,
        bold: Boolean = false,
        spacing: Float = 0f,
        gravity: Int = Gravity.START or Gravity.CENTER_VERTICAL
    ): TextView {
        val view = TextView(this)
        view.text = value
        view.textSize = sp
        view.setTextColor(color)
        view.includeFontPadding = false
        view.maxLines = 1
        view.ellipsize = TextUtils.TruncateAt.END
        view.letterSpacing = spacing
        view.gravity = gravity
        if (bold) view.typeface = Typeface.DEFAULT_BOLD
        return view
    }

    private fun styledStat(label: String, value: String): CharSequence {
        val sb = SpannableStringBuilder()
        sb.append(label)
        sb.append(' ')
        sb.setSpan(ForegroundColorSpan(Pal.MUTED), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val start = sb.length
        sb.append(value)
        sb.setSpan(ForegroundColorSpan(Color.WHITE), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun chip(label: String, w: Int, h: Int, sp: Float): TextView {
        val view = tv(label, sp, Color.rgb(255, 208, 213), true, 0.05f, Gravity.CENTER)
        val wf = w.toFloat()
        val hf = h.toFloat()
        view.background = PolyDrawable(
            Color.argb(46, 255, 50, 80),
            Color.argb(160, 255, 77, 99),
            dpf(1f),
            floatArrayOf(6f, 0f, wf, 0f, wf - 6f, hf, 0f, hf),
            wf,
            hf
        )
        return view
    }

    private fun rule(): View {
        val view = View(this)
        view.setBackgroundColor(Color.argb(40, 255, 255, 255))
        return view
    }

    private fun accentBar(): View {
        val view = View(this)
        view.setBackgroundColor(Pal.CRIMSON)
        return view
    }

    private fun switchButton(size: Int): CircleIconButton {
        val button = CircleIconButton(
            this,
            OverlayIcons.SWITCH,
            "Switch overlay layout, next is ${overlay.next().label}",
            size
        )
        button.setOnClickListener {
            overlay = overlay.next()
            render()
        }
        return button
    }

    private fun closeButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.CLOSE, "Close overlay", size)
        button.setOnClickListener { endSession("Overlay closed", closeOverlay = true) }
        return button
    }

    private fun toolButton(tool: Tool): CircleIconButton {
        val button = CircleIconButton(this, tool.icon, tool.label, 44)
        if (tool.primary) button.primary()
        button.setOnClickListener { onTool(tool) }
        return button
    }

    private fun toolTile(tool: Tool): TileButton {
        val tile = TileButton(this, tool.icon, tool.label)
        if (tool.primary) tile.markPrimary()
        tile.setOnClickListener { onTool(tool) }
        return tile
    }

    private fun toggleTile(toggle: Toggle): TileButton {
        val tile = TileButton(this, toggle.icon, toggle.short)
        tile.setOnClickListener { flip(toggle) }
        live { tile.setActive(isOn(toggle)) }
        return tile
    }

    private fun circleToggle(toggle: Toggle): CircleIconButton {
        val button = CircleIconButton(this, toggle.icon, toggle.label, 44)
        button.setOnClickListener { flip(toggle) }
        live { button.setOn(isOn(toggle)) }
        return button
    }

    /** Icon, slider and value in one row. Volume and brightness talk to the system directly. */
    private fun levelRow(level: Level): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(IconView(this, level.icon, Pal.CRIMSON_LIGHT), LinearLayout.LayoutParams(dp(18), dp(18)))

        val slider = LevelSlider(this)
        slider.contentDescription = level.label
        val value = tv(DASH, 12f, Pal.TEXT, true, 0f, Gravity.END or Gravity.CENTER_VERTICAL)

        when (level) {
            Level.VOLUME -> {
                slider.onLevel = { fraction ->
                    controls.setVolume(fraction)
                    value.text = percent(fraction)
                }
                live {
                    if (!slider.dragging) {
                        slider.level = controls.volume()
                        value.text = percent(slider.level)
                    }
                }
            }
            Level.BRIGHTNESS -> {
                slider.onBlockedTouch = { controls.requestWriteSettings() }
                slider.onLevel = { fraction ->
                    controls.setBrightness(fraction)
                    value.text = percent(fraction)
                }
                live {
                    slider.blocked = !controls.canWriteSettings()
                    if (!slider.dragging) slider.level = controls.brightness()
                    value.text = if (slider.blocked) DASH else percent(slider.level)
                }
            }
        }

        val sliderParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        sliderParams.marginStart = dp(8)
        sliderParams.marginEnd = dp(8)
        row.addView(slider, sliderParams)
        row.addView(value, LinearLayout.LayoutParams(dp(30), WRAP))
        return row
    }

    private fun statPair(parent: FrameLayout, label: String, x: Int, y: Int, w: Int, value: () -> String) {
        parent.put(tv(label, 10f, Pal.MUTED, true, 0.1f), x, y, w, 12)
        val view = tv(value(), 16f, Color.WHITE, true)
        live { view.text = value() }
        parent.put(view, x, y + 14, w, 22)
    }

    private fun statsRow(items: List<Pair<String, () -> String>>): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        items.forEachIndexed { index, item ->
            val view = TextView(this)
            view.textSize = 11f
            view.includeFontPadding = false
            view.maxLines = 1
            live { view.text = styledStat(item.first, item.second()) }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            if (index > 0) lp.marginStart = dp(14)
            row.addView(view, lp)
        }
        return row
    }

    // Core: two panels pulled in from the screen edges ------------------------------------------

    private fun buildCore() {
        if (coreLeftOpen) {
            addWindow(coreLeftSlab(), Gravity.START or Gravity.CENTER_VERTICAL, 0, 0, false)
        } else {
            addWindow(edgeStub(true, "Show monitor panel") {
                coreLeftOpen = true
                render()
            }, Gravity.START or Gravity.CENTER_VERTICAL, 0, 0, false)
        }

        if (coreRightOpen) {
            addWindow(coreRightSlab(), Gravity.END or Gravity.CENTER_VERTICAL, 0, 0, false)
        } else {
            addWindow(edgeStub(false, "Show tools panel") {
                coreRightOpen = true
                render()
            }, Gravity.END or Gravity.CENTER_VERTICAL, 0, 0, false)
        }
    }

    /**
     * The tab left on the screen edge while a Core panel is retracted. It is a sized frame, never a
     * bare View: a bare View as a WRAP_CONTENT window root grows to fill the screen.
     */
    private fun edgeStub(left: Boolean, description: String, onClick: () -> Unit): View {
        val stub = fixedFrame(STUB_W, STUB_H)
        stub.background = ChevronPanelDrawable(
            left, STUB_W.toFloat(), STUB_H.toFloat(), 14f, 14f, 20f, 0.5f, false, BandGlyph.SHOW, dpf(1f)
        )
        stub.isClickable = true
        stub.isFocusable = true
        stub.contentDescription = description
        stub.setOnClickListener { onClick() }
        return stub
    }

    /** Transparent touch area over the band's point; tapping it retracts the panel. */
    private fun bandHandle(description: String, onClick: () -> Unit): View {
        val handle = View(this)
        handle.isClickable = true
        handle.isFocusable = true
        handle.contentDescription = description
        handle.setOnClickListener { onClick() }
        return handle
    }

    private fun coreLeftSlab(): View {
        val slab = fixedFrame(CORE_LEFT_W, CORE_LEFT_H)
        slab.background = ChevronPanelDrawable(
            true, CORE_LEFT_W.toFloat(), CORE_LEFT_H.toFloat(),
            34f, 36f, 26f, 0.34f, true, BandGlyph.HIDE, dpf(1f)
        )
        val apex = (CORE_LEFT_H * 0.34f).toInt()
        slab.put(bandHandle("Hide monitor panel") {
            coreLeftOpen = false
            render()
        }, CORE_LEFT_W - 52, apex - 48, 52, 96)
        slab.put(tv("MONITOR", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 18, 12, 90, 16)
        slab.put(switchButton(32), 160, 6, 32, 32)
        slab.put(closeButton(32), 196, 6, 32, 32)

        slab.put(RingGauge(this, "CPU"), 20, 46, 64, 64)
        slab.put(RingGauge(this, "GPU"), 94, 46, 64, 64)
        slab.put(tv(DASH, 26f, Color.WHITE, true), 172, 46, 56, 32)
        slab.put(tv("FPS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 172, 78, 56, 14)
        slab.put(tv("FRAME $DASH", 10f, Pal.MUTED), 172, 94, 56, 14)
        slab.put(chip(modeLabel(), 150, 22, 9.5f), 20, 118, 150, 22)

        slab.put(tv("RAM", 11f, Pal.CRIMSON_LIGHT, true, 0.1f), 20, 150, 40, 14)
        val ramValue = tv(DASH, 12f, Color.WHITE, true, 0f, Gravity.END or Gravity.CENTER_VERTICAL)
        val ramBar = SegmentBar(this)
        live {
            ramValue.text = gb(snap.ramUsedGb)
            ramBar.fraction = snap.ramUsedFraction
        }
        slab.put(ramValue, 120, 150, 100, 14)
        slab.put(ramBar, 16, 168, 218, 14)

        statPair(slab, "BATTERY", 20, 194, 100) { pct(snap.batteryPercent) }
        statPair(slab, "BAT TEMP", 130, 194, 100) { temp(snap.batteryTempC) }
        return slab
    }

    private fun coreRightSlab(): View {
        val slab = fixedFrame(CORE_RIGHT_W, CORE_RIGHT_H)
        slab.background = ChevronPanelDrawable(
            false, CORE_RIGHT_W.toFloat(), CORE_RIGHT_H.toFloat(),
            34f, 36f, 26f, 0.34f, true, BandGlyph.HIDE, dpf(1f)
        )
        val apex = (CORE_RIGHT_H * 0.34f).toInt()
        slab.put(bandHandle("Hide tools panel") {
            coreRightOpen = false
            render()
        }, 0, apex - 48, 52, 96)

        // Content sits to the right of the band, so everything is shifted by this much.
        val ox = 40
        slab.put(tv("TOOLS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 32 + ox, 12, 100, 16)
        Tool.entries.forEachIndexed { index, tool ->
            slab.put(toolButton(tool), 46 + ox + (index % 3) * 68, 36 + (index / 3) * 52, 44, 44)
        }
        slab.put(tv("QUICK CONTROLS", 10f, Pal.MUTED, true, 0.14f), 32 + ox, 142, 200, 14)
        Toggle.entries.forEachIndexed { index, toggle ->
            slab.put(circleToggle(toggle), 46 + ox + index * 68, 160, 44, 44)
        }
        slab.put(levelRow(Level.VOLUME), 28 + ox, 214, 222, 44)
        slab.put(levelRow(Level.BRIGHTNESS), 28 + ox, 258, 222, 44)
        return slab
    }

    // Compact: small card with a tab rail ---------------------------------------------------------

    private fun buildCompact(): View {
        val card = fixedFrame(300, 256)
        card.background = PolyDrawable(
            Pal.GLASS,
            Pal.GLASS_EDGE,
            dpf(1f),
            cutPoints(300f, 256f, 14f, 0f, 14f, 0f),
            300f,
            256f
        )
        CompactTab.entries.forEachIndexed { index, tab -> card.put(railTab(tab), 0, 8 + index * 60, 60, 56) }
        card.put(rule(), 60, 10, 1, 236)
        card.put(tv("GAMECORE", 10f, Pal.CRIMSON_LIGHT, true, 0.16f), 72, 12, 120, 16)
        card.put(switchButton(32), 220, 6, 32, 32)
        card.put(closeButton(32), 256, 6, 32, 32)

        val content = fixedFrame(216, 200)
        when (compactTab) {
            CompactTab.MONITOR -> compactMonitor(content)
            CompactTab.TOOLS -> compactTools(content)
            CompactTab.QUICK -> compactQuick(content)
            CompactTab.LEVELS -> compactLevels(content)
        }
        card.put(content, 72, 44, 216, 200)
        return card
    }

    private fun railTab(tab: CompactTab): View {
        val selected = compactTab == tab
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        box.isClickable = true
        box.isFocusable = true
        box.contentDescription = tab.label
        if (selected) box.setBackgroundColor(Color.argb(48, 255, 50, 80))
        val tint = if (selected) Pal.CRIMSON else Pal.MUTED
        box.addView(IconView(this, tab.icon, tint), LinearLayout.LayoutParams(dp(22), dp(22)))
        val captionParams = LinearLayout.LayoutParams(WRAP, WRAP)
        captionParams.topMargin = dp(3)
        box.addView(
            tv(tab.label.uppercase(), 10f, if (selected) Color.WHITE else Pal.MUTED, true, 0.04f, Gravity.CENTER),
            captionParams
        )
        box.setOnClickListener {
            compactTab = tab
            render()
        }
        return box
    }

    private fun compactMonitor(c: FrameLayout) {
        c.put(tv(DASH, 30f, Color.WHITE, true), 0, 0, 52, 40)
        c.put(tv("FPS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 50, 14, 40, 16)
        c.put(chip(modeLabel(), 116, 22, 9f), 100, 2, 116, 22)
        c.put(tv("FRAME $DASH ms", 10f, Pal.MUTED, false, 0f, Gravity.END or Gravity.CENTER_VERTICAL), 100, 28, 116, 14)

        listOf("CPU", "GPU", "RAM").forEachIndexed { index, name ->
            val y = 52 + index * 28
            c.put(tv(name, 11f, Pal.CRIMSON_LIGHT, true, 0.1f), 0, y, 34, 24)
            val bar = SegmentBar(this)
            val value = tv(DASH, 12f, Color.WHITE, true, 0f, Gravity.END or Gravity.CENTER_VERTICAL)
            if (name == "RAM") {
                live {
                    bar.fraction = snap.ramUsedFraction
                    value.text = gb(snap.ramUsedGb)
                }
            }
            c.put(bar, 38, y + 5, 128, 14)
            c.put(value, 168, y, 48, 24)
        }

        statPair(c, "BATTERY", 0, 148, 100) { pct(snap.batteryPercent) }
        statPair(c, "BAT TEMP", 112, 148, 100) { temp(snap.batteryTempC) }
    }

    private fun compactTools(c: FrameLayout) {
        Tool.entries.forEachIndexed { index, tool ->
            c.put(toolTile(tool), (index % 3) * 75, 8 + (index / 3) * 68, 66, 58)
        }
    }

    private fun compactQuick(c: FrameLayout) {
        Toggle.entries.forEachIndexed { index, toggle -> c.put(toggleTile(toggle), index * 75, 8, 66, 58) }
        val hint = tv("", 10f, Pal.MUTED, false, 0f, Gravity.TOP or Gravity.START)
        hint.maxLines = 3
        live {
            hint.text = if (controls.hasDndAccess()) "" else "DND needs Do Not Disturb access. Tap DND to grant it."
        }
        c.put(hint, 0, 80, 216, 44)
    }

    private fun compactLevels(c: FrameLayout) {
        c.put(levelRow(Level.VOLUME), 0, 8, 216, 44)
        c.put(levelRow(Level.BRIGHTNESS), 0, 56, 216, 44)
        val hint = tv("", 10f, Pal.MUTED, false, 0f, Gravity.TOP or Gravity.START)
        hint.maxLines = 3
        live {
            hint.text = if (controls.canWriteSettings()) "" else "Brightness needs Modify system settings. Tap the slider to grant it."
        }
        c.put(hint, 0, 108, 216, 44)
    }

    // X Mode: console docked to the bottom edge with a pull-up drawer ------------------------------

    private fun buildXMode(): View {
        val extra = if (drawerExpanded) 108 else 0
        val root = fixedFrame(640, 150 + extra)
        if (drawerExpanded) root.put(buildDrawer(), 60, 0, 520, 100)
        root.put(buildDock(), 0, extra, 640, 150)
        return root
    }

    private fun buildDrawer(): View {
        val drawer = fixedFrame(520, 100)
        drawer.background = PolyDrawable(
            Pal.GLASS,
            Pal.GLASS_EDGE,
            dpf(1f),
            floatArrayOf(18f, 0f, 502f, 0f, 520f, 100f, 0f, 100f),
            520f,
            100f
        )
        Toggle.entries.forEachIndexed { index, toggle -> drawer.put(toggleTile(toggle), 22 + index * 72, 20, 66, 58) }
        drawer.put(rule(), 250, 14, 1, 72)
        drawer.put(levelRow(Level.VOLUME), 266, 4, 234, 44)
        drawer.put(levelRow(Level.BRIGHTNESS), 266, 48, 234, 44)
        return drawer
    }

    private fun buildDock(): View {
        val dock = fixedFrame(640, 150)
        dock.background = PolyDrawable(
            Pal.GLASS,
            Pal.GLASS_EDGE,
            dpf(1f),
            floatArrayOf(0f, 150f, 0f, 74f, 34f, 38f, 214f, 38f, 248f, 6f, 392f, 6f, 426f, 38f, 606f, 38f, 640f, 74f, 640f, 150f),
            640f,
            150f
        )
        dock.put(accentBar(), 252, 5, 136, 3)

        val hub = LinearLayout(this)
        hub.orientation = LinearLayout.HORIZONTAL
        hub.gravity = Gravity.CENTER
        hub.isClickable = true
        hub.isFocusable = true
        hub.contentDescription = if (drawerExpanded) "Hide switches and sliders" else "Show switches and sliders"
        hub.addView(tv(modeLabel(), 10.5f, Color.rgb(255, 208, 213), true, 0.08f, Gravity.CENTER), LinearLayout.LayoutParams(0, WRAP, 1f))
        val chevron = IconView(this, OverlayIcons.CHEVRON, Pal.CRIMSON_LIGHT)
        chevron.rotation = if (drawerExpanded) 180f else 0f
        val chevronParams = LinearLayout.LayoutParams(dp(14), dp(14))
        chevronParams.marginStart = dp(6)
        hub.addView(chevron, chevronParams)
        hub.setOnClickListener {
            drawerExpanded = !drawerExpanded
            render()
        }
        dock.put(hub, 248, 8, 144, 40)

        val fps = LinearLayout(this)
        fps.orientation = LinearLayout.HORIZONTAL
        fps.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        fps.addView(tv(DASH, 44f, Color.WHITE, true), LinearLayout.LayoutParams(WRAP, WRAP))
        val fpsLabelParams = LinearLayout.LayoutParams(WRAP, WRAP)
        fpsLabelParams.marginStart = dp(6)
        fps.addView(tv("FPS", 11f, Pal.CRIMSON_LIGHT, true, 0.22f), fpsLabelParams)
        dock.put(fps, 214, 48, 212, 52)
        dock.put(tv("FRAME $DASH ms", 11f, Pal.MUTED, false, 0.05f, Gravity.CENTER), 214, 102, 212, 16)

        dock.put(RingGauge(this, "CPU"), 18, 48, 64, 64)
        dock.put(RingGauge(this, "GPU"), 90, 48, 64, 64)
        val summary = tv("", 10.5f, Pal.TEXT)
        live { summary.text = "RAM ${gb(snap.ramUsedGb)}  \u00b7  BAT ${pct(snap.batteryPercent)}  \u00b7  ${temp(snap.batteryTempC)}" }
        dock.put(summary, 18, 118, 192, 16)

        Tool.entries.forEachIndexed { index, tool ->
            dock.put(toolButton(tool), 444 + (index % 3) * 52, 48 + (index / 3) * 52, 44, 44)
        }
        dock.put(switchButton(38), 550, 0, 38, 38)
        dock.put(closeButton(38), 592, 0, 38, 38)
        return dock
    }

    // Nostalgia: retro bar docked to the top edge with the controls underneath ----------------------

    private fun slab(w: Int): FrameLayout {
        val frame = fixedFrame(w, 52)
        frame.background = PolyDrawable(
            Pal.GLASS,
            Pal.GLASS_EDGE,
            dpf(1f),
            floatArrayOf(0f, 0f, w.toFloat(), 0f, w - 12f, 52f, 12f, 52f),
            w.toFloat(),
            52f
        )
        return frame
    }

    private fun levelSlab(level: Level): View {
        val frame = slab(210)
        frame.put(levelRow(level), 18, 4, 174, 44)
        return frame
    }

    private fun toggleSlab(): View {
        val frame = slab(172)
        Toggle.entries.forEachIndexed { index, toggle -> frame.put(circleToggle(toggle), 12 + index * 52, 4, 44, 44) }
        return frame
    }

    private fun buildNostalgia(): View {
        val root = fixedFrame(700, 188)
        val bar = fixedFrame(700, 128)
        bar.background = PolyDrawable(
            Pal.GLASS,
            Pal.GLASS_EDGE,
            dpf(1f),
            floatArrayOf(0f, 0f, 700f, 0f, 700f, 80f, 664f, 128f, 36f, 128f, 0f, 80f),
            700f,
            128f
        )
        val inner = View(this)
        inner.background = PolyDrawable(
            Color.TRANSPARENT,
            Color.argb(96, 255, 77, 99),
            dpf(1f),
            floatArrayOf(4f, 0f, 696f, 0f, 696f, 78.7f, 662f, 124f, 38f, 124f, 4f, 78.7f),
            700f,
            128f
        )
        bar.put(inner, 0, 0, 700, 128)

        bar.put(
            statsRow(listOf<Pair<String, () -> String>>("CPU" to { DASH }, "GPU" to { DASH }, "RAM" to { gb(snap.ramUsedGb) })),
            24, 8, 200, 20
        )
        bar.put(
            statsRow(listOf<Pair<String, () -> String>>("TEMP" to { temp(snap.batteryTempC) }, "BAT" to { pct(snap.batteryPercent) })),
            476, 8, 200, 20
        )

        listOf(Tool.SCREENSHOT, Tool.RECORD, Tool.TIMER).forEachIndexed { index, tool ->
            bar.put(toolButton(tool), 32 + index * 54, 44, 44, 44)
        }
        listOf(Tool.COUNTER, Tool.STOPWATCH, Tool.BOOST).forEachIndexed { index, tool ->
            bar.put(toolButton(tool), 516 + index * 54, 44, 44, 44)
        }
        bar.put(switchButton(36), 206, 48, 36, 36)
        bar.put(closeButton(36), 458, 48, 36, 36)

        bar.put(FpsDial(this), 230, 4, 240, 94)
        bar.put(chip(modeLabel(), 150, 20, 9.5f), 275, 102, 150, 20)
        bar.put(accentBar(), 44, 125, 106, 3)
        bar.put(accentBar(), 550, 125, 106, 3)

        root.put(bar, 0, 0, 700, 128)
        root.put(levelSlab(Level.VOLUME), 20, 136, 210, 52)
        root.put(toggleSlab(), 264, 136, 172, 52)
        root.put(levelSlab(Level.BRIGHTNESS), 470, 136, 210, 52)
        return root
    }

    override fun onDestroy() {
        destroyed = true
        running = false
        handler.removeCallbacksAndMessages(null)
        clearWindows()
        // If the service is killed or stopped some other way, still put the phone back as it was.
        if (!ending) worker.execute { runCatching { booster.stop() } }
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.gamecore.overlay.STOP"
        const val EXTRA_GAME_PACKAGE = "com.gamecore.overlay.GAME_PACKAGE"

        /** True while the service is alive, so the dashboard can show the real overlay state. */
        @Volatile
        var running: Boolean = false
            private set

        private const val KEY_OVERLAY = "selected_overlay"
        private const val CORE_LEFT_W = 292
        private const val CORE_LEFT_H = 250
        private const val CORE_RIGHT_W = 300
        private const val CORE_RIGHT_H = 310
        private const val STUB_W = 34
        private const val STUB_H = 120
        private const val TICK_MS = 1500L
        private const val LEAVE_GRACE_MS = 20_000L
        private const val NEVER_STARTED_MS = 60_000L
        private const val SYSTEM_UI = "com.android.systemui"
        private const val CHANNEL = "gamecore_overlay_service"
        private const val NOTIFICATION_ID = 7305
        private const val DASH = "\u2014"
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
