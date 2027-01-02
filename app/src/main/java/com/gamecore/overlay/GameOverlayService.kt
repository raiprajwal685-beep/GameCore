package com.gamecore.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.gamecore.booster.BoostReport
import com.gamecore.booster.BoosterEngine
import com.gamecore.booster.PingProbe
import com.gamecore.capture.CaptureActivity
import com.gamecore.capture.ScreenRecorderService
import com.gamecore.data.local.ManualClassificationStore
import com.gamecore.R
import com.gamecore.data.models.AppCategory
import com.gamecore.perf.HardwareCheck
import com.gamecore.perf.PerfCommands
import com.gamecore.perf.PerfReading
import com.gamecore.perf.PerfSampler
import com.gamecore.recognition.AppClassifier
import com.gamecore.recognition.ForegroundAppTracker
import com.gamecore.runtime.GameCoreSettings
import com.gamecore.core.shizuku.ShizukuController
import com.gamecore.runtime.RootAccess
import com.gamecore.runtime.GameMode
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * In-game overlay with four live-switching layouts (Core, Compact, X Mode, Nostalgia).
 *
 * It runs as a foreground service so Android does not kill it once a game takes the screen, and it
 * owns the booster session: started with [EXTRA_GAME_PACKAGE] it applies the booster, watches for
 * the game closing, and restores everything it changed when the session ends or the service dies.
 *
 * Every layout uses a WRAP_CONTENT window (the Core side panels are full height), so transparent
 * areas stay touchable for the game. Collapsing any layout leaves one slim, draggable trigger.
 * Window roots must always be sized ViewGroups: a bare View root grows to fill the screen.
 * FPS, frame time, CPU and GPU load are not readable by a normal app, so they come from Shizuku
 * or root (see the perf package). Without either, or when the phone does not expose a value, the
 * readout shows a dash and tapping it says why, never an invented number.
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
    private val tools = ToolState()
    private var hudView: TextView? = null
    /** Readout pinned where it is: taps go through it to the game. Per session, reset when it ends. */
    private var hudLocked = false
    private var hudParams: WindowManager.LayoutParams? = null
    private var pingBusy = false
    private val pingWorker: ExecutorService = Executors.newSingleThreadExecutor()

    // Real FPS, frame time, CPU and GPU load, read through Shizuku or root on its own worker.
    private val perfSampler = PerfSampler()
    private val perfWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private var perf = PerfReading()
    private var perfBusy = false
    private var perfAt = 0L

    /** elapsedRealtime until which another app in front is a capture screen, not a closed game. */
    private var captureGraceUntil = 0L

    // Mode colours and animation bookkeeping, see the Accent section.
    private val modeCards = HashMap<GameMode, FeatureCard>()
    private val chevrons = ArrayList<ChevronPanelDrawable>()
    private val accentViews = ArrayList<() -> Unit>()
    private val introKits = HashMap<View, IntroKit>()
    private var shownMode: GameMode? = null
    private var currentTone: Tone = modeTone(GameMode.STANDARD)
    private var transitioning = false
    private var entranceOn = true
    private var sweeper: ValueAnimator? = null
    private var morpher: ValueAnimator? = null

    /** Views that pop in one after another when a Core panel slides in. */
    private class IntroKit {
        val pop = ArrayList<View>()
        val gauges = ArrayList<ReadoutGauge>()
        val wedges = ArrayList<WedgeSlider>()
    }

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

    /**
     * Armed (the dashboard's OVERLAY switch is on): the service stays alive between games and brings
     * the overlay, the booster and the FPS readout up for any game that comes to the front, however
     * it was opened: GameCore's Launch button, the home screen, recents or a notification.
     */
    private var armed = false

    /** Opened by hand with the OVERLAY button, so it shows even with no game in front. */
    private var previewing = false

    /** A game the overlay was hidden for; it is not brought back until another app has been in front. */
    private var suppressedPackage: String? = null
    private var lastCheckedPackage: String? = null
    private var lastCheckedIsGame = false
    @Volatile private var lastDumpWatchAt = 0L
    private var guardAt = 0L
    private var guardBusy = false
    private val idleWatcher = object : Runnable {
        override fun run() {
            idleWatch()
            handler.postDelayed(this, IDLE_WATCH_MS)
        }
    }

    private enum class Overlay(val label: String, val note: String) {
        CORE("Core Mode", "Two full-height side panels"),
        COMPACT("Compact", "One draggable card with tabs"),
        X_MODE("X Mode", "A dock along the bottom edge"),
        NOSTALGIA("Nostalgia", "A slim bar along the top edge"),
        FRAME("Neon Frame", "A glowing outline round the screen"),
        RAIL("Energy Rail", "Two slim rails, tap one to open it"),
        ORBIT("Orbit", "A round hub, tools fan out around it"),
        SOLAR("Solar System", "Orbiting planets with zoom-in tools");

        fun next() = entries[(ordinal + 1) % entries.size]
    }

    private enum class CompactTab(val label: String, val icon: String) {
        MONITOR("Monitor", OverlayIcons.PULSE),
        TOOLS("Tools", OverlayIcons.GRID),
        QUICK("Quick", OverlayIcons.BOLT),
        LEVELS("Levels", OverlayIcons.LEVELS)
    }

    private enum class Tool(val label: String, val short: String, val icon: String, val primary: Boolean) {
        SCREENSHOT("Screenshot", "Screenshot", OverlayIcons.SCREENSHOT, true),
        RECORD("Record", "Record", OverlayIcons.RECORD, true),
        TIMER("Timer", "Timer", OverlayIcons.TIMER, false),
        COUNTER("Counter", "Counter", OverlayIcons.COUNTER, false),
        STOPWATCH("Stopwatch", "Stopwatch", OverlayIcons.STOPWATCH, false),
        BOOST("Boost", "Boost", OverlayIcons.BOOST, false),
        PING("Ping", "Ping", OverlayIcons.PING, false),
        FPS("FPS and load readout", "FPS", OverlayIcons.PULSE, false),
        FLASH("Flashlight", "Torch", OverlayIcons.FLASH, false),
        ROTATION("Rotation lock", "Rotation", OverlayIcons.ROTATE, false),
        MAX_BRIGHT("Max brightness", "Max light", OverlayIcons.BRIGHT_MAX, false),
        LOCK_HUD("Lock readout", "Lock", OverlayIcons.LOCK, false),
        REPORT("Readout report", "Report", OverlayIcons.REPORT, false),
        HARDWARE("Hardware check", "Hardware", OverlayIcons.CHIP, false)
    }

    private enum class Toggle(val label: String, val short: String, val icon: String) {
        DND("Do not disturb", "DND", OverlayIcons.DND),
        VIBRATION("Vibration", "Vibration", OverlayIcons.VIBRATION),
        MUTE("Mute audio", "Mute", OverlayIcons.MUTE)
    }

    private enum class Level(val label: String, val icon: String) {
        VOLUME("Volume", OverlayIcons.VOLUME),
        BRIGHTNESS("Brightness", OverlayIcons.BRIGHTNESS)
    }

    private val prefs by lazy { getSharedPreferences("gamecore_overlay", MODE_PRIVATE) }

    /** One flag for every layout: open shows the layout, closed shows only the slim trigger. */
    private var panelsOpen: Boolean
        get() = prefs.getBoolean(KEY_OPEN, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OPEN, value).apply()
        }

    private fun collapse() {
        transition {
            panelsOpen = false
            render()
        }
    }

    private fun expand() {
        panelsOpen = true
        render()
    }

    /** Side panels, the frame and the rails need a wide screen, so portrait shows the Compact card instead. */
    private fun activeLayout(): Overlay {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val needsWidth = overlay == Overlay.CORE || overlay == Overlay.FRAME || overlay == Overlay.RAIL
        return if (needsWidth && !landscape) Overlay.COMPACT else overlay
    }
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
        val saved = GameCoreSettings(this).load().selectedMode
        shownMode = saved
        currentTone = modeTone(saved)
        Accent.set(currentTone)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires this within seconds of startForegroundService(), so it comes first.
        startOverlayForeground()

        if (intent?.action == ACTION_STOP) {
            // Stop means off, so the next time GameCore opens it does not switch the overlay on again.
            armed = false
            val settings = GameCoreSettings(this)
            settings.save(settings.load().copy(autoLaunchOverlay = false))
            endSession("Overlay closed", closeOverlay = true)
            return START_NOT_STICKY
        }

        val canDraw = Settings.canDrawOverlays(this)
        armed = canDraw && GameCoreSettings(this).load().autoLaunchOverlay
        lastCheckedPackage = null

        val requested = intent?.getStringExtra(EXTRA_GAME_PACKAGE)
        if (requested != null && !ending) {
            if (gamePackage != requested) beginSession(requested)
            suppressedPackage = null
            previewing = false
            // A game is starting: keep the panels out of its way and leave just the trigger.
            panelsOpen = false
        } else if (requested == null && intent?.getBooleanExtra(EXTRA_ARM_ONLY, false) != true) {
            previewing = true
        }

        when {
            canDraw && (gamePackage != null || previewing || !armed) -> render()
            // Armed with nothing to show yet: wait for a game, with no window on screen.
            canDraw -> goIdle()
            // No overlay permission, but the booster session still needs its restore-on-exit watcher.
            gamePackage != null -> {
                clearWindows()
                startTicker()
            }
            else -> stopSelf()
        }
        if (armed) startIdleWatch()
        return START_NOT_STICKY
    }

    // Any game, however it was opened ----------------------------------------------------------

    private fun startIdleWatch() {
        handler.removeCallbacks(idleWatcher)
        handler.postDelayed(idleWatcher, FIRST_WATCH_MS)
    }

    /** No windows, no ticker: just the slow check for a game coming to the front. */
    private fun goIdle() {
        handler.removeCallbacks(ticker)
        clearWindows()
        removeHud()
    }

    /** While armed and with no game attached, looks at what is in front and attaches a game. */
    private fun idleWatch() {
        if (!armed || ending || destroyed || checking || gamePackage != null || !canWatchForeground()) return
        checking = true
        worker.execute {
            val current = runCatching { foregroundForWatch() }.getOrNull()
            val game = current?.takeIf { it != suppressedPackage && isGame(it) }
            handler.post {
                checking = false
                if (current != null && current != SYSTEM_UI && current != suppressedPackage) suppressedPackage = null
                if (game != null && gamePackage == null && !ending && !destroyed && armed) attachGame(game)
            }
        }
    }

    /** The app in front can be read: through Usage access, or through Shizuku or root. */
    private fun canWatchForeground(): Boolean = tracker.hasUsageAccess() || perfSampler.canReadForeground()

    /**
     * The app in front. Usage events first (cheap, but they only show a change in the last 30 seconds);
     * when they say nothing, or Usage access was never granted, the system's own dump through Shizuku
     * or root, no more often than every few seconds. Worker thread only.
     */
    private fun foregroundForWatch(): String? {
        val usage = if (tracker.hasUsageAccess()) tracker.currentForegroundPackage() else null
        if (usage != null) return usage
        val clock = now()
        if (!perfSampler.canReadForeground() || clock - lastDumpWatchAt < DUMP_WATCH_MS) return null
        lastDumpWatchAt = clock
        return perfSampler.foregroundPackage()
    }

    /** The app the FPS reader should measure when no game is attached: whatever is in front, except GameCore. */
    private fun appInFront(): String? {
        val front = perfSampler.foregroundPackage() ?: runCatching { tracker.currentForegroundPackage() }.getOrNull()
        return front?.takeIf { it != packageName && it != SYSTEM_UI && PerfCommands.validPackage(it) }
    }

    /** Same rules as the dashboard's Games list: Android's game category, name hints, then the person's own choice. */
    private fun isGame(pkg: String): Boolean {
        if (pkg == lastCheckedPackage) return lastCheckedIsGame
        val result = if (pkg == packageName || pkg == SYSTEM_UI) false else runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            val label = packageManager.getApplicationLabel(info).toString()
            val manual = ManualClassificationStore(this).readAll()[pkg]
            (manual ?: AppClassifier().classify(info, pkg, label)) == AppCategory.GAME
        }.getOrDefault(false)
        lastCheckedPackage = pkg
        lastCheckedIsGame = result
        return result
    }

    /** A game is in front that GameCore did not launch: do what the Launch button does. */
    private fun attachGame(pkg: String) {
        beginSession(pkg)
        gameSeen = true
        previewing = false
        panelsOpen = false
        render()
    }

    /** The game is over and everything is restored; stay armed for the next one. */
    private fun returnToIdle() {
        ending = false
        gamePackage = null
        gameSeen = false
        leftSince = 0L
        checking = false
        previewing = false
        perf = PerfReading()
        perfBusy = false
        goIdle()
        startIdleWatch()
    }

    /** The overlay's own close button. Armed: hide for this game only. Otherwise: close for good. */
    private fun closeFromOverlay() {
        suppressedPackage = gamePackage ?: suppressedPackage
        endSession(
            if (armed) "Overlay hidden. It comes back for the next game" else "Overlay closed",
            closeOverlay = !armed
        )
    }

    // Window management -----------------------------------------------------------------------

    private fun render(animate: Boolean = true) {
        entranceOn = animate && animationsOn()
        val nextLayout = if (panelsOpen) activeLayout() else null
        if (nextLayout == Overlay.FRAME && lastRenderedLayout != Overlay.FRAME) {
            playFrameOpenSound()
        }
        lastRenderedLayout = nextLayout
        clearWindows()
        snap = controls.snapshot()
        syncMode()
        if (nextLayout == null) {
            addTrigger()
        } else {
            when (nextLayout) {
                Overlay.CORE -> buildCore()
                Overlay.COMPACT -> addWindow(buildCompact(), Gravity.TOP or Gravity.START, dp(36), dp(28), true)
                Overlay.X_MODE -> addWindow(buildXMode(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, false)
                Overlay.NOSTALGIA -> addWindow(buildNostalgia(), Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 0, false)
                Overlay.FRAME -> buildFrame()
                Overlay.RAIL -> buildRail()
                Overlay.ORBIT -> buildOrbit()
                Overlay.SOLAR -> buildSolar()
            }
        }
        updateHud()
        startTicker()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (roots.isNotEmpty() && !ending && !destroyed) render(animate = false)
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, TICK_MS)
    }

    private fun clearWindows() {
        for (view in roots) runCatching { windows.removeView(view) }
        roots.clear()
        refreshers.clear()
        accentViews.clear()
        modeCards.clear()
        chevrons.clear()
        introKits.clear()
        sweeper?.cancel()
        sweeper = null
        picker = null
        pickerRefreshFrom = -1
        pickerAccentFrom = -1
        frameNeon = null
    }

    private fun addWindow(
        view: View,
        grav: Int,
        x: Int,
        y: Int,
        draggable: Boolean,
        fullHeight: Boolean = false,
        intoCutout: Boolean = false,
        watchOutside: Boolean = false,
        fullWidth: Boolean = false,
        passThrough: Boolean = false,
        accelerated: Boolean = false,
        touch: ((WindowManager.LayoutParams) -> View.OnTouchListener)? = null
    ) {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        // Drawing the animated neon picture on the GPU keeps it cheap; the other windows stay as they were.
        if (accelerated) flags = flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (fullHeight || fullWidth) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        // A pass-through window is only looked at: every touch goes on to the game underneath.
        if (passThrough) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (watchOutside) {
            // Touches outside still reach the game; the window is only told that one happened.
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        val lp = WindowManager.LayoutParams(
            if (fullWidth) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
            if (fullHeight) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = grav
        lp.x = x
        lp.y = y
        // Android 12 and later blocks taps that pass through another app's window that is more than
        // 80% opaque, so a window that only looks is drawn a little see-through.
        if (passThrough) lp.alpha = FRAME_ALPHA
        // Most windows stay inside the safe area; the Core side panels are drawn into the camera
        // cutout (their controls are inset by the cutout depth).
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = if (intoCutout) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }
        if (touch != null) view.setOnTouchListener(touch(lp)) else if (draggable) view.setOnTouchListener(dragListener(lp))
        val added = runCatching { windows.addView(view, lp) }
        if (added.isSuccess) {
            roots.add(view)
            if (entranceOn) enter(view)
        }
    }

    // The trigger: one thin line ------------------------------------------------------------------

    private fun addTrigger() {
        val drawable = TriggerDrawable(dpf(1f))
        val view = fixedFrame(TRIGGER_W, TRIGGER_H)
        view.background = drawable
        view.tag = TAG_TRIGGER
        view.contentDescription = "Open the GameCore overlay"
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - dp(TRIGGER_W)).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - dp(TRIGGER_H)).coerceAtLeast(0)
        val savedX = prefs.getInt(KEY_TRIGGER_X, -1)
        val savedY = prefs.getInt(KEY_TRIGGER_Y, -1)
        val x = if (savedX >= 0) savedX.coerceIn(0, maxX) else 0
        val y = if (savedY >= 0) savedY.coerceIn(0, maxY) else maxY / 2
        addWindow(view, Gravity.TOP or Gravity.START, x, y, false, touch = { lp ->
            tapOrDrag(lp, KEY_TRIGGER_X, KEY_TRIGGER_Y) { handler.post { expand() } }
        })
        // The line glows for a moment so it is easy to spot where it landed.
        if (animationsOn()) {
            ValueAnimator.ofFloat(0f, 1f, 0f).apply {
                duration = 1100L
                addUpdateListener { drawable.pulse = it.animatedValue as Float }
                start()
            }
        }
    }

    /**
     * A tap runs [onTap]; a drag past the touch slop moves the window, keeps it on screen and
     * remembers the spot under [keyX] and [keyY].
     */
    private fun tapOrDrag(
        lp: WindowManager.LayoutParams,
        keyX: String,
        keyY: String,
        onTap: (() -> Unit)?
    ): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (moved || abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        val metrics = resources.displayMetrics
                        lp.x = (startX + dx.toInt()).coerceIn(0, (metrics.widthPixels - view.width).coerceAtLeast(0))
                        lp.y = (startY + dy.toInt()).coerceIn(0, (metrics.heightPixels - view.height).coerceAtLeast(0))
                        runCatching { windows.updateViewLayout(view, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) prefs.edit().putInt(keyX, lp.x).putInt(keyY, lp.y).apply() else onTap?.invoke()
                    true
                }
                else -> true
            }
        }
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
        syncMode()
        runRefreshers()
        watchSession()
        requestPerf()
        guardClocks()
    }

    /**
     * While the clocks are raised (Diablo and Overclock with root), checks the heat every few seconds
     * and puts them back when the battery is hot or Android reports throttling.
     */
    private fun guardClocks() {
        if (guardBusy || ending || destroyed || !booster.clocksPinned()) return
        val clock = now()
        if (clock - guardAt < GUARD_MS) return
        guardAt = clock
        guardBusy = true
        val temp = snap.batteryTempC
        val status = thermalStatus()
        worker.execute {
            val step = runCatching { booster.guardClocks(temp, status) }.getOrNull()
            handler.post {
                guardBusy = false
                if (step != null) toast("Clocks: " + step.detail.take(160), long = true)
            }
        }
    }

    private fun thermalStatus(): Int? =
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus }.getOrNull()
        } else {
            null
        }

    /** The clock and refresh-rate steps of a report as one short line, or null when the report has none. */
    private fun clockLine(report: BoostReport?): String? {
        val steps = report?.steps?.filter { it.name == "CPU/GPU clocks" || it.name == "Refresh rate" } ?: return null
        if (steps.isEmpty()) return null
        return steps.joinToString("\n") { it.name + " " + it.status.name.lowercase() + ": " + it.detail.take(170) }
    }

    private fun runRefreshers() {
        for (refresh in refreshers.toList()) runCatching { refresh() }
    }

    /** Like [live], and also re-run while the accent colour morphs so baked colours follow it. */
    private fun themed(block: () -> Unit) {
        block()
        accentViews.add(block)
        refreshers.add(block)
    }

    // Actions ---------------------------------------------------------------------------------

    private fun now(): Long = SystemClock.elapsedRealtime()

    private fun isOn(toggle: Toggle): Boolean = when (toggle) {
        Toggle.DND -> controls.isDnd()
        Toggle.VIBRATION -> controls.isVibrate()
        Toggle.MUTE -> controls.isMuted()
    }

    private fun flip(toggle: Toggle) {
        when (toggle) {
            Toggle.DND -> controls.toggleDnd()
            Toggle.VIBRATION -> controls.toggleVibrate()
            Toggle.MUTE -> controls.toggleMute()
        }
        handler.postDelayed({ tick() }, 300L)
    }

    /** Whether a tool is doing something right now; the tiles light up from this. */
    private fun toolActive(tool: Tool): Boolean = when (tool) {
        Tool.TIMER -> tools.timerRunning()
        Tool.STOPWATCH -> tools.watchRunning()
        Tool.COUNTER -> tools.counterVisible()
        Tool.RECORD -> ScreenRecorderService.recordingSince != 0L
        Tool.PING -> tools.pingOn
        Tool.FPS -> tools.perfOn
        Tool.FLASH -> controls.isTorchOn()
        Tool.ROTATION -> controls.isRotationLocked()
        Tool.MAX_BRIGHT -> controls.isMaxBrightness()
        Tool.LOCK_HUD -> hudLocked
        Tool.SCREENSHOT, Tool.BOOST, Tool.REPORT -> false
        Tool.HARDWARE -> hardwareCard != null && picker === hardwareCard
    }

    private fun onTool(tool: Tool) {
        when (tool) {
            Tool.COUNTER -> tools.count()
            Tool.STOPWATCH -> {
                tools.toggleWatch(now())
                toast(if (tools.watchRunning()) "Stopwatch started" else "Stopped at ${ToolState.watch(tools.watchTime(now()))}")
            }
            Tool.TIMER -> showTimerPicker()
            Tool.SCREENSHOT -> capture(screenshot = true)
            Tool.RECORD -> if (ScreenRecorderService.recordingSince != 0L) stopRecording() else capture(screenshot = false)
            Tool.BOOST -> boostNow()
            Tool.PING -> togglePing()
            Tool.FPS -> togglePerf()
            Tool.FLASH -> when {
                !controls.hasTorch() -> toast("This phone has no flashlight")
                !controls.toggleTorch() -> toast("The flashlight is in use by another app")
            }
            Tool.ROTATION -> {
                if (controls.toggleRotationLock()) {
                    toast(if (controls.isRotationLocked()) "Rotation locked" else "Auto-rotate is back on")
                } else {
                    toast("Allow GameCore to modify system settings, then tap again")
                }
            }
            Tool.LOCK_HUD -> toggleHudLock()
            Tool.REPORT -> copyReadoutReport()
            Tool.HARDWARE -> showHardwareCheck()
            Tool.MAX_BRIGHT -> {
                if (controls.toggleMaxBrightness()) {
                    toast(if (controls.isMaxBrightness()) "Brightness at maximum" else "Brightness restored")
                } else {
                    toast("Allow GameCore to modify system settings, then tap again")
                }
            }
        }
        afterTool()
    }

    /** Long press: reset or cancel what the tool is running. Returns true when it did something. */
    private fun onToolHold(tool: Tool): Boolean {
        val done = when (tool) {
            Tool.COUNTER -> {
                tools.resetCounter()
                toast("Counter reset")
                true
            }
            Tool.STOPWATCH -> {
                tools.resetWatch()
                toast("Stopwatch reset")
                true
            }
            Tool.TIMER -> {
                if (tools.timerRunning()) {
                    tools.cancelTimer()
                    toast("Timer cancelled")
                }
                tools.timerRunning().not()
            }
            else -> false
        }
        if (done) afterTool()
        return done
    }

    private fun afterTool() {
        updateHud()
        handler.postDelayed({ runRefreshers() }, 150L)
    }

    private fun toast(message: String, long: Boolean = false) {
        if (destroyed) return
        Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /**
     * Android's consent screen opens first, while the panels are still on screen: Android only lets
     * an app start a screen from the background when it has a visible window, and the panels are one.
     * They tuck away a moment later, long before the capture itself (it waits for the person to
     * answer the consent screen).
     */
    private fun capture(screenshot: Boolean) {
        openCapture(screenshot)
        if (panelsOpen) handler.postDelayed({ if (!destroyed && panelsOpen) collapse() }, 250L)
    }

    private fun openCapture(screenshot: Boolean) {
        val capture = Intent(this, CaptureActivity::class.java)
            .putExtra(CaptureActivity.EXTRA_SCREENSHOT, screenshot)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // The consent screen and our own capture screen are not "the game was closed".
        captureGraceUntil = SystemClock.elapsedRealtime() + CAPTURE_GRACE_MS
        val before = CaptureActivity.opened
        runCatching { startActivity(capture) }.onFailure {
            toast("Could not open the capture screen: ${it.message.orEmpty()}", long = true)
            return
        }
        // Android drops a blocked launch without an error; say so instead of doing nothing.
        handler.postDelayed({
            if (!destroyed && CaptureActivity.opened == before) {
                toast("Android did not open the capture screen. Open GameCore once, then try again.", long = true)
            }
        }, 1800L)
    }

    private fun stopRecording() {
        // The recorder service says "saved" or why it could not save.
        val stop = Intent(this, ScreenRecorderService::class.java).setAction(ScreenRecorderService.ACTION_STOP)
        runCatching { startService(stop) }.onFailure { toast("Could not stop the recording") }
    }

    // Ping: TCP connect time to 1.1.1.1, measured every few seconds while the tool is on ------------

    private val pingTick = object : Runnable {
        override fun run() {
            if (!tools.pingOn || destroyed) return
            if (!pingBusy) {
                pingBusy = true
                pingWorker.execute {
                    val ms = PingProbe.measureMs()
                    handler.post {
                        pingBusy = false
                        if (tools.pingOn && !destroyed) {
                            tools.setPing(ms)
                            updateHud()
                        }
                    }
                }
            }
            handler.postDelayed(this, PING_MS)
        }
    }

    private fun togglePing() {
        handler.removeCallbacks(pingTick)
        if (tools.togglePing()) {
            toast("Ping is on (TCP connect to 1.1.1.1)")
            pingTick.run()
        } else {
            toast("Ping is off")
        }
    }

    // Timer ----------------------------------------------------------------------------------------

    private fun showTimerPicker() {
        if (picker != null) {
            dismissPicker()
            return
        }
        val presets = listOf(1, 3, 5, 10, 15, 30)
        val running = tools.timerRunning()
        val w = 300
        val h = 44 + 2 * 42 + (if (running) 40 else 0) + 10
        val card = glassCard(w, h)
        card.put(tv("TIMER", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 12, 200, 16)
        presets.forEachIndexed { index, minutes ->
            val button = chip("$minutes MIN", 88, 34, 10.5f)
            button.isClickable = true
            button.setOnClickListener {
                dismissPicker()
                tools.startTimer(minutes, now())
                toast("Timer set for $minutes min")
                afterTool()
            }
            card.put(button, 12 + (index % 3) * 94, 38 + (index / 3) * 42, 88, 34)
        }
        if (running) {
            val cancel = chip("CANCEL TIMER", 276, 30, 10f)
            cancel.isClickable = true
            cancel.setOnClickListener {
                dismissPicker()
                tools.cancelTimer()
                toast("Timer cancelled")
                afterTool()
            }
            card.put(cancel, 12, 38 + 84 + 6, 276, 30)
        }
        showPopup(card)
    }

    private fun timerDone() {
        toast("Timer finished", long = true)
        runCatching {
            val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 300L, 150L, 300L, 150L, 500L), -1))
        }
        runCatching {
            RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play()
        }
    }

    // FPS, frame time, CPU and GPU: sampled only while someone can see them ---------------------------

    private fun togglePerf() {
        if (tools.togglePerf()) {
            toast("FPS readout is on. It needs Shizuku or root to read the numbers.")
            perfAt = 0L
            requestPerf()
        } else {
            tools.setPerf(null, null)
        }
    }

    /** The readout is visible when the panels are open or the floating FPS readout is on. */
    private fun wantPerf(): Boolean = (panelsOpen && roots.isNotEmpty()) || tools.perfOn

    private fun screenOn(): Boolean =
        runCatching { (getSystemService(POWER_SERVICE) as PowerManager).isInteractive }.getOrDefault(true)

    private fun requestPerf() {
        if (perfBusy || destroyed || ending || !wantPerf() || !screenOn()) return
        val clock = now()
        if (perfAt != 0L && clock - perfAt < PERF_MIN_GAP_MS) return
        perfBusy = true
        perfAt = clock
        val game = gamePackage
        perfWorker.execute {
            // With no game attached (the overlay was opened by hand), measure the app in front, so
            // the readout works on any game even before GameCore has recognised it.
            val target = game ?: runCatching { appInFront() }.getOrNull()
            val reading = runCatching { perfSampler.sample(target) }
                .getOrElse { PerfReading(fpsNote = "Reading failed", cpuNote = "Reading failed", gpuNote = "Reading failed") }
            handler.post {
                perfBusy = false
                if (destroyed) return@post
                perf = reading
                if (tools.perfOn) tools.setPerf(perfHudFps(reading), perfHudLoad(reading))
                runRefreshers()
                updateHud()
            }
        }
    }

    private fun perfHudFps(r: PerfReading): String {
        val fps = r.fps ?: return r.fpsNote ?: DASH
        val frame = r.frameMs
        val screen = if (r.fpsFromScreen) " screen" else ""
        return if (frame != null) "${fps.roundToInt()}  \u00b7  ${oneDecimal(frame)} ms$screen" else fps.roundToInt().toString()
    }

    private fun perfHudLoad(r: PerfReading): String? {
        if (r.cpuPercent == null && r.gpuShown == null) return null
        return "CPU ${pct(r.cpuPercent)}  \u00b7  GPU ${r.gpuShown ?: DASH}"
    }

    private fun oneDecimal(value: Float): String = String.format(Locale.US, "%.1f", value)

    private fun fpsText(): String = perf.fps?.let { it.roundToInt().toString() } ?: DASH

    /** A few words for a dash, small enough for the stat cells; the full sentence is behind a tap. */
    private fun shortWhy(note: String?): String = when {
        note == null -> ""
        note.contains("Needs Shizuku or root", true) -> "no access"
        note.contains("Start a game", true) -> "no game"
        note.contains("Looking for", true) || note.contains("No game surface", true) -> "searching"
        note.contains("no frame data", true) -> "no frames"
        note.contains("GPU clock", true) -> "MHz"
        note.contains("not exposed", true) || note.contains("does not let", true) -> "n/a"
        note.contains("Measuring", true) -> "measuring"
        else -> "error"
    }

    private fun frameMsText(): String = perf.frameMs?.let { oneDecimal(it) } ?: DASH

    /** "FRAME 16.7 ms", or "SCREEN 16.7 ms" when it was counted from whole-screen updates. */
    private fun frameLineText(): String =
        (if (perf.fpsFromScreen) "SCREEN " else "FRAME ") + frameMsText() + " ms"

    private fun gpuText(): String = perf.gpuShown ?: DASH

    private fun gpuFraction(): Float? = perf.gpuBar

    /** 0..1 position of the FPS on a dial that tops out at the screen's refresh rate (60 if unknown). */
    private fun fpsFraction(): Float? = perf.fps?.let { (it / (perf.refreshHz ?: 60f)).coerceIn(0f, 1f) }

    private fun fraction(percent: Int?): Float? = percent?.let { it / 100f }

    /** Tap on a readout: what each number is and, for a dash, the reason. */
    private fun explainPerf() {
        val r = perf
        if (r.takenAtMs == 0L) {
            toast("Reading the phone, one moment")
            return
        }
        val lines = ArrayList<String>()
        lines.add(
            if (r.fps != null) {
                val frame = r.frameMs
                "FPS ${r.fps.roundToInt()}" + (if (frame != null) {
                    ", frame ${oneDecimal(frame)} ms, worst ${oneDecimal(r.worstFrameMs ?: frame)} ms"
                } else {
                    ""
                }) + (if (r.fpsFromScreen) " (counted from whole-screen updates: this phone gives no frame data for the game itself)" else "")
            } else {
                "FPS: " + (r.fpsNote ?: "not available")
            }
        )
        lines.add(
            if (r.cpuPercent != null) {
                "CPU ${r.cpuPercent}%" + (r.busiestCorePercent?.let { ", busiest core $it%" } ?: "")
            } else {
                "CPU: " + (r.cpuNote ?: "not available")
            }
        )
        lines.add(
            when {
                r.gpuPercent != null -> "GPU ${r.gpuPercent}%"
                r.gpuMhz != null ->
                    "GPU clock ${r.gpuMhz} MHz" + (r.gpuMaxMhz?.let { " of $it" } ?: "") + " (no load number on this phone)"
                else -> "GPU: " + (r.gpuNote ?: "not available")
            }
        )
        if (r.via != null) {
            lines.add("Read through ${r.via}")
        } else {
            lines.add(ShizukuController.describe() + " Or give GameCore root.")
        }
        toast(lines.joinToString("\n"), long = true)
    }

    // Floating readout for the running tools, kept on screen whatever layout is showing ------------

    private val hudLoop = Runnable { updateHud() }

    private fun updateHud() {
        if (destroyed || ending) return
        val clock = now()
        if (tools.timerJustFinished(clock)) timerDone()
        val lines = tools.lines(clock, ScreenRecorderService.recordingSince)
        handler.removeCallbacks(hudLoop)
        if (lines.isEmpty()) {
            removeHud()
            return
        }
        val view = hudView ?: createHud() ?: return
        view.text = hudText(lines)
        handler.postDelayed(hudLoop, if (tools.watchRunning()) 100L else 400L)
    }

    private fun createHud(): TextView? {
        val view = TextView(this)
        view.setTextColor(Color.WHITE)
        view.textSize = 11.5f
        view.includeFontPadding = false
        view.setLineSpacing(dpf(2f), 1f)
        view.minWidth = dp(84)
        view.setPadding(dp(10), dp(6), dp(10), dp(6))
        view.background = hudBackground()
        view.contentDescription = "Running tools"
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = prefs.getInt(KEY_HUD_X, dp(120))
        lp.y = prefs.getInt(KEY_HUD_Y, dp(10))
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        view.setOnTouchListener(tapOrDrag(lp, KEY_HUD_X, KEY_HUD_Y, null))
        if (hudLocked) lockParams(lp, true)
        if (runCatching { windows.addView(view, lp) }.isFailure) return null
        hudView = view
        hudParams = lp
        return view
    }

    /**
     * Pins the readout and lets every tap through to the game under it. Android 12 and newer only
     * pass touches through an overlay that is at most 80 percent opaque, so the window gets
     * alpha 0.8 while locked; at full opacity the system would block the tap instead.
     */
    private fun lockParams(lp: WindowManager.LayoutParams, locked: Boolean) {
        lp.flags = if (locked) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        lp.alpha = if (locked) HUD_LOCKED_ALPHA else 1f
    }

    // Hardware check ---------------------------------------------------------------------------

    private var hardwareCard: View? = null
    private var hardwareBody: TextView? = null

    /**
     * A window that proves what the CPU, GPU and screen are really doing: every clock is read back
     * from the phone (not from what GameCore asked for) every few seconds while the window is open.
     * Open it before and after changing the mode and the numbers should move.
     */
    private fun showHardwareCheck() {
        val reopening = picker != null && picker === hardwareCard
        if (picker != null) dismissPicker()
        if (reopening) return
        val metrics = resources.displayMetrics
        val screenH = (metrics.heightPixels / metrics.density).toInt()
        val w = HARDWARE_W
        val h = minOf(HARDWARE_H, screenH - 24).coerceAtLeast(200)
        val card = glassCard(w, h)
        card.put(tv("HARDWARE CHECK", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 14, 150, 16)
        val report = chip("REPORT", 72, 26, 9.5f)
        report.setOnClickListener { copyReadoutReport() }
        card.put(report, w - 124, 9, 72, 26)
        val close = CircleIconButton(this, OverlayIcons.CLOSE, "Close the hardware check", 28)
        close.setOnClickListener { dismissPicker() }
        card.put(close, w - 40, 8, 28, 28)
        val body = TextView(this)
        body.textSize = 11.5f
        body.setTextColor(Color.WHITE)
        body.setLineSpacing(dpf(3f), 1f)
        body.setPadding(dp(16), dp(4), dp(16), dp(14))
        body.text = "Reading the phone..."
        card.put(scrollOf(body), 0, 44, w, h - 44)
        hardwareCard = card
        hardwareBody = body
        showPopup(card)
        readHardware(card)
    }

    /** One read on the worker, then the window is redrawn and the next read is scheduled, while it is still open. */
    @Suppress("DEPRECATION")
    private fun readHardware(card: View) {
        perfWorker.execute {
            val reply = runCatching { perfSampler.hardwareCheck() }
                .getOrElse { PerfCommands.Result(false, it.javaClass.simpleName + " " + it.message.orEmpty()) }
            val snapshot = if (reply.ok) runCatching { HardwareCheck.parse(reply.text) }.getOrNull() else null
            val saved = runCatching { booster.savedClocks() }.getOrDefault(emptyList())
            val mode = runCatching { GameCoreSettings(this).load().selectedMode.label }.getOrNull()
            val stamp = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())
            val note = if (snapshot != null) "Read from the phone at $stamp. Updates every few seconds." else reply.text.take(120)
            handler.post {
                if (destroyed || picker !== card) return@post
                val liveHz = runCatching { windows.defaultDisplay.refreshRate }.getOrNull()
                val lines = HardwareCheck.lines(snapshot, liveHz, saved, mode, perf.gpuMhz, note)
                hardwareBody?.text = hardwareText(lines)
                handler.postDelayed({ if (!destroyed && picker === card) readHardware(card) }, HARDWARE_REFRESH_MS)
            }
        }
    }

    private fun hardwareText(lines: List<HardwareCheck.Line>): CharSequence {
        val good = Color.rgb(96, 220, 140)
        val warn = Color.rgb(255, 190, 86)
        val sb = SpannableStringBuilder()
        fun colour(start: Int, color: Int, bold: Boolean) {
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (line in lines) {
            if (line.kind == HardwareCheck.Kind.HEADING && sb.isNotEmpty()) sb.append('\n')
            if (sb.isNotEmpty()) sb.append('\n')
            val start = sb.length
            when (line.kind) {
                HardwareCheck.Kind.HEADING -> {
                    sb.append(line.label.uppercase())
                    colour(start, Pal.CRIMSON_LIGHT, true)
                }
                HardwareCheck.Kind.ROW, HardwareCheck.Kind.GOOD, HardwareCheck.Kind.WARN -> {
                    val valueColor = when (line.kind) {
                        HardwareCheck.Kind.GOOD -> good
                        HardwareCheck.Kind.WARN -> warn
                        else -> Color.WHITE
                    }
                    if (line.value.isEmpty()) {
                        sb.append(line.label)
                        colour(start, valueColor, false)
                    } else {
                        sb.append(line.label).append("  ")
                        colour(start, Pal.MUTED, false)
                        val valueStart = sb.length
                        sb.append(line.value)
                        colour(valueStart, valueColor, true)
                    }
                }
                HardwareCheck.Kind.NOTE -> {
                    sb.append(if (line.value.isEmpty()) line.label else line.label + "  " + line.value)
                    colour(start, Pal.MUTED, false)
                }
            }
        }
        return sb
    }

    /**
     * Collects what this phone exposes for FPS and GPU load (read-only) and copies it, so it can be
     * pasted into a chat and the readers fixed from real data. Needs Shizuku or root, like the readers.
     */
    private fun copyReadoutReport() {
        toast("Reading what this phone exposes...")
        val game = gamePackage
        val last = perf
        perfWorker.execute {
            val text = runCatching { perfSampler.report(game, last) }
                .getOrElse { "Report failed: ${it.javaClass.simpleName} ${it.message.orEmpty()}" }
            val savedAs = saveReportFile(text)
            handler.post {
                if (destroyed) return@post
                val copied = runCatching {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("GameCore readout report", text))
                }.isSuccess
                val lines = text.lines().size
                toast(
                    when {
                        savedAs != null && copied -> "Report saved in Downloads as $savedAs and copied ($lines lines). Attach the file or paste it in the chat."
                        savedAs != null -> "Report saved in Downloads as $savedAs ($lines lines). Attach it in the chat."
                        copied -> "Report copied ($lines lines). Paste it in the chat."
                        else -> "Could not save or copy the report."
                    },
                    long = true
                )
            }
        }
    }

    /**
     * Writes the report to a text file in Downloads so it can be attached to a chat. Android 10 and
     * later let an app add a file there without any permission. Returns the file name, or null.
     */
    private fun saveReportFile(text: String): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        return runCatching {
            val stamp = java.text.SimpleDateFormat("HHmmss", Locale.US).format(java.util.Date())
            val name = "GameCore-readout-$stamp.txt"
            val values = ContentValues()
            values.put(MediaStore.Downloads.DISPLAY_NAME, name)
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            values.put(MediaStore.Downloads.IS_PENDING, 1)
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                null
            } else {
                val written = contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                if (written) name else null
            }
        }.getOrNull()
    }

    private fun toggleHudLock() {
        val view = hudView
        if (!hudLocked && view == null) {
            toast("Start a readout first: FPS, Timer, Stopwatch, Ping or Counter")
            return
        }
        hudLocked = !hudLocked
        val lp = hudParams
        if (view != null && lp != null) {
            lockParams(lp, hudLocked)
            runCatching { windows.updateViewLayout(view, lp) }
        }
        toast(if (hudLocked) "Readout locked. Taps go through to the game" else "Readout unlocked. Drag it to move it")
    }

    private fun hudBackground(): PolyDrawable = PolyDrawable(
        Color.argb(222, 14, 7, 10), Accent.lightA(170), dpf(1f), cutPoints(100f, 40f, 6f, 0f, 6f, 0f), 100f, 40f
    )

    private fun removeHud() {
        val view = hudView ?: return
        hudView = null
        hudParams = null
        runCatching { windows.removeView(view) }
    }

    private fun hudText(lines: List<HudLine>): CharSequence {
        val sb = SpannableStringBuilder()
        lines.forEachIndexed { index, line ->
            if (index > 0) sb.append('\n')
            val labelStart = sb.length
            sb.append(line.label).append("  ")
            sb.setSpan(ForegroundColorSpan(Accent.light), labelStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), labelStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val valueStart = sb.length
            sb.append(line.value)
            sb.setSpan(ForegroundColorSpan(Color.WHITE), valueStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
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
                clockLine(report)?.let { toast(it, long = true) }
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

    // Animations and mode colours ----------------------------------------------------------------

    /** False when the person turned animations off in the system settings. */
    private fun animationsOn(): Boolean =
        runCatching { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
            .getOrDefault(true)

    /**
     * Entrance of a freshly added window. Core panels slide in from their edge and their contents pop
     * in one after another; the trigger fades in; everything else fades and rises a little.
     */
    private fun enter(view: View) {
        view.alpha = 0f
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                v.removeOnLayoutChangeListener(this)
                val width = (right - left).toFloat()
                when (v.tag) {
                    TAG_LEFT -> v.translationX = -width
                    TAG_RIGHT -> v.translationX = width
                    TAG_TRIGGER -> v.scaleY = 0.4f
                    TAG_FRAME -> v.translationY = 0f
                    else -> v.translationY = dpf(12f)
                }
                v.animate().cancel()
                v.animate()
                    .alpha(1f).translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setStartDelay(0L)
                    .setDuration(if (v.tag == TAG_LEFT || v.tag == TAG_RIGHT) 380L else 240L)
                    .setInterpolator(if (v.tag == TAG_LEFT || v.tag == TAG_RIGHT) OvershootInterpolator(0.6f) else DecelerateInterpolator())
                    .start()
                introKits[v]?.let { playIntro(it) }
            }
        })
    }

    /** The startup show: contents pop in one by one, readouts spin up, sliders fill, then a sweep runs down the band. */
    private fun playIntro(kit: IntroKit) {
        if (!animationsOn()) return
        kit.pop.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = dpf(10f)
            view.animate().cancel()
            view.animate()
                .alpha(1f).translationY(0f)
                .setStartDelay(170L + index * 40L)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        kit.gauges.forEachIndexed { index, gauge -> gauge.playIntro(240L + index * 140L) }
        kit.wedges.forEach { it.playIntro(420L) }
        handler.postDelayed({ if (!destroyed) sweepBands() }, 320L)
    }

    /** Slides the open panels or the layout out, then runs [next]. Taps are ignored meanwhile. */
    private fun transition(next: () -> Unit) {
        if (transitioning) return
        val views = roots.toList()
        if (views.isEmpty() || !animationsOn()) {
            next()
            return
        }
        transitioning = true
        for (view in views) {
            val shift = when (view.tag) {
                TAG_LEFT -> -view.width.toFloat()
                TAG_RIGHT -> view.width.toFloat()
                else -> 0f
            }
            view.animate().cancel()
            view.animate()
                .alpha(0f).translationX(shift).translationY(if (shift == 0f) dpf(8f) else 0f)
                .setStartDelay(0L)
                .setDuration(EXIT_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        handler.postDelayed({
            transitioning = false
            if (!destroyed && !ending) next()
        }, EXIT_MS + 30L)
    }

    /** Reads the saved mode; when it differs from the one on screen, plays the mode-change animation. */
    private fun syncMode() {
        val mode = GameCoreSettings(this).load().selectedMode
        val before = shownMode
        shownMode = mode
        if (before != null && before != mode) celebrateMode(mode)
    }

    private fun celebrateMode(mode: GameMode) {
        frameFlare = true
        morphAccent(modeTone(mode))
        modeCards[mode]?.pulse()
        sweepBands()
        // The other layouts bake the accent into many small drawables, so they are rebuilt with a fade.
        if (roots.isNotEmpty() && panelsOpen && activeLayout() != Overlay.CORE) {
            handler.post { transition { render() } }
        }
    }

    /** Blends the accent colour from what is on screen now to [target] over about half a second. */
    private fun morphAccent(target: Tone) {
        val from = Tone(Accent.main, Accent.light, Accent.deep)
        currentTone = target
        val old = morpher
        morpher = null
        old?.cancel()
        if (!animationsOn() || roots.isEmpty()) {
            Accent.set(target)
            recolor()
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = MORPH_MS
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener {
            Accent.blend(from, target, it.animatedValue as Float)
            recolor()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (morpher !== animation) return
                morpher = null
                Accent.set(target)
                recolor()
                runRefreshers()
            }
        })
        morpher = animator
        animator.start()
    }

    /** Repaints everything that follows the accent. Cached view layers need an explicit invalidate each. */
    private fun recolor() {
        for (rebuild in accentViews.toList()) runCatching { rebuild() }
        for (root in roots) invalidateTree(root)
        hudView?.let {
            it.background = hudBackground()
            invalidateTree(it)
        }
    }

    private fun invalidateTree(view: View) {
        view.invalidate()
        if (view is ViewGroup) for (i in 0 until view.childCount) invalidateTree(view.getChildAt(i))
    }

    /** A bright band of light that runs down both chevron bands. */
    private fun sweepBands() {
        if (chevrons.isEmpty() || !animationsOn()) return
        sweeper?.cancel()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = SWEEP_MS
        animator.addUpdateListener { update ->
            val value = update.animatedValue as Float
            for (chevron in chevrons) chevron.phase = value
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                for (chevron in chevrons) chevron.phase = 0f
            }
        })
        sweeper = animator
        animator.start()
    }

    // Performance mode ------------------------------------------------------------------------

    private var picker: View? = null
    /** How many refreshers and accent callbacks existed before the open popup built its own; -1 when none. */
    private var pickerRefreshFrom = -1
    private var pickerAccentFrom = -1

    /** Energy Rail: which flyout is open, 0 none, 1 the tools beside the left rail, 2 the levels beside the right one. */
    private var railFlyout = 0

    /** Orbit: whether the ring of tools is fanned out around the hub. */
    private var orbitFan = false


    /**
     * Saves the mode (the dashboard shows the same one) and, if a game session is running, applies
     * it to that game now. The toast says what Android really did, not what was asked for.
     */
    private fun applyMode(mode: GameMode) {
        val settings = GameCoreSettings(this)
        settings.save(settings.load().copy(selectedMode = mode))
        syncMode()
        runRefreshers()
        worker.execute {
            val report = runCatching { booster.changeMode(mode) }.getOrNull()
            handler.post {
                val step = report?.steps?.firstOrNull()
                toast(
                    when {
                        report == null -> "${mode.label} saved. It applies when you launch a game from GameCore."
                        step == null -> "${mode.label} selected"
                        else -> "${mode.label}: ${step.name} ${step.status.name.lowercase()}, ${step.detail}"
                    },
                    long = true
                )
                clockLine(report)?.let { toast(it, long = true) }
            }
        }
    }

    /** Overclock and Diablo are the two modes built for rooted phones. */
    private fun needsRoot(mode: GameMode) = mode == GameMode.OVERCLOCK || mode == GameMode.DIABLO

    /**
     * Every mode choice goes through here. Root users get any mode with no question. Without root,
     * Overclock and Diablo ask once whether to run on Shizuku only (the answer is remembered); with
     * neither root nor Shizuku they explain what is missing and change nothing.
     */
    private fun requestMode(mode: GameMode) {
        if (!needsRoot(mode)) {
            applyMode(mode)
            return
        }
        // Asking `su` can take a moment (a root manager may show its prompt), so not on the main thread.
        worker.execute {
            // The person just chose this mode, so ask again even if root was refused a minute ago.
            val root = RootAccess.check(force = true)
            if (!root) ShizukuController.ensureConnected(force = true)
            val shizuku = ShizukuController.isReady()
            handler.post {
                if (destroyed || ending) return@post
                when {
                    root -> applyMode(mode)
                    shizuku && prefs.getBoolean(KEY_SHIZUKU_ONLY, false) -> applyMode(mode)
                    else -> showRootWarning(mode, shizuku)
                }
            }
        }
    }

    private fun showRootWarning(mode: GameMode, shizukuReady: Boolean) {
        dismissPicker()
        val w = 320
        val h = 184
        val card = glassCard(w, h)
        card.put(tv(mode.label.uppercase() + " NEEDS ROOT", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 12, w - 32, 16)
        val message = if (shizukuReady) {
            "This mode is made for rooted phones. Without root, GameCore can run it through Shizuku only. " +
                "That asks Android for Game Mode performance and nothing more."
        } else {
            "This mode is made for rooted phones, and GameCore has neither root nor Shizuku right now. " +
                "Start Shizuku and allow GameCore (tap SHIZUKU on the dashboard), or give GameCore root, then pick this mode again."
        }
        val body = tv(message, 10.5f, Pal.TEXT)
        body.maxLines = 6
        body.ellipsize = null
        body.gravity = Gravity.TOP or Gravity.START
        body.setLineSpacing(dpf(2f), 1f)
        card.put(body, 16, 36, w - 32, 86)
        if (shizukuReady) {
            val yes = chip("USE SHIZUKU ONLY", 158, 34, 10.5f)
            yes.isClickable = true
            yes.isFocusable = true
            yes.setOnClickListener {
                prefs.edit().putBoolean(KEY_SHIZUKU_ONLY, true).apply()
                dismissPicker()
                applyMode(mode)
            }
            card.put(yes, 16, h - 50, 158, 34)
            val no = chip("CANCEL", 110, 34, 10.5f)
            no.isClickable = true
            no.isFocusable = true
            no.setOnClickListener { dismissPicker() }
            card.put(no, w - 16 - 110, h - 50, 110, 34)
        } else {
            val ok = chip("OK", 110, 34, 10.5f)
            ok.isClickable = true
            ok.isFocusable = true
            ok.setOnClickListener { dismissPicker() }
            card.put(ok, w - 16 - 110, h - 50, 110, 34)
        }
        showPopup(card)
    }

    /** Plain statement of what each mode does. Overclock and Diablo raise clock floors with root only. */
    private fun modeNote(mode: GameMode): String = when (mode) {
        GameMode.OVERCLOCK -> "Game Mode performance. With root: CPU and GPU held at the stock top clock, highest refresh rate."
        GameMode.DIABLO -> "Game Mode performance. With root: CPU and GPU minimum raised to about 90% of the top clock."
        GameMode.PERFORMANCE -> "Game Mode performance for the running game."
        GameMode.STANDARD -> "System default for the game."
        GameMode.POWER_SAVER -> "Game Mode battery saving."
        GameMode.ULTRA_POWER_SAVER -> "Same battery request as Power Saver."
    }

    private fun dismissPicker() {
        val view = picker ?: return
        picker = null
        if (view === hardwareCard) {
            hardwareCard = null
            hardwareBody = null
        }
        runCatching { windows.removeView(view) }
        roots.remove(view)
        // A popup that registered live readouts (the Toolbox) drops them with itself, so they
        // do not pile up every time it opens.
        if (pickerRefreshFrom in 0..refreshers.size) {
            while (refreshers.size > pickerRefreshFrom) refreshers.removeAt(refreshers.size - 1)
        }
        if (pickerAccentFrom in 0..accentViews.size) {
            while (accentViews.size > pickerAccentFrom) accentViews.removeAt(accentViews.size - 1)
        }
        pickerRefreshFrom = -1
        pickerAccentFrom = -1
    }

    /** Small centred list of the six modes. Tapping a row applies it, tapping outside closes it. */
    private fun showModePicker() {
        if (picker != null) {
            dismissPicker()
            return
        }
        val current = GameCoreSettings(this).load().selectedMode
        val modes = GameMode.entries
        val rowH = 42
        val w = 300
        val h = 40 + modes.size * rowH + 8
        val card = glassCard(w, h)
        card.put(tv("PERFORMANCE MODE", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 12, 220, 16)
        modes.forEachIndexed { index, mode ->
            card.put(modeRow(mode, mode == current, w - 16, rowH - 4), 8, 36 + index * rowH, w - 16, rowH - 4)
        }
        showPopup(card)
    }

    private fun glassCard(w: Int, h: Int): FrameLayout {
        val card = fixedFrame(w, h)
        card.background = PolyDrawable(
            Pal.GLASS, Pal.GLASS_EDGE, dpf(1f), cutPoints(w.toFloat(), h.toFloat(), 14f, 0f, 14f, 0f), w.toFloat(), h.toFloat()
        )
        return card
    }

    /** Shows a small centred window. Tapping outside it closes it, and touches still reach the game. */
    private fun showPopup(card: View) {
        picker = card
        addWindow(
            card, Gravity.CENTER, 0, 0, false, watchOutside = true,
            touch = { _ ->
                View.OnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                        dismissPicker()
                        true
                    } else {
                        false
                    }
                }
            }
        )
    }

    private fun modeRow(mode: GameMode, selected: Boolean, w: Int, h: Int): View {
        val row = fixedFrame(w, h)
        row.background = PolyDrawable(
            if (selected) Accent.a(46) else Color.argb(14, 255, 255, 255),
            if (selected) Accent.lightA(190) else Color.TRANSPARENT,
            dpf(1f),
            cutPoints(w.toFloat(), h.toFloat(), 8f, 0f, 8f, 0f),
            w.toFloat(),
            h.toFloat()
        )
        row.put(tv(mode.label.uppercase(), 11.5f, if (selected) Color.WHITE else Pal.TEXT, true, 0.06f), 12, 4, w - 48, 16)
        row.put(tv(modeNote(mode), 9.5f, Pal.MUTED), 12, 21, w - 40, 14)
        if (selected) row.put(tv("\u2713", 14f, Pal.CRIMSON_LIGHT, true, 0f, Gravity.CENTER), w - 30, 4, 22, h - 8)
        row.contentDescription = mode.label + (if (selected) ", selected" else "")
        row.isClickable = true
        row.isFocusable = true
        row.setOnClickListener {
            dismissPicker()
            requestMode(mode)
        }
        return row
    }

    /** The mode chip: shows the saved mode (kept current by the ticker) and opens the picker. */
    private fun modeChip(w: Int, h: Int, sp: Float): TextView {
        val view = chip(modeLabel(), w, h, sp)
        view.isClickable = true
        view.isFocusable = true
        view.contentDescription = "Performance mode, tap to change"
        view.setOnClickListener { showModePicker() }
        live { view.text = modeLabel() + " \u25BE" }
        return view
    }

    /** Ends the session when the game has been out of the foreground for a while. */
    private fun watchSession() {
        val game = gamePackage ?: return
        if (ending || checking || !canWatchForeground()) return
        checking = true
        worker.execute {
            val current = runCatching { foregroundForWatch() }.getOrNull()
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
            // GameCore's own capture screen, and the game coming back after it.
            now < captureGraceUntil -> Unit
            gameSeen -> {
                if (leftSince == 0L) leftSince = now
                if (now - leftSince >= LEAVE_GRACE_MS) endSession("Game closed", closeOverlay = !armed)
            }
            now - sessionStartedAt >= NEVER_STARTED_MS -> endSession("Game did not start", closeOverlay = !armed)
        }
    }

    /** Restores what the booster changed, then optionally closes the overlay. Safe to call twice. */
    private fun endSession(reason: String, closeOverlay: Boolean) {
        if (ending) return
        ending = true
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(hudLoop)
        handler.removeCallbacks(pingTick)
        tools.cancelTimer()
        tools.resetWatch()
        tools.resetCounter()
        if (tools.pingOn) tools.togglePing()
        hudLocked = false
        removeHud()
        // Put back what the tools changed (torch, sound, brightness, rotation).
        controls.restoreTools()
        worker.execute {
            val report = runCatching { booster.stop() }.getOrNull()
            handler.post {
                val restored = report?.takeIf { it.steps.isNotEmpty() }
                toast(if (restored != null) "$reason. Restored: ${restored.summary()}" else reason)
                if (closeOverlay) stopSelf() else if (!destroyed) returnToIdle()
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
        val auto = GameCoreSettings(this).load().autoLaunchOverlay
        builder.setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(if (auto) "GameCore overlay is on" else "GameCore overlay active")
            .setContentText(
                if (auto) "It opens over any game you play. Tap Stop to turn it off and restore your settings."
                else "Tap Stop to close the overlay and restore your settings."
            )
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
        val view = tv(label, sp, Accent.pale, true, 0.05f, Gravity.CENTER)
        val wf = w.toFloat()
        val hf = h.toFloat()
        view.background = PolyDrawable(
            Accent.a(46),
            Accent.a(160),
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

    /** Tap opens the list of layouts; a long press goes straight to the next one. */
    private fun switchButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.SWITCH, "Choose the overlay layout", size)
        button.setOnClickListener { showLayoutPicker() }
        button.setOnLongClickListener {
            chooseLayout(overlay.next())
            true
        }
        return button
    }

    private fun chooseLayout(layout: Overlay) {
        if (layout == overlay) return
        overlay = layout
        railFlyout = 0
        orbitFan = false
        transition { render() }
    }

    /** Small centred list of the layouts. Tapping a row switches to it, tapping outside closes it. */
    private fun showLayoutPicker() {
        if (picker != null) {
            dismissPicker()
            return
        }
        val layouts = Overlay.entries
        val rowH = 36
        val w = 300
        val h = 40 + layouts.size * rowH + 8
        val card = glassCard(w, h)
        card.put(tv("OVERLAY LAYOUT", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 12, 220, 16)
        layouts.forEachIndexed { index, layout ->
            card.put(layoutRow(layout, layout == overlay, w - 16, rowH - 4), 8, 36 + index * rowH, w - 16, rowH - 4)
        }
        showPopup(card)
    }

    private fun layoutRow(layout: Overlay, selected: Boolean, w: Int, h: Int): View {
        val row = fixedFrame(w, h)
        row.background = PolyDrawable(
            if (selected) Accent.a(46) else Color.argb(14, 255, 255, 255),
            if (selected) Accent.lightA(190) else Color.TRANSPARENT,
            dpf(1f),
            cutPoints(w.toFloat(), h.toFloat(), 8f, 0f, 8f, 0f),
            w.toFloat(),
            h.toFloat()
        )
        row.put(tv(layout.label.uppercase(), 11f, if (selected) Color.WHITE else Pal.TEXT, true, 0.06f), 12, 3, w - 48, 15)
        row.put(tv(layout.note, 9.5f, Pal.MUTED), 12, 18, w - 40, 13)
        if (selected) row.put(tv("\u2713", 14f, Pal.CRIMSON_LIGHT, true, 0f, Gravity.CENTER), w - 30, 3, 22, h - 6)
        row.contentDescription = layout.label + (if (selected) ", selected" else "")
        row.isClickable = true
        row.isFocusable = true
        row.setOnClickListener {
            dismissPicker()
            chooseLayout(layout)
        }
        return row
    }

    private fun collapseButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.COLLAPSE, "Collapse the overlay to the trigger", size)
        button.setOnClickListener { collapse() }
        return button
    }

    private fun closeButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.CLOSE, "Close overlay", size)
        button.setOnClickListener { closeFromOverlay() }
        return button
    }

    private fun toolButton(tool: Tool, size: Int = 44): CircleIconButton {
        val button = CircleIconButton(this, tool.icon, tool.label, size)
        button.setOnClickListener { onTool(tool) }
        button.setOnLongClickListener { onToolHold(tool) }
        themed {
            when {
                toolActive(tool) -> button.setOn(true)
                tool.primary -> button.primary()
                else -> button.idle()
            }
        }
        return button
    }

    /** Opens the Toolbox: every tool, the switches, volume, brightness and the live numbers. */
    private fun toolboxButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.GRID, "All tools, switches and sliders", size)
        button.setOnClickListener { showToolbox() }
        themed { button.primary() }
        return button
    }

    /**
     * Every layout can reach everything through this one window: all the tools, the three switches,
     * volume, brightness and the live numbers, in a card that scrolls when it does not fit.
     * Screenshot and Record tuck the overlay away first, as they do anywhere else.
     */
    private fun showToolbox() {
        if (picker != null) {
            dismissPicker()
            return
        }
        val metrics = resources.displayMetrics
        val screenH = (metrics.heightPixels / metrics.density).toInt()
        val w = TOOLBOX_W
        val h = minOf(TOOLBOX_H, screenH - 24).coerceAtLeast(200)
        val refreshFrom = refreshers.size
        val accentFrom = accentViews.size

        val card = glassCard(w, h)
        card.put(tv("ALL TOOLS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 16, 14, 110, 16)
        val modeButton = modeChip(130, 26, 9.5f)
        // The chip normally opens the mode list; here it must close this window first.
        modeButton.setOnClickListener {
            dismissPicker()
            showModePicker()
        }
        card.put(modeButton, 178, 9, 130, 26)
        val close = CircleIconButton(this, OverlayIcons.CLOSE, "Close the toolbox", 28)
        close.setOnClickListener { dismissPicker() }
        card.put(close, w - 40, 8, 28, 28)

        val tools = Tool.entries
        val toolRows = (tools.size + 3) / 4
        val tileW = 82
        val tileH = 58
        val gap = 6
        val left = (w - (4 * tileW + 3 * gap)) / 2
        var y = 2
        val body = fixedFrame(w, 0)
        body.put(tv("TOOLS", 10f, Pal.MUTED, true, 0.2f), 16, y, 120, 14)
        y += 18
        tools.forEachIndexed { index, tool ->
            val tile = toolTile(tool, tileW.toFloat(), tileH.toFloat(), 10f)
            // The timer and hardware check open their own windows, which needs this one out of the way.
            if (tool == Tool.TIMER || tool == Tool.HARDWARE) {
                tile.setOnClickListener {
                    dismissPicker()
                    onTool(tool)
                }
            }
            body.put(tile, left + (index % 4) * (tileW + gap), y + (index / 4) * (tileH + gap), tileW, tileH)
        }
        y += toolRows * (tileH + gap) + 6
        body.put(tv("SWITCHES", 10f, Pal.MUTED, true, 0.2f), 16, y, 120, 14)
        y += 18
        Toggle.entries.forEachIndexed { index, toggle ->
            body.put(toggleTile(toggle, tileW.toFloat(), tileH.toFloat(), 10f), left + index * (tileW + gap), y, tileW, tileH)
        }
        y += tileH + 12
        body.put(tv("LEVELS", 10f, Pal.MUTED, true, 0.2f), 16, y, 120, 14)
        y += 18
        body.put(levelRow(Level.VOLUME), 16, y, w - 32, 44)
        y += 48
        body.put(levelRow(Level.BRIGHTNESS), 16, y, w - 32, 44)
        y += 56
        body.put(tv("LIVE", 10f, Pal.MUTED, true, 0.2f), 16, y, 120, 14)
        y += 18
        body.put(
            statsRow(listOf<Pair<String, () -> String>>("FPS" to { fpsText() }, "CPU" to { pct(perf.cpuPercent) }, "GPU" to { gpuText() })),
            16, y, w - 32, 18
        )
        y += 24
        body.put(
            statsRow(listOf<Pair<String, () -> String>>("RAM" to { gb(snap.ramUsedGb) }, "TEMP" to { temp(snap.batteryTempC) }, "BAT" to { pct(snap.batteryPercent) })),
            16, y, w - 32, 18
        )
        y += 30
        // The body is exactly as tall as what was put in it, so the scroll ends where the content does.
        body.minimumHeight = dp(y)
        card.put(scrollOf(body), 0, 44, w, h - 44)

        pickerRefreshFrom = refreshFrom
        pickerAccentFrom = accentFrom
        showPopup(card)
    }

    private fun toolTile(tool: Tool, w: Float = 66f, h: Float = 58f, sp: Float = 10.5f): TileButton {
        val tile = TileButton(this, tool.icon, tool.short, w, h, sp)
        tile.setOnClickListener { onTool(tool) }
        tile.setOnLongClickListener { onToolHold(tool) }
        themed {
            when {
                toolActive(tool) -> tile.setActive(true)
                tool.primary -> tile.markPrimary()
                else -> tile.setActive(false)
            }
        }
        return tile
    }

    private fun toggleTile(toggle: Toggle, w: Float = 66f, h: Float = 58f, sp: Float = 10.5f): TileButton {
        val tile = TileButton(this, toggle.icon, toggle.short, w, h, sp)
        tile.setOnClickListener { flip(toggle) }
        themed { tile.setActive(isOn(toggle)) }
        return tile
    }

    private fun circleToggle(toggle: Toggle): CircleIconButton {
        val button = CircleIconButton(this, toggle.icon, toggle.label, 44)
        button.setOnClickListener { flip(toggle) }
        themed { button.setOn(isOn(toggle)) }
        return button
    }

    /**
     * Wires a slider to the real system volume or brightness and keeps [value] in step with it.
     * Brightness needs the Modify system settings permission; without it the slider is greyed out
     * and a touch opens the permission screen.
     */
    private fun bindLevel(level: Level, control: LevelControl, value: TextView) {
        when (level) {
            Level.VOLUME -> {
                control.onLevel = { fraction ->
                    controls.setVolume(fraction)
                    value.text = percent(fraction)
                }
                live {
                    if (!control.dragging) {
                        control.level = controls.volume()
                        value.text = percent(control.level)
                    }
                }
            }
            Level.BRIGHTNESS -> {
                control.onBlockedTouch = { controls.requestWriteSettings() }
                control.onLevel = { fraction ->
                    controls.setBrightness(fraction)
                    value.text = percent(fraction)
                }
                live {
                    control.blocked = !controls.canWriteSettings()
                    if (!control.dragging) control.level = controls.brightness()
                    value.text = if (control.blocked) DASH else percent(control.level)
                }
            }
        }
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
        bindLevel(level, slider, value)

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

    // Where a draggable window goes: its saved spot, kept on screen, or the default ---------------

    private fun savedSpot(keyX: String, keyY: String, defX: Int, defY: Int, wDp: Int, hDp: Int): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - dp(wDp)).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - dp(hDp)).coerceAtLeast(0)
        val savedX = prefs.getInt(keyX, -1)
        val savedY = prefs.getInt(keyY, -1)
        return (if (savedX >= 0) savedX else defX).coerceIn(0, maxX) to (if (savedY >= 0) savedY else defY).coerceIn(0, maxY)
    }

    // Neon Frame: the neon visor picture over the whole screen ---------------------------------------

    /** The picture is decoded once per service run. Null when it cannot be read; the outline is then drawn from paths. */
    private var neonArt: Bitmap? = null
    private var frameNeon: NeonFrameView? = null
    private var frameOpenPlayer: MediaPlayer? = null
    private var lastRenderedLayout: Overlay? = null

    /** Set by a mode change so the rebuilt frame plays its light sweep. */
    private var frameFlare = false

    private fun neonArtwork(): Bitmap? {
        neonArt?.let { if (!it.isRecycled) return it }
        val decoded = runCatching {
            val options = BitmapFactory.Options()
            options.inScaled = false
            BitmapFactory.decodeResource(resources, R.drawable.neon_frame_art, options)
        }.getOrNull()
        neonArt = decoded
        return decoded
    }

    /**
     * The picture stretched over the screen (its proportions are those of a 20:9 phone), GPU and CPU
     * on its two sides and the frame rate in the dome; a compact control strip with the three layout
     * buttons; and three tools on each lower cyan line, the last one opening the Toolbox.
     */
    /** Plays one randomly selected opening sound whenever Neon Frame is entered. */
    private fun playFrameOpenSound() {
        releaseFrameOpenPlayer()
        val sound = intArrayOf(R.raw.neon_open_1, R.raw.neon_open_2, R.raw.neon_open_3).random()
        val player = runCatching { MediaPlayer.create(this, sound) }.getOrNull() ?: return
        frameOpenPlayer = player
        player.setOnCompletionListener { completed ->
            if (frameOpenPlayer === completed) frameOpenPlayer = null
            runCatching { completed.release() }
        }
        player.setOnErrorListener { failed, _, _ ->
            if (frameOpenPlayer === failed) frameOpenPlayer = null
            runCatching { failed.release() }
            true
        }
        runCatching { player.start() }.onFailure {
            if (frameOpenPlayer === player) frameOpenPlayer = null
            runCatching { player.release() }
        }
    }

    /** Stops and releases any previous opening sound so repeated opens never overlap. */
    private fun releaseFrameOpenPlayer() {
        val player = frameOpenPlayer ?: return
        frameOpenPlayer = null
        runCatching { player.setOnCompletionListener(null) }
        runCatching { player.setOnErrorListener(null) }
        runCatching { player.stop() }
        runCatching { player.release() }
    }

    private fun buildFrame() {
        val root = FrameLayout(this)
        root.tag = TAG_FRAME
        val neon = NeonFrameView(this, neonArtwork(), animationsOn())
        frameNeon = neon
        root.addView(neon, FrameLayout.LayoutParams(MATCH, MATCH))
        if (frameFlare) {
            frameFlare = false
            neon.post { neon.flare() }
        }
        themed { neon.invalidate() }
        live {
            neon.cpu = fraction(perf.cpuPercent)
            neon.cpuText = pct(perf.cpuPercent)
            neon.gpu = gpuFraction()
            neon.gpuText = gpuText()
            neon.gpuSub = gpuSub()
            neon.ram = snap.ramUsedFraction
            neon.ramText = gb(snap.ramUsedGb)
            neon.battery = snap.batteryPercent?.let { it / 100f }
            neon.batteryText = pct(snap.batteryPercent)
            neon.fpsText = fpsText()
            neon.frameText = perf.frameMs?.let { oneDecimal(it) + (if (perf.fpsFromScreen) " ms screen" else " ms") }
                ?: shortWhy(perf.fpsNote)
            neon.invalidate()
        }
        // The picture only draws: every touch goes through it to the game. It is drawn on the GPU,
        // because a full-screen picture redrawn about 30 times a second is too much for the CPU.
        addWindow(
            root, Gravity.TOP or Gravity.START, 0, 0, false,
            fullHeight = true, fullWidth = true, passThrough = true, accelerated = true
        )

        val metrics = resources.displayMetrics
        val spot = savedSpot(
            KEY_FRAME_X, KEY_FRAME_Y,
            (metrics.widthPixels - dp(FRAME_STRIP_W)) / 2, (metrics.heightPixels * 0.135f).roundToInt(), FRAME_STRIP_W, FRAME_STRIP_H
        )
        addWindow(frameStrip(), Gravity.TOP or Gravity.START, spot.first, spot.second, false, touch = { lp ->
            tapOrDrag(lp, KEY_FRAME_X, KEY_FRAME_Y, null)
        })

        // Three tools on each lower cyan line, leaving the FPS dome clear. The picture's lower
        // interior runs down to about 86% of the screen height, so the groups sit just above that.
        val groupWidth = dp(FRAME_GROUP_W)
        val top = (metrics.heightPixels * 0.775f).roundToInt()
        addWindow(
            frameToolGroup(listOf(Tool.SCREENSHOT, Tool.RECORD, Tool.TIMER), false), Gravity.TOP or Gravity.START,
            (metrics.widthPixels * 0.285f).roundToInt(), top, false
        )
        addWindow(
            frameToolGroup(listOf(Tool.COUNTER, Tool.STOPWATCH), true), Gravity.TOP or Gravity.START,
            (metrics.widthPixels * 0.715f).roundToInt() - groupWidth, top, false
        )
    }

    /** Under the GPU number: a note when the number is the clock and not a load. Empty when it is a load. */
    private fun gpuSub(): String {
        val r = perf
        return when {
            r.gpuPercent != null -> ""
            r.gpuMhz != null -> "CLOCK ONLY"
            else -> shortWhy(r.gpuNote).uppercase()
        }
    }

    /** The only part of the frame that takes touches besides the tools: the mode, three layouts, switch, collapse, close. */
    private fun frameStrip(): View {
        val card = glassCard(FRAME_STRIP_W, FRAME_STRIP_H)
        card.put(modeChip(78, 26, 9f), 6, 7, 78, 26)
        val pills = listOf(
            Triple(Overlay.COMPACT, "COMPACT", 50),
            Triple(Overlay.X_MODE, "X MODE", 46),
            Triple(Overlay.NOSTALGIA, "NOSTALGIA", 58)
        )
        var x = 88
        for ((layout, label, pillW) in pills) {
            val pill = chip(label, pillW, 26, 8f)
            pill.isClickable = true
            pill.isFocusable = true
            pill.contentDescription = "Switch to the ${layout.label} layout"
            pill.setOnClickListener { chooseLayout(layout) }
            pill.setOnLongClickListener {
                showLayoutPicker()
                true
            }
            card.put(pill, x, 7, pillW, 26)
            x += pillW + 3
        }
        card.put(switchButton(26), x, 7, 26, 26)
        card.put(collapseButton(26), x + 29, 7, 26, 26)
        card.put(closeButton(26), x + 58, 7, 26, 26)
        return card
    }

    private fun frameToolGroup(tools: List<Tool>, withToolbox: Boolean): View {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(0, 0, 0, 0)
        }
        tools.forEach { tool ->
            val button = CircleIconButton(this, tool.icon, tool.label, 28)
            button.setOnClickListener { onTool(tool) }
            button.setOnLongClickListener { onToolHold(tool); true }
            themed {
                when {
                    toolActive(tool) -> button.setOn(true)
                    tool.primary -> button.primary()
                    else -> button.idle()
                }
            }
            group.addView(button, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        if (withToolbox) group.addView(toolboxButton(28), LinearLayout.LayoutParams(dp(32), dp(32)))
        return group
    }

    // Energy Rail: two slim rails on the screen edges, each opens a flyout ---------------------------

    private fun buildRail() {
        val metrics = resources.displayMetrics
        val screenDp = (metrics.heightPixels / metrics.density).toInt()
        val railH = (screenDp * 0.64f).toInt().coerceIn(276, 340).coerceAtMost(screenDp - 8)
        addWindow(railSide(true, railH), Gravity.START or Gravity.CENTER_VERTICAL, 0, 0, false)
        addWindow(railSide(false, railH), Gravity.END or Gravity.CENTER_VERTICAL, 0, 0, false)
    }

    private fun railCaption(): String =
        if (perf.fpsFromScreen) "SCREEN" else perf.frameMs?.let { oneDecimal(it) + "ms" } ?: shortWhy(perf.fpsNote)

    /** One rail with its flyout when that one is open. The left rail is the frame rate, the right one the battery. */
    private fun railSide(left: Boolean, h: Int): View {
        val id = if (left) 1 else 2
        val open = railFlyout == id
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutDirection = View.LAYOUT_DIRECTION_LTR
        row.gravity = Gravity.CENTER_VERTICAL

        val rail = EnergyRailView(this, if (left) "FPS" else "BAT", !left)
        rail.open = open
        rail.contentDescription = if (left) "Frame rate rail, tap for the tools" else "Battery rail, tap for the levels"
        rail.setOnClickListener {
            railFlyout = if (railFlyout == id) 0 else id
            render(animate = false)
        }
        if (left) {
            live {
                rail.fraction = fpsFraction()
                rail.value = fpsText()
                rail.caption = railCaption()
            }
        } else {
            live {
                rail.fraction = snap.batteryPercent?.let { it / 100f }
                rail.value = pct(snap.batteryPercent)
                rail.caption = temp(snap.batteryTempC)
            }
        }
        themed { rail.invalidate() }

        val railParams = LinearLayout.LayoutParams(dp(RAIL_W), dp(h))
        val flyout: View? = if (!open) null else if (left) railTools(h) else railLevels(h)
        val flyParams = LinearLayout.LayoutParams(dp(FLY_W), dp(h))
        if (left) {
            row.addView(rail, railParams)
            if (flyout != null) row.addView(flyout, flyParams)
        } else {
            if (flyout != null) row.addView(flyout, flyParams)
            row.addView(rail, railParams)
        }
        return row
    }

    /** Left flyout: the mode, the six tools and the layout, collapse and close buttons. */
    private fun railTools(h: Int): View {
        val card = glassCard(FLY_W, h)
        card.put(modeChip(176, 30, 10.5f), 10, 10, 176, 30)
        // Every tool, two across, in a block that scrolls; the three buttons stay below it.
        val all = Tool.entries
        val rows = (all.size + 1) / 2
        val grid = fixedFrame(FLY_W, 4 + rows * 60)
        all.forEachIndexed { index, tool ->
            grid.put(toolTile(tool, 84f, 56f, 10f), 10 + (index % 2) * 92, 4 + (index / 2) * 60, 84, 56)
        }
        card.put(scrollOf(grid), 0, 44, FLY_W, h - 44 - 40)
        val y = h - 36
        card.put(switchButton(30), 43, y, 30, 30)
        card.put(collapseButton(30), 83, y, 30, 30)
        card.put(closeButton(30), 123, y, 30, 30)
        return card
    }

    /** Right flyout: volume, brightness, the three switches and the live numbers. */
    private fun railLevels(h: Int): View {
        val card = glassCard(FLY_W, h)
        card.put(levelRow(Level.VOLUME), 10, 10, 176, 44)
        card.put(levelRow(Level.BRIGHTNESS), 10, 58, 176, 44)
        Toggle.entries.forEachIndexed { index, toggle ->
            card.put(toggleTile(toggle, 56f, 52f, 9.5f), 10 + index * 61, 110, 56, 52)
        }
        card.put(
            statsRow(listOf<Pair<String, () -> String>>("FPS" to { fpsText() }, "CPU" to { pct(perf.cpuPercent) }, "GPU" to { gpuText() })),
            10, 172, 176, 18
        )
        card.put(
            statsRow(listOf<Pair<String, () -> String>>("RAM" to { gb(snap.ramUsedGb) }, "TEMP" to { temp(snap.batteryTempC) })),
            10, 194, 176, 18
        )
        return card
    }

    // Solar System: animated planetary hub with contextual tool panels -----------------------------

    private fun buildSolar() {
        val glScene = SolarSystemGlView(this)
        val solar = SolarSystemView(this)
        solar.onSceneChanged = { yaw, pitch, zoom, focus, progress, focusMoon, rotationPaused, rotationSpeed, travelFrom, travelTo, travelProgress, bodyRotation ->
            glScene.updateCamera(yaw, pitch, zoom, focus, progress, focusMoon, rotationPaused, rotationSpeed, travelFrom, travelTo, travelProgress, bodyRotation)
        }
        solar.sceneBodyPositions = { glScene.projectedBodyPositions() }
        solar.onSceneTap = { x, y ->
            val hit = glScene.hitTestMoon(x, y)
            if (hit != null) {
                solar.openMoonFromScene(hit.body, hit.moonName)
                true
            } else false
        }
        glScene.updateCamera(0f, 0f, 1f, null, 0f)
        solar.contentDescription = "Solar System overlay. Drag to rotate, pinch to zoom. Tap a planet to fly toward it."
        solar.onToolTapped = { solarTool ->
            when (solarTool) {
                SolarTool.MODE_CHANGER -> showModePicker()
                SolarTool.LAYOUT_SWITCHER -> showLayoutPicker()
                SolarTool.SCREENSHOT -> onTool(Tool.SCREENSHOT)
                SolarTool.RECORD -> onTool(Tool.RECORD)
                SolarTool.TIMER -> onTool(Tool.TIMER)
                SolarTool.STOPWATCH -> onTool(Tool.STOPWATCH)
                SolarTool.COUNTER -> onTool(Tool.COUNTER)
                SolarTool.BOOST -> onTool(Tool.BOOST)
                SolarTool.FPS -> onTool(Tool.FPS)
                SolarTool.PING -> onTool(Tool.PING)
                SolarTool.LOCK_HUD -> onTool(Tool.LOCK_HUD)
                SolarTool.REPORT -> onTool(Tool.REPORT)
                SolarTool.FLASH -> onTool(Tool.FLASH)
                SolarTool.ROTATION -> onTool(Tool.ROTATION)
                SolarTool.SOLAR_ROTATION -> onTool(Tool.ROTATION)
                SolarTool.MAX_BRIGHT -> onTool(Tool.MAX_BRIGHT)
                SolarTool.MUTE -> flip(Toggle.MUTE)
                SolarTool.DND -> flip(Toggle.DND)
                SolarTool.VIBRATION -> flip(Toggle.VIBRATION)
                SolarTool.VOLUME -> showSolarLevel(Level.VOLUME)
                SolarTool.BRIGHTNESS -> showSolarLevel(Level.BRIGHTNESS)
            }
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
        }
        root.addView(
            glScene,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            solar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            closeButton(32),
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(12)
                topMargin = dp(12)
            }
        )
        root.addView(
            collapseButton(32),
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
                rightMargin = dp(12)
                topMargin = dp(12)
            }
        )
        addWindow(
            root,
            Gravity.TOP or Gravity.START,
            0,
            0,
            true,
            fullHeight = true,
            intoCutout = true,
            fullWidth = true
        )
    }

    /** Opens the real system level slider in a small companion card from Saturn. */
    private fun showSolarLevel(level: Level) {
        val card = fixedFrame(260, 76)
        card.setBackgroundColor(Color.argb(242, 8, 12, 22))
        card.put(levelRow(level), 10, 24, 240, 44)
        card.put(closeButton(22), 232, 2, 22, 22)
        addWindow(card, Gravity.CENTER, 0, 0, true)
    }

    // Orbit: a round hub; tap it and the tools fan out around it -------------------------------------

    private fun buildOrbit() {
        val fan = orbitFan
        val size = if (fan) ORBIT_FAN else ORBIT_HUB
        val root = fixedFrame(size, size)
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        val centre = size / 2
        val hubSize = if (fan) 68 else 56

        val hub = OrbitHubView(this)
        live {
            hub.load = fraction(perf.cpuPercent)
            hub.fpsText = fpsText()
        }
        themed { hub.invalidate() }
        root.put(hub, centre - hubSize / 2, centre - hubSize / 2, hubSize, hubSize)

        if (fan) {
            hub.isClickable = true
            hub.isFocusable = true
            hub.contentDescription = "Close the tool ring"
            hub.setOnClickListener {
                orbitFan = false
                render()
            }
            root.put(
                statsRow(listOf<Pair<String, () -> String>>("CPU" to { pct(perf.cpuPercent) }, "GPU" to { gpuText() })),
                centre - 60, centre + 38, 120, 16
            )
            root.put(
                statsRow(listOf<Pair<String, () -> String>>("RAM" to { gb(snap.ramUsedGb) }, "TEMP" to { temp(snap.batteryTempC) })),
                centre - 60, centre + 56, 120, 16
            )
            val modeButton = CircleIconButton(
                this, modeIcon(GameCoreSettings(this).load().selectedMode), "Performance mode, tap to change", 44
            )
            modeButton.setOnClickListener { showModePicker() }
            themed { modeButton.primary() }
            val ring: List<View> = listOf(
                modeButton,
                toolButton(Tool.SCREENSHOT), toolButton(Tool.RECORD), toolButton(Tool.TIMER),
                switchButton(44),
                toolButton(Tool.COUNTER), toolButton(Tool.STOPWATCH), toolboxButton(44)
            )
            ring.forEachIndexed { index, button ->
                val angle = Math.toRadians(-90.0 + index * 45.0)
                val bx = centre + (ORBIT_RING * cos(angle)).roundToInt() - 20
                val by = centre + (ORBIT_RING * sin(angle)).roundToInt() - 20
                root.put(button, bx, by, 40, 40)
                popOut(button, centre - 20 - bx, centre - 20 - by, index)
            }
            root.put(closeButton(28), 4, 4, 28, 28)
            root.put(collapseButton(28), size - 32, 4, 28, 28)
        }

        val metrics = resources.displayMetrics
        val spot = savedSpot(
            KEY_ORBIT_X, KEY_ORBIT_Y,
            metrics.widthPixels - dp(ORBIT_HUB) - dp(24), (metrics.heightPixels - dp(ORBIT_HUB)) / 2,
            ORBIT_HUB, ORBIT_HUB
        )
        if (fan) {
            // Open, the window is bigger and centred on the hub's spot, kept on screen.
            val shift = dp((ORBIT_FAN - ORBIT_HUB) / 2)
            val x = (spot.first - shift).coerceIn(0, (metrics.widthPixels - dp(ORBIT_FAN)).coerceAtLeast(0))
            val y = (spot.second - shift).coerceIn(0, (metrics.heightPixels - dp(ORBIT_FAN)).coerceAtLeast(0))
            addWindow(root, Gravity.TOP or Gravity.START, x, y, false)
        } else {
            addWindow(root, Gravity.TOP or Gravity.START, spot.first, spot.second, false, touch = { lp ->
                tapOrDrag(lp, KEY_ORBIT_X, KEY_ORBIT_Y) {
                    handler.post {
                        orbitFan = true
                        render()
                    }
                }
            })
        }
    }

    /** A ring button flies out from the hub, one after another. [fromDx] and [fromDy] are in dp. */
    private fun popOut(view: View, fromDx: Int, fromDy: Int, index: Int) {
        if (!entranceOn) return
        view.alpha = 0f
        view.scaleX = 0.3f
        view.scaleY = 0.3f
        view.translationX = dpf(fromDx.toFloat())
        view.translationY = dpf(fromDy.toFloat())
        view.post {
            view.animate()
                .alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setStartDelay(60L + index * 35L)
                .setDuration(280L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
        }
    }

    // Core: two full-height panels, mode cards on the left and tools on the right ------------------

    private fun buildCore() {
        addWindow(corePanel(true), Gravity.START or Gravity.TOP, 0, 0, false, fullHeight = true, intoCutout = true)
        addWindow(corePanel(false), Gravity.END or Gravity.TOP, 0, 0, false, fullHeight = true, intoCutout = true)
    }

    /** Camera cutout depth on the left and right screen edges in px, when Android reports it. */
    private fun cutoutSides(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
            val cutout = display?.cutout
            if (cutout != null) return cutout.safeInsetLeft to cutout.safeInsetRight
        }
        return 0 to 0
    }

    /** A readout column child that slides along the chevron band so it hugs it, see [followBand]. */
    private class Follower(val view: View, val taperDp: Float)

    /**
     * One full-height side panel. The body is drawn right to the screen edge, under the camera
     * cutout if there is one, and the controls are pushed in by the cutout depth so none of them
     * sits behind the camera. The panel is always laid out left to right, whatever the language.
     */
    private fun corePanel(left: Boolean): View {
        val designW = CORE_PANEL_W
        val root = fixedFrame(designW, 0)
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        root.tag = if (left) TAG_LEFT else TAG_RIGHT
        val chevron = ChevronPanelDrawable(
            left, designW.toFloat(), CORE_TOP_INSET, CORE_BOTTOM_INSET, CORE_BAND, CORE_APEX, BandGlyph.HIDE, dpf(1f)
        )
        chevrons.add(chevron)
        root.background = chevron

        val kit = IntroKit()
        introKits[root] = kit
        val followers = ArrayList<Follower>()
        val content = if (left) coreLeftContent(kit, followers) else coreRightContent(kit, followers)

        val screenH = resources.displayMetrics.heightPixels
        val baseMargin = dp(if (left) CORE_EDGE_GAP else designW - CORE_EDGE_GAP - CORE_CONTENT_W)
        val contentParams = FrameLayout.LayoutParams(dp(CORE_CONTENT_W), MATCH, Gravity.TOP or Gravity.START)
        contentParams.marginStart = baseMargin
        contentParams.topMargin = dp(10)
        contentParams.bottomMargin = maxOf(dp(12), (screenH * 0.06f).toInt())
        root.addView(content, contentParams)

        // Tap the band to retract both panels into the trigger.
        val handle = bandHandle(if (left) "Hide the left panel" else "Hide the right panel") { collapse() }
        root.addView(
            handle,
            FrameLayout.LayoutParams(dp(46), dp(96), (if (left) Gravity.END else Gravity.START) or Gravity.TOP)
        )
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            handle.translationY = (bottom - top) * CORE_APEX - dp(48)
            followBand(root, followers, left)
        }

        var inset = 0
        fun applyInset(px: Int) {
            if (px <= inset) return
            inset = px
            chevron.outerExtraPx = px
            root.minimumWidth = dp(designW) + px
            if (left) contentParams.marginStart = baseMargin + px
            content.layoutParams = contentParams
            root.requestLayout()
        }
        val sides = cutoutSides()
        applyInset(if (left) sides.first else sides.second)
        root.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 28) {
                val cut = insets.displayCutout
                applyInset(if (left) (cut?.safeInsetLeft ?: 0) else (cut?.safeInsetRight ?: 0))
            }
            insets
        }
        return root
    }

    /** Transparent touch area over the band's point. */
    private fun bandHandle(description: String, onClick: () -> Unit): View {
        val handle = View(this)
        handle.isClickable = true
        handle.isFocusable = true
        handle.contentDescription = description
        handle.setOnClickListener { onClick() }
        return handle
    }

    /** Distance in dp from the screen edge to the band's inner edge at [yDp] down a panel [hDp] tall. */
    private fun bandInnerDp(yDp: Float, hDp: Float): Float {
        val y = yDp.coerceIn(0f, hDp)
        val apexY = hDp * CORE_APEX
        val inner = CORE_PANEL_W - CORE_BAND
        return if (y <= apexY) {
            inner - CORE_TOP_INSET * (1f - y / apexY)
        } else {
            inner - CORE_BOTTOM_INSET * ((y - apexY) / (hDp - apexY))
        }
    }

    /**
     * Slides each readout sideways until it sits just inside the chevron band at its height, which
     * gives the staircase look of the reference panels. A wedge slider is narrower at the bottom,
     * so its [Follower.taperDp] lets it creep that much closer to the band down there.
     */
    private fun followBand(root: View, followers: List<Follower>, left: Boolean) {
        val density = resources.displayMetrics.density
        val hDp = root.height / density
        if (hDp < 100f) return
        for (item in followers) {
            val view = item.view
            var y = 0
            var node: View = view
            while (node !== root) {
                y += node.top
                node = node.parent as? View ?: break
            }
            val top = bandInnerDp(y / density, hDp) - CORE_BAND_GAP - CORE_GAUGE_BASE
            val bottom = bandInnerDp((y + view.height) / density, hDp) - CORE_BAND_GAP - CORE_GAUGE_BASE + item.taperDp
            val shift = minOf(top, bottom).coerceIn(0f, CORE_SHIFT)
            view.translationX = (if (left) shift else -shift) * density
        }
    }

    private fun homeButton(size: Int): CircleIconButton {
        val button = CircleIconButton(this, OverlayIcons.HOME, "Open GameCore", size)
        button.setOnClickListener {
            val open = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (open == null || runCatching { startActivity(open) }.isFailure) toast("Could not open GameCore")
        }
        return button
    }

    private fun modeIcon(mode: GameMode): String = when (mode) {
        GameMode.OVERCLOCK -> OverlayIcons.GAUGE
        GameMode.DIABLO -> OverlayIcons.FLAME
        GameMode.PERFORMANCE -> OverlayIcons.BOLT
        GameMode.STANDARD -> OverlayIcons.SLIDERS
        GameMode.POWER_SAVER -> OverlayIcons.LEAF
        GameMode.ULTRA_POWER_SAVER -> OverlayIcons.BATTERY
    }

    private fun modeLine(mode: GameMode): String = when (mode) {
        GameMode.OVERCLOCK -> "Top clocks (root)"
        GameMode.DIABLO -> "High clocks (root)"
        GameMode.PERFORMANCE -> "High perf"
        GameMode.STANDARD -> "System default"
        GameMode.POWER_SAVER -> "Saves power"
        GameMode.ULTRA_POWER_SAVER -> "Saves more"
    }

    private fun modeShort(mode: GameMode): String = when (mode) {
        GameMode.OVERCLOCK -> "Overclock"
        GameMode.DIABLO -> "Diablo"
        GameMode.PERFORMANCE -> "Performance"
        GameMode.STANDARD -> "Standard"
        GameMode.POWER_SAVER -> "Power saver"
        GameMode.ULTRA_POWER_SAVER -> "Ultra saver"
    }

    private fun scrollOf(content: View, sidePadDp: Int = 0): ScrollView {
        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        if (sidePadDp > 0) {
            scroll.setPadding(dp(sidePadDp), 0, dp(sidePadDp), 0)
            scroll.clipToPadding = false
        }
        scroll.addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        return scroll
    }

    /** Adds [view] to a readout column. [hDp] of 0 means it takes whatever height is left. */
    private fun addReadout(
        region: LinearLayout,
        view: View,
        wDp: Int,
        hDp: Int,
        alignStart: Boolean,
        followers: MutableList<Follower>,
        taperDp: Float = 0f,
        topMarginDp: Int = 0
    ) {
        val lp = LinearLayout.LayoutParams(dp(wDp), if (hDp > 0) dp(hDp) else 0, if (hDp > 0) 0f else 1f)
        lp.gravity = if (alignStart) Gravity.START else Gravity.END
        lp.topMargin = dp(topMarginDp)
        region.addView(view, lp)
        followers.add(Follower(view, taperDp))
    }

    /** Icon over a big value, the small column beside a wedge slider. */
    private fun levelInfo(level: Level, value: TextView, sp: Float): View {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER_HORIZONTAL
        column.setPadding(0, dp(4), 0, 0)
        val icon = IconView(this, level.icon, Pal.CRIMSON_LIGHT)
        themed { icon.tint = Pal.CRIMSON_LIGHT }
        column.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
        value.textSize = sp
        value.gravity = Gravity.CENTER
        val valueParams = LinearLayout.LayoutParams(MATCH, WRAP)
        valueParams.topMargin = dp(6)
        column.addView(value, valueParams)
        return column
    }

    private fun coreLeftContent(kit: IntroKit, followers: MutableList<Follower>): View {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        listOf(homeButton(34), switchButton(34), closeButton(34)).forEachIndexed { index, button ->
            val lp = LinearLayout.LayoutParams(dp(34), dp(34))
            if (index > 0) lp.marginStart = dp(8)
            header.addView(button, lp)
            kit.pop.add(button)
        }
        column.addView(header, LinearLayout.LayoutParams(MATCH, dp(34)))

        val body = LinearLayout(this)
        body.orientation = LinearLayout.HORIZONTAL
        val bodyParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        bodyParams.topMargin = dp(8)
        column.addView(body, bodyParams)

        // Six mode cards and the Energy Cube. Tapping a mode card applies that mode for real.
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        fun cardParams() = LinearLayout.LayoutParams(dp(CORE_CARD_W), dp(64)).apply { bottomMargin = dp(8) }
        for (mode in GameMode.entries) {
            val card = FeatureCard(this, modeIcon(mode), modeLine(mode), modeShort(mode), CORE_CARD_W.toFloat(), 64f)
            card.setOnClickListener { requestMode(mode) }
            modeCards[mode] = card
            themed { card.setChosen(shownMode == mode) }
            list.addView(card, cardParams())
            kit.pop.add(card)
        }
        val cube = FeatureCard(this, OverlayIcons.CUBE, "Trim background", "Energy cube", CORE_CARD_W.toFloat(), 64f)
        cube.setOnClickListener { boostNow() }
        list.addView(cube, cardParams())
        kit.pop.add(cube)
        body.addView(scrollOf(list, 3), LinearLayout.LayoutParams(dp(CORE_FEATURE_W), MATCH))

        // Readouts. Each one slides along the band, see followBand.
        val region = LinearLayout(this)
        region.orientation = LinearLayout.VERTICAL
        val regionParams = LinearLayout.LayoutParams(dp(CORE_LEFT_GAUGE_W + CORE_SHIFT.toInt()), MATCH)
        regionParams.marginStart = dp(8)
        body.addView(region, regionParams)

        val battery = ReadoutGauge(this, "BATTERY", "%")
        live { battery.valueText = snap.batteryPercent?.toString() ?: DASH }
        kit.gauges.add(battery)
        addReadout(region, battery, CORE_LEFT_GAUGE_W, 84, true, followers)

        val temperature = tv("", 10.5f, Pal.MUTED, true, 0.06f, Gravity.CENTER_VERTICAL or Gravity.START)
        live { temperature.text = "BAT TEMP  " + temp(snap.batteryTempC) }
        kit.pop.add(temperature)
        addReadout(region, temperature, CORE_LEFT_GAUGE_W, 16, true, followers, topMarginDp = 2)

        addReadout(region, perfStrip(kit), CORE_LEFT_GAUGE_W, 41, true, followers, topMarginDp = 6)

        val modeButton = ModeChip(this, CORE_LEFT_GAUGE_W.toFloat(), 26f)
        modeButton.contentDescription = "Performance mode, tap to change"
        modeButton.setOnClickListener { showModePicker() }
        themed { modeButton.look(false) }
        live { modeButton.swapText(modeLabel() + " \u25BE") }
        kit.pop.add(modeButton)
        addReadout(region, modeButton, CORE_LEFT_GAUGE_W, 26, true, followers, topMarginDp = 8)

        val volumeValue = tv(DASH, 17f, Color.WHITE, true, 0f, Gravity.CENTER)
        val volumeWedge = WedgeSlider(this, true)
        volumeWedge.contentDescription = Level.VOLUME.label
        bindLevel(Level.VOLUME, volumeWedge, volumeValue)
        kit.wedges.add(volumeWedge)
        val volumeBox = LinearLayout(this)
        volumeBox.orientation = LinearLayout.HORIZONTAL
        volumeBox.addView(levelInfo(Level.VOLUME, volumeValue, 17f), LinearLayout.LayoutParams(0, MATCH, 1f))
        volumeBox.addView(volumeWedge, LinearLayout.LayoutParams(dp(CORE_WEDGE_W), MATCH))
        addReadout(region, volumeBox, CORE_LEFT_GAUGE_W, 0, true, followers, taperDp = CORE_WEDGE_TAPER, topMarginDp = 8)
        return column
    }

    /** FPS, CPU and GPU side by side. Tap for the details or the reason a value is a dash. */
    private fun perfStrip(kit: IntroKit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        fun cell(label: String, weight: Float, value: () -> String, sub: () -> String) {
            val column = LinearLayout(this)
            column.orientation = LinearLayout.VERTICAL
            val name = tv(label, 8.5f, Pal.MUTED, true, 0.12f)
            val number = tv(value(), 15f, Color.WHITE, true)
            val small = tv(sub(), 8.5f, Pal.MUTED)
            live {
                number.text = value()
                small.text = sub()
            }
            column.addView(name, LinearLayout.LayoutParams(MATCH, dp(11)))
            column.addView(number, LinearLayout.LayoutParams(MATCH, dp(19)))
            column.addView(small, LinearLayout.LayoutParams(MATCH, dp(11)))
            column.contentDescription = label
            column.setOnClickListener { explainPerf() }
            row.addView(column, LinearLayout.LayoutParams(0, MATCH, weight))
            kit.pop.add(column)
        }
        cell("FPS", 1.1f, { fpsText() }, { perf.frameMs?.let { oneDecimal(it) + "ms" } ?: shortWhy(perf.fpsNote) })
        cell("CPU", 1f, { pct(perf.cpuPercent) }, { perf.busiestCorePercent?.let { "max $it%" } ?: shortWhy(perf.cpuNote) })
        cell("GPU", 1f, { gpuText() }, { if (perf.gpuPercent == null) shortWhy(perf.gpuNote) else "" })
        return row
    }

    private fun coreRightContent(kit: IntroKit, followers: MutableList<Follower>): View {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL

        // The label sits next to the collapse button on the outer side, clear of the band.
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val title = tv("TOOLS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f, Gravity.END or Gravity.CENTER_VERTICAL)
        themed { title.setTextColor(Pal.CRIMSON_LIGHT) }
        header.addView(title, LinearLayout.LayoutParams(WRAP, WRAP))
        val hideButton = collapseButton(34)
        val hideParams = LinearLayout.LayoutParams(dp(34), dp(34))
        hideParams.marginStart = dp(10)
        header.addView(hideButton, hideParams)
        kit.pop.add(hideButton)
        column.addView(header, LinearLayout.LayoutParams(MATCH, dp(34)))

        val body = LinearLayout(this)
        body.orientation = LinearLayout.HORIZONTAL
        val bodyParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        bodyParams.topMargin = dp(8)
        column.addView(body, bodyParams)

        // Readouts on the band side.
        val region = LinearLayout(this)
        region.orientation = LinearLayout.VERTICAL
        body.addView(region, LinearLayout.LayoutParams(dp(CORE_RIGHT_GAUGE_W + CORE_SHIFT.toInt()), MATCH))

        val ram = ReadoutGauge(this, "RAM", "GB")
        live { ram.valueText = snap.ramUsedGb?.let { String.format(Locale.US, "%.1f", it) } ?: DASH }
        kit.gauges.add(ram)
        addReadout(region, ram, CORE_RIGHT_GAUGE_W, 74, false, followers)

        val dndChip = ModeChip(this, CORE_RIGHT_GAUGE_W.toFloat(), 26f)
        dndChip.contentDescription = Toggle.DND.label
        dndChip.setOnClickListener { flip(Toggle.DND) }
        themed { dndChip.look(isOn(Toggle.DND)) }
        live { dndChip.swapText(if (isOn(Toggle.DND)) "DND ON" else "DND OFF") }
        kit.pop.add(dndChip)
        addReadout(region, dndChip, CORE_RIGHT_GAUGE_W, 26, false, followers, topMarginDp = 8)

        val brightValue = tv(DASH, 11f, Color.WHITE, true, 0f, Gravity.CENTER)
        val brightWedge = WedgeSlider(this, false)
        brightWedge.contentDescription = Level.BRIGHTNESS.label
        bindLevel(Level.BRIGHTNESS, brightWedge, brightValue)
        kit.wedges.add(brightWedge)
        val brightBox = LinearLayout(this)
        brightBox.orientation = LinearLayout.HORIZONTAL
        brightBox.addView(brightWedge, LinearLayout.LayoutParams(dp(CORE_WEDGE_W), MATCH))
        brightBox.addView(levelInfo(Level.BRIGHTNESS, brightValue, 11f), LinearLayout.LayoutParams(0, MATCH, 1f))
        addReadout(region, brightBox, CORE_RIGHT_GAUGE_W, 0, false, followers, taperDp = CORE_WEDGE_TAPER, topMarginDp = 8)

        // Tool grid: every tool that has a switch or a one-tap action, two to a row.
        val tiles = ArrayList<View>()
        for (tool in Tool.entries) if (tool != Tool.BOOST) tiles.add(toolTile(tool, CORE_TILE_W.toFloat(), 56f, 9.5f))
        for (toggle in Toggle.entries) tiles.add(toggleTile(toggle, CORE_TILE_W.toFloat(), 56f, 9.5f))
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        tiles.chunked(2).forEachIndexed { rowIndex, pair ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            pair.forEachIndexed { index, tile ->
                val lp = LinearLayout.LayoutParams(dp(CORE_TILE_W), dp(56))
                if (index > 0) lp.marginStart = dp(6)
                row.addView(tile, lp)
                kit.pop.add(tile)
            }
            val rowParams = LinearLayout.LayoutParams(WRAP, WRAP)
            if (rowIndex > 0) rowParams.topMargin = dp(6)
            grid.addView(row, rowParams)
        }
        val gridParams = LinearLayout.LayoutParams(dp(CORE_GRID_W), MATCH)
        gridParams.marginStart = dp(8)
        body.addView(scrollOf(grid), gridParams)
        return column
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
        card.put(tv("GAMECORE", 10f, Pal.CRIMSON_LIGHT, true, 0.16f), 72, 12, 106, 16)
        card.put(collapseButton(32), 184, 6, 32, 32)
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
        if (selected) box.setBackgroundColor(Accent.a(48))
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
        val fpsValue = tv(fpsText(), 27f, Color.WHITE, true)
        live { fpsValue.text = fpsText() }
        fpsValue.setOnClickListener { explainPerf() }
        c.put(fpsValue, 0, 0, 52, 40)
        c.put(tv("FPS", 11f, Pal.CRIMSON_LIGHT, true, 0.2f), 50, 14, 40, 16)
        c.put(modeChip(116, 26, 9.5f), 100, 0, 116, 26)
        val frameLine = tv("", 10f, Pal.MUTED, false, 0f, Gravity.END or Gravity.CENTER_VERTICAL)
        live { frameLine.text = if (perf.frameMs != null) frameLineText() else shortWhy(perf.fpsNote).uppercase() }
        c.put(frameLine, 100, 28, 116, 14)

        listOf("CPU", "GPU", "RAM").forEachIndexed { index, name ->
            val y = 52 + index * 28
            val label = tv(name, 11f, Pal.CRIMSON_LIGHT, true, 0.1f)
            c.put(label, 0, y, 34, 24)
            val bar = SegmentBar(this)
            val value = tv(DASH, 12f, Color.WHITE, true, 0f, Gravity.END or Gravity.CENTER_VERTICAL)
            when (name) {
                "CPU" -> live {
                    bar.fraction = fraction(perf.cpuPercent)
                    value.text = pct(perf.cpuPercent)
                }
                "GPU" -> live {
                    bar.fraction = gpuFraction()
                    value.text = gpuText()
                }
                else -> live {
                    bar.fraction = snap.ramUsedFraction
                    value.text = gb(snap.ramUsedGb)
                }
            }
            if (name != "RAM") {
                label.setOnClickListener { explainPerf() }
                value.setOnClickListener { explainPerf() }
            }
            c.put(bar, 38, y + 5, 128, 14)
            c.put(value, 168, y, 48, 24)
        }

        statPair(c, "BATTERY", 0, 148, 100) { pct(snap.batteryPercent) }
        statPair(c, "BAT TEMP", 112, 148, 100) { temp(snap.batteryTempC) }
    }

    /** Every tool, three across; the pane scrolls when they do not all fit. */
    private fun compactTools(c: FrameLayout) {
        val all = Tool.entries
        val rows = (all.size + 2) / 3
        val grid = fixedFrame(216, 8 + rows * 68)
        all.forEachIndexed { index, tool ->
            grid.put(toolTile(tool), (index % 3) * 75, 8 + (index / 3) * 68, 66, 58)
        }
        c.put(scrollOf(grid), 0, 0, 216, 200)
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
        val hubLabel = tv(modeLabel(), 10.5f, Accent.pale, true, 0.08f, Gravity.CENTER)
        hubLabel.isClickable = true
        hubLabel.isFocusable = true
        hubLabel.contentDescription = "Performance mode, tap to change"
        hubLabel.setOnClickListener { showModePicker() }
        live { hubLabel.text = modeLabel() + " \u25BE" }
        // The whole left part of the hub opens the mode list; only the arrow folds the drawer.
        hub.addView(hubLabel, LinearLayout.LayoutParams(0, MATCH, 1f))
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
        val fpsBig = tv(fpsText(), 44f, Color.WHITE, true)
        live { fpsBig.text = fpsText() }
        fps.addView(fpsBig, LinearLayout.LayoutParams(WRAP, WRAP))
        val fpsLabelParams = LinearLayout.LayoutParams(WRAP, WRAP)
        fpsLabelParams.marginStart = dp(6)
        fps.addView(tv("FPS", 11f, Pal.CRIMSON_LIGHT, true, 0.22f), fpsLabelParams)
        dock.put(fps, 214, 48, 212, 52)
        fps.setOnClickListener { explainPerf() }
        val frameLine = tv("", 11f, Pal.MUTED, false, 0.05f, Gravity.CENTER)
        live { frameLine.text = if (perf.frameMs != null) frameLineText() else shortWhy(perf.fpsNote).uppercase() }
        dock.put(frameLine, 214, 102, 212, 16)

        val cpuRing = RingGauge(this, "CPU")
        live {
            cpuRing.fraction = fraction(perf.cpuPercent)
            cpuRing.valueText = pct(perf.cpuPercent)
        }
        cpuRing.setOnClickListener { explainPerf() }
        dock.put(cpuRing, 18, 48, 64, 64)
        val gpuRing = RingGauge(this, "GPU")
        live {
            gpuRing.fraction = gpuFraction()
            gpuRing.valueText = gpuText()
        }
        gpuRing.setOnClickListener { explainPerf() }
        dock.put(gpuRing, 90, 48, 64, 64)
        val summary = tv("", 10.5f, Pal.TEXT)
        live { summary.text = "RAM ${gb(snap.ramUsedGb)}  \u00b7  BAT ${pct(snap.batteryPercent)}  \u00b7  ${temp(snap.batteryTempC)}" }
        dock.put(summary, 18, 118, 192, 16)

        // Every tool, three across. The block scrolls; the third row peeks out to say so.
        val all = Tool.entries
        val rows = (all.size + 2) / 3
        val toolGrid = fixedFrame(148, 4 + rows * 46)
        all.forEachIndexed { index, tool ->
            toolGrid.put(toolButton(tool, 40), (index % 3) * 52, 4 + (index / 3) * 46, 40, 40)
        }
        dock.put(scrollOf(toolGrid), 444, 44, 148, 104)
        dock.put(collapseButton(38), 508, 0, 38, 38)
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
            Accent.a(96),
            dpf(1f),
            floatArrayOf(4f, 0f, 696f, 0f, 696f, 78.7f, 662f, 124f, 38f, 124f, 4f, 78.7f),
            700f,
            128f
        )
        bar.put(inner, 0, 0, 700, 128)

        bar.put(
            statsRow(listOf<Pair<String, () -> String>>("CPU" to { pct(perf.cpuPercent) }, "GPU" to { gpuText() }, "RAM" to { gb(snap.ramUsedGb) })),
            24, 8, 200, 20
        )
        bar.put(
            statsRow(listOf<Pair<String, () -> String>>("TEMP" to { temp(snap.batteryTempC) }, "BAT" to { pct(snap.batteryPercent) })),
            476, 8, 200, 20
        )

        listOf(Tool.SCREENSHOT, Tool.RECORD, Tool.TIMER).forEachIndexed { index, tool ->
            bar.put(toolButton(tool), 32 + index * 54, 44, 44, 44)
        }
        listOf(Tool.COUNTER, Tool.STOPWATCH).forEachIndexed { index, tool ->
            bar.put(toolButton(tool), 516 + index * 54, 44, 44, 44)
        }
        // The rest of the tools, the switches and the sliders are one tap away.
        bar.put(toolboxButton(44), 516 + 2 * 54, 44, 44, 44)
        bar.put(collapseButton(28), 666, 4, 28, 28)
        bar.put(switchButton(36), 206, 48, 36, 36)
        bar.put(closeButton(36), 458, 48, 36, 36)

        val dial = FpsDial(this)
        live {
            dial.fraction = fpsFraction()
            dial.valueText = fpsText()
        }
        dial.setOnClickListener { explainPerf() }
        bar.put(dial, 230, 4, 240, 94)
        bar.put(modeChip(150, 26, 10f), 275, 98, 150, 26)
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
        releaseFrameOpenPlayer()
        lastRenderedLayout = null
        clearWindows()
        removeHud()
        morpher?.cancel()
        // If the service is killed or stopped some other way, still put the phone back as it was.
        runCatching { controls.restoreTools() }
        runCatching { controls.release() }
        if (!ending) worker.execute { runCatching { booster.stop() } }
        worker.shutdown()
        pingWorker.shutdown()
        perfWorker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.gamecore.overlay.STOP"
        const val EXTRA_GAME_PACKAGE = "com.gamecore.overlay.GAME_PACKAGE"
        /** Start armed with nothing shown: used when GameCore opens with the overlay switch on. */
        const val EXTRA_ARM_ONLY = "com.gamecore.overlay.ARM_ONLY"

        /** True while the service is alive, so the dashboard can show the real overlay state. */
        @Volatile
        var running: Boolean = false
            private set

        private const val KEY_OVERLAY = "selected_overlay"
        private const val KEY_OPEN = "panels_open"
        private const val KEY_TRIGGER_X = "trigger_x"
        private const val KEY_TRIGGER_Y = "trigger_y"
        private const val HUD_LOCKED_ALPHA = 0.8f
        private const val FRAME_ALPHA = 0.75f
        private const val KEY_SHIZUKU_ONLY = "overclock_shizuku_only"
        private const val KEY_HUD_X = "hud_x"
        private const val KEY_HUD_Y = "hud_y"
        private const val TAG_LEFT = "core_left"
        private const val TAG_RIGHT = "core_right"
        private const val TAG_TRIGGER = "trigger"
        private const val TAG_FRAME = "neon_frame"
        private const val KEY_FRAME_X = "frame_strip_x"
        private const val KEY_FRAME_Y = "frame_strip_y"
        private const val KEY_ORBIT_X = "orbit_x"
        private const val KEY_ORBIT_Y = "orbit_y"
        private const val FRAME_STRIP_W = 344
        private const val FRAME_STRIP_H = 40
        private const val FRAME_GROUP_W = 96
        private const val TOOLBOX_W = 372
        private const val TOOLBOX_H = 430
        private const val HARDWARE_W = 372
        private const val HARDWARE_H = 420
        private const val HARDWARE_REFRESH_MS = 2500L
        private const val ORBIT_RING = 96
        private const val RAIL_W = 38
        private const val FLY_W = 196
        private const val ORBIT_HUB = 72
        private const val ORBIT_FAN = 264
        private const val TRIGGER_W = 20
        private const val TRIGGER_H = 88

        // Core panel geometry in dp, for a panel on the left edge (the right one is its mirror).
        private const val CORE_PANEL_W = 360
        private const val CORE_TOP_INSET = 64f
        private const val CORE_BOTTOM_INSET = 100f
        private const val CORE_BAND = 30f
        private const val CORE_APEX = 0.31f
        private const val CORE_EDGE_GAP = 8
        private const val CORE_CONTENT_W = 292
        private const val CORE_FEATURE_W = 84
        private const val CORE_CARD_W = 78
        private const val CORE_LEFT_GAUGE_W = 130
        private const val CORE_RIGHT_GAUGE_W = 82
        private const val CORE_GRID_W = 132
        private const val CORE_TILE_W = 63
        private const val CORE_WEDGE_W = 54
        private const val CORE_WEDGE_TAPER = 35.6f

        /** Where readouts sit before they slide toward the band: dp from the screen edge to their inner side. */
        private const val CORE_GAUGE_BASE = 230f
        private const val CORE_SHIFT = 70f
        private const val CORE_BAND_GAP = 6f

        private const val EXIT_MS = 190L
        private const val MORPH_MS = 520L
        private const val SWEEP_MS = 560L
        private const val PING_MS = 2500L
        private const val PERF_MIN_GAP_MS = 1200L
        private const val CAPTURE_GRACE_MS = 40_000L
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val TICK_MS = 1500L
        private const val LEAVE_GRACE_MS = 20_000L
        private const val IDLE_WATCH_MS = 2_500L
        private const val DUMP_WATCH_MS = 5_000L
        private const val GUARD_MS = 4_000L
        private const val FIRST_WATCH_MS = 500L
        private const val NEVER_STARTED_MS = 60_000L
        private const val SYSTEM_UI = "com.android.systemui"
        private const val CHANNEL = "gamecore_overlay_service"
        private const val NOTIFICATION_ID = 7305
        private const val DASH = "\u2014"
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
