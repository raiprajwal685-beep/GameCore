package com.gamecore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Solar System overlay view inspired by Solar System Scope.
 *
 * Overview: sun + orbiting planets with continuous real-time animation.
 * Tap a planet → zoom-in and show that planet's tool panel (encyclopedia style).
 * Tap the sun → performance mode + overlay layout switcher.
 */
class SolarSystemView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onSunTapped: (() -> Unit)? = null
    var onPlanetTapped: ((SolarBody) -> Unit)? = null
    var onBackFromZoom: (() -> Unit)? = null
    var onToolTapped: ((SolarTool) -> Unit)? = null
    var onSceneChanged: ((Float, Float, Float, SolarBody?, Float, String?, Boolean, Float, SolarBody?, SolarBody?, Float) -> Unit)? = null
    var onSceneTap: ((Float, Float) -> Boolean)? = null
    var sceneBodyPositions: (() -> List<Pair<Float, Float>>)? = null
    var sceneStarPositions: (() -> List<Pair<String, Pair<Float, Float>>>)? = null

    private var zoomedBody: SolarBody? = null
    private var zoomProgress = 0f
    private var rotationPaused = false
    private var rotationSpeed = 1f
    private var showingRotationSettings = false
    private val rotationPauseHitRect = RectF()
    private val rotationSlowerHitRect = RectF()
    private val rotationFasterHitRect = RectF()
    private var animatingZoom = false
    private var animatingTravel = false
    private var travelFromBody: SolarBody? = null
    private var travelToBody: SolarBody? = null
    private var travelProgress = 0f

    private val bodies = SolarBody.entries.toTypedArray()
    private val angles = FloatArray(bodies.size) { it * 0.9f }

    private var lastFrameMs = 0L
    private val orbitAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 16_000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.008f, 0.05f)
            lastFrameMs = now
            for (i in bodies.indices) {
                if (bodies[i] == SolarBody.SUN) continue
                if (!rotationPaused) angles[i] += bodies[i].orbitSpeed * dt * rotationSpeed
            }
            invalidate()
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(28, 80, 160, 255)
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(55, 120, 180, 255)
        strokeWidth = 1.2f
        style = Paint.Style.STROKE
    }
    private val orbitAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 255, 180, 60)
        strokeWidth = 1.4f
        style = Paint.Style.STROKE
    }
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sunGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val planetPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val planetGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 200, 220, 255)
        textSize = 11f * resources.displayMetrics.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val panelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 8, 12, 22)
        style = Paint.Style.FILL
    }
    private val panelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 60, 140, 255)
        strokeWidth = 1.5f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 18f * resources.displayMetrics.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 140, 180, 255)
        textSize = 10f * resources.displayMetrics.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val toolLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 220, 230, 255)
        textSize = 12f * resources.displayMetrics.density
    }
    private val toolValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 100, 180, 255)
        textSize = 11f * resources.displayMetrics.density
        textAlign = Paint.Align.RIGHT
    }
    private val backPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 180, 210, 255)
        textSize = 16f * resources.displayMetrics.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val bodyCenters = Array(bodies.size) { FloatArray(2) }
    private val bodyRadii = FloatArray(bodies.size)
    private val toolHitRects = ArrayList<RectF>()
    private val toolHitIds = ArrayList<SolarTool>()
    private val moonHitRects = ArrayList<RectF>()
    private val moonHitIds = ArrayList<String>()
    private val moonSubTools = listOf(
        SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH,
        SolarTool.COUNTER, SolarTool.BOOST, SolarTool.FPS, SolarTool.PING,
        SolarTool.LOCK_HUD, SolarTool.REPORT, SolarTool.FLASH, SolarTool.ROTATION,
        SolarTool.MAX_BRIGHT, SolarTool.VOLUME, SolarTool.BRIGHTNESS, SolarTool.MUTE,
        SolarTool.DND, SolarTool.VIBRATION, SolarTool.MODE_CHANGER, SolarTool.LAYOUT_SWITCHER
    )
    private var showingMoons = false
    private var selectedMoon: String? = null
    private var planetToolPage = 0
    private var moonToolPage = 0
    private val previousToolPageHitRect = RectF()
    private val nextToolPageHitRect = RectF()
    private var moonBackHitRect = RectF()
    private var backHitRect = RectF()
    private var sunHitRadius = 0f
    private var cameraYaw = 0f
    private var cameraPitch = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var cameraDragging = false
    private var cameraZoom = 1f
    private var scalingCamera = false
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scalingCamera = true
            val factor = detector.scaleFactor.coerceIn(0.92f, 1.08f)
            cameraZoom = (cameraZoom * factor).coerceIn(0.65f, 3.2f)
            invalidate()
            notifyScene()
            return true
        }
    })

    init {
        // A bounded canvas keeps the orbital overlay compact instead of expanding to the display.
        minimumWidth = dp(340f).roundToInt()
        minimumHeight = dp(300f).roundToInt()
        isClickable = true
        bgPaint.shader = null
        bgPaint.color = Color.TRANSPARENT
        orbitAnimator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        orbitAnimator.cancel()
    }

    fun isZoomed(): Boolean = zoomedBody != null

    fun zoomOut() {
        if (zoomedBody == null) return
        animateZoom(false)
    }

    fun openMoonFromScene(body: SolarBody, moonName: String) {
        zoomedBody = body
        selectedMoon = moonName
        moonToolPage = 0
        showingMoons = false
        if (zoomProgress == 0f) animateZoom(true) else notifyScene()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f

        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)

        if (zoomProgress < 0.95f) updateHitTargets(cx, cy, min(w, h))
        val projected = sceneBodyPositions?.invoke().orEmpty()
        for ((index, _) in bodies.withIndex()) {
            val point = projected.getOrNull(index)
            if (point != null && point.first.isFinite() && point.second.isFinite()) {
                bodyCenters[index][0] = point.first
                bodyCenters[index][1] = point.second
            } else {
                bodyCenters[index][0] = Float.NaN
                bodyCenters[index][1] = Float.NaN
            }
        }

        // Draw the information panel first; projected labels are layered above it and remain
        // attached to their 3D objects during close-up views and planet-to-planet travel.
        if (zoomProgress > 0.05f) drawZoomed(canvas, w, h, zoomProgress)

        val occupiedLabels = ArrayList<RectF>()
        val panelRect = if (zoomProgress > 0.05f) {
            val panelW = min(w * 0.72f, dp(320f))
            val panelH = h * 0.90f
            val panelL = dp(10f)
            val panelT = (h - panelH) / 2f
            RectF(panelL, panelT, panelL + panelW, panelT + panelH)
        } else null
        for ((index, body) in bodies.withIndex()) {
            labelPaint.alpha = 225
            val textWidth = labelPaint.measureText(body.label)
            val anchorX = bodyCenters[index][0]
            val anchorY = bodyCenters[index][1]
            if (!anchorX.isFinite() || !anchorY.isFinite()) continue
            val gap = maxOf(dp(10f), bodyRadii[index] * 0.8f)
            val candidates = listOf(
                RectF(anchorX - textWidth / 2f, anchorY - gap - dp(14f), anchorX + textWidth / 2f, anchorY - gap),
                RectF(anchorX - textWidth / 2f, anchorY + gap, anchorX + textWidth / 2f, anchorY + gap + dp(14f)),
                RectF(anchorX - bodyRadii[index] - textWidth - dp(5f), anchorY - dp(7f), anchorX - bodyRadii[index] - dp(5f), anchorY + dp(7f)),
                RectF(anchorX + bodyRadii[index] + dp(5f), anchorY - dp(7f), anchorX + bodyRadii[index] + textWidth + dp(5f), anchorY + dp(7f))
            )
            val labelRect = candidates.firstOrNull { candidate ->
                candidate.left >= dp(2f) && candidate.right <= w - dp(2f) &&
                    candidate.top >= dp(2f) && candidate.bottom <= h - dp(22f) &&
                    (panelRect == null || !RectF.intersects(panelRect, candidate)) &&
                    occupiedLabels.none { RectF.intersects(it, candidate) }
            }
            if (labelRect != null) {
                occupiedLabels.add(labelRect)
                canvas.drawText(body.label, labelRect.centerX(), labelRect.bottom - dp(2f), labelPaint)
            }
        }
        val bodyTextSize = labelPaint.textSize
        val bodyTextColor = labelPaint.color
        labelPaint.textSize = dp(8f)
        labelPaint.color = Color.argb(190, 175, 205, 235)
        sceneStarPositions?.invoke().orEmpty().forEach { (name, point) ->
            val sx = point.first
            val sy = point.second
            if (!sx.isFinite() || !sy.isFinite()) return@forEach
            val textWidth = labelPaint.measureText(name)
            val candidates = listOf(
                RectF(sx - textWidth / 2f, sy - dp(17f), sx + textWidth / 2f, sy - dp(3f)),
                RectF(sx - textWidth / 2f, sy + dp(4f), sx + textWidth / 2f, sy + dp(18f)),
                RectF(sx + dp(5f), sy - dp(7f), sx + textWidth + dp(5f), sy + dp(7f))
            )
            val labelRect = candidates.firstOrNull { candidate ->
                candidate.left >= dp(2f) && candidate.right <= w - dp(2f) &&
                    candidate.top >= dp(2f) && candidate.bottom <= h - dp(22f) &&
                    occupiedLabels.none { RectF.intersects(it, candidate) }
            }
            if (labelRect != null) {
                occupiedLabels.add(labelRect)
                canvas.drawText(name, labelRect.centerX(), labelRect.bottom - dp(2f), labelPaint)
            }
        }
        labelPaint.textSize = bodyTextSize
        labelPaint.color = bodyTextColor

        if (zoomProgress < 0.95f) {
            val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(155, 190, 210, 240)
                textSize = dp(9f)
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("DRAG TO ROTATE  ·  PINCH TO ZOOM", cx, h - dp(18f), hintPaint)
        }
    }

    private fun drawGrid(canvas: Canvas, w: Float, h: Float) {
        val step = dp(48f)
        var x = 0f
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, gridPaint)
            x += step
        }
        var y = 0f
        while (y < h) {
            canvas.drawLine(0f, y, w, y, gridPaint)
            y += step
        }
    }

    private fun updateHitTargets(cx: Float, cy: Float, size: Float) {
        val maxOrbit = size * 0.71f

        for (body in bodies) {
            if (body == SolarBody.SUN) continue
            val r = body.orbitRadius * maxOrbit

        }

        for ((i, body) in bodies.withIndex()) {
            val (x, y, radius) = bodyPosition(i, cx, cy, maxOrbit)
            val yaw = Math.toRadians(cameraYaw.toDouble())
            val dx = x - cx
            val dy = y - cy
            val rotatedX = dx * cos(yaw).toFloat() - dy * sin(yaw).toFloat()
            val pitch = Math.toRadians(cameraPitch.toDouble()).toFloat()
            val rotatedY = (dx * sin(yaw).toFloat() + dy * cos(yaw).toFloat()) * cos(pitch)
            bodyCenters[i][0] = cx + rotatedX * cameraZoom
            bodyCenters[i][1] = cy + rotatedY * cameraZoom
            bodyRadii[i] = radius * cameraZoom * maxOf(1f, cameraPitch)

            if (body == SolarBody.SUN) sunHitRadius = radius * 1.6f
        }
    }

    private fun bodyPosition(index: Int, cx: Float, cy: Float, maxOrbit: Float): Triple<Float, Float, Float> {
        val body = bodies[index]
        if (body == SolarBody.SUN) {
            return Triple(cx, cy, maxOrbit * 0.09f)
        }
        val a = angles[index]
        val eccentricity = body.orbitalEccentricity
        val overviewRadius = body.orbitRadius * maxOrbit
        val physicalDistanceRadius = body.semiMajorAxisAu * 0.15f
        val renderedRadius = overviewRadius + (physicalDistanceRadius - overviewRadius) * zoomProgress
        val r = renderedRadius * (1f - eccentricity * eccentricity) /
            (1f + eccentricity * cos(a))
        val x = cx + cos(a) * r
        val y = cy + sin(a) * r * 0.72f
        val radius = maxOrbit * body.size
        return Triple(x, y, radius)
    }

    private fun drawMoonSystem(canvas: Canvas, body: SolarBody, x: Float, y: Float, radius: Float, bodyIndex: Int) {
        if (body.moons.isEmpty()) return
        val count = body.moons.size
        val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 150, 190, 235)
            style = Paint.Style.STROKE
            strokeWidth = dp(0.55f)
        }
        val moonPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val moonLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 205, 220, 242)
            textSize = dp(6.2f)
            textAlign = Paint.Align.CENTER
        }
        val orbitBase = maxOf(dp(3.2f), radius * 2.15f)
        for (moonIndex in body.moons.indices) {
            val orbit = orbitBase * (1f + moonIndex * 0.34f)
            val phase = angles[bodyIndex] * (1.6f + moonIndex * 0.19f) + moonIndex * 1.7f
            canvas.drawOval(x - orbit, y - orbit * 0.48f, x + orbit, y + orbit * 0.48f, orbitPaint)
            val mx = x + cos(phase) * orbit
            val my = y + sin(phase) * orbit * 0.48f
            val mr = maxOf(dp(1.25f), radius * 0.12f)
            moonPaint.shader = RadialGradient(
                mx - mr * 0.25f, my - mr * 0.25f, mr * 1.8f,
                intArrayOf(Color.rgb(245, 245, 235), Color.rgb(115, 130, 150), Color.rgb(35, 45, 62)),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(mx, my, mr, moonPaint)
            if (cameraZoom > 1.45f && count <= 4) {
                canvas.drawText(body.moons[moonIndex], mx, my - mr - dp(2f), moonLabelPaint)
            }
        }
    }

    private fun drawSun(canvas: Canvas, x: Float, y: Float, radius: Float) {
        sunGlowPaint.shader = RadialGradient(
            x, y, radius * 2.8f,
            intArrayOf(Color.argb(90, 255, 200, 80), Color.argb(0, 255, 160, 40)),
            floatArrayOf(0.3f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius * 2.8f, sunGlowPaint)

        sunPaint.shader = RadialGradient(
            x - radius * 0.25f, y - radius * 0.25f, radius * 1.4f,
            intArrayOf(Color.rgb(255, 245, 200), Color.rgb(255, 180, 40), Color.rgb(220, 100, 20)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, sunPaint)
    }

    private fun drawPlanet(canvas: Canvas, x: Float, y: Float, radius: Float, body: SolarBody) {
        planetGlowPaint.shader = RadialGradient(
            x, y, radius * 2.2f,
            intArrayOf(Color.argb(70, Color.red(body.color), Color.green(body.color), Color.blue(body.color)), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius * 2.2f, planetGlowPaint)

        planetPaint.shader = RadialGradient(
            x - radius * 0.3f, y - radius * 0.3f, radius * 1.5f,
            intArrayOf(lighten(body.color, 0.35f), body.color, darken(body.color, 0.35f)),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, planetPaint)

        if (body == SolarBody.SATURN) {
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(160, 220, 190, 120)
                strokeWidth = radius * 0.22f
                style = Paint.Style.STROKE
            }
            canvas.drawOval(x - radius * 1.7f, y - radius * 0.35f, x + radius * 1.7f, y + radius * 0.35f, ringPaint)
        }
    }

    private fun drawZoomed(canvas: Canvas, w: Float, h: Float, t: Float) {
        val body = zoomedBody ?: return
        val alpha = (t * 255).toInt().coerceIn(0, 255)
        val dim = Paint().apply { color = Color.argb((t * 180).toInt(), 0, 0, 0) }
        canvas.drawRect(0f, 0f, w, h, dim)
        val panelW = min(w * 0.72f, dp(320f))
        val panelH = h * 0.90f
        val panelL = dp(10f)
        val panelT = (h - panelH) / 2f
        val panelR = panelL + panelW
        val panelB = panelT + panelH
        panelBgPaint.alpha = alpha
        panelStrokePaint.alpha = alpha
        canvas.drawRoundRect(panelL, panelT, panelR, panelB, dp(10f), dp(10f), panelBgPaint)
        canvas.drawRoundRect(panelL, panelT, panelR, panelB, dp(10f), dp(10f), panelStrokePaint)
        backPaint.alpha = alpha
        titlePaint.alpha = alpha
        subtitlePaint.alpha = alpha
        val titleY = panelT + dp(30f)
        canvas.drawText("\u2039", panelL + dp(10f), titleY, backPaint)
        val title = if (showingRotationSettings) "SOLAR ROTATION" else selectedMoon ?: body.label.uppercase()
        canvas.drawText(title.take(16).uppercase(), panelL + dp(30f), titleY, titlePaint)
        val subtitle = if (selectedMoon != null) "NATURAL SATELLITE" else if (body == SolarBody.SUN) {
            "STAR · 1,392,700 KM"
        } else {
            val kind = if (body == SolarBody.PLUTO || body == SolarBody.ERIS || body == SolarBody.HAUMEA || body == SolarBody.MAKEMAKE) "DWARF PLANET" else "PLANET"
            "$kind · ${String.format("%,d", body.diameterKm.toInt())} KM · ${String.format("%.2f", body.semiMajorAxisAu)} AU"
        }
        canvas.drawText(subtitle, panelL + dp(30f), titleY + dp(15f), subtitlePaint)
        val lightingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.9f).toInt(), 255, 190, 90); textSize = dp(8f); typeface = Typeface.DEFAULT_BOLD }
        canvas.drawText("SUN + DISTANT STAR LIGHT", panelL + dp(30f), titleY + dp(28f), lightingPaint)
        backHitRect.set(panelL, panelT, panelL + dp(120f), panelT + dp(48f))
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 100, 160, 255); textSize = dp(10f); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        toolHitRects.clear(); toolHitIds.clear(); moonHitRects.clear(); moonHitIds.clear()
        previousToolPageHitRect.setEmpty(); nextToolPageHitRect.setEmpty()
        rotationPauseHitRect.setEmpty(); rotationSlowerHitRect.setEmpty(); rotationFasterHitRect.setEmpty()
        if (showingRotationSettings && body == SolarBody.SUN) {
            canvas.drawText("PLANETARY ORBITS", panelL + dp(14f), panelT + dp(62f), headerPaint)
            val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.28f).toInt(), 35, 105, 155) }
            val buttonText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 225, 240, 255); textSize = dp(11f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
            rotationPauseHitRect.set(panelL + dp(12f), panelT + dp(82f), panelR - dp(12f), panelT + dp(116f))
            canvas.drawRoundRect(rotationPauseHitRect, dp(6f), dp(6f), buttonPaint)
            canvas.drawText(if (rotationPaused) "RESUME ROTATION" else "PAUSE ROTATION", rotationPauseHitRect.centerX(), rotationPauseHitRect.centerY() + dp(4f), buttonText)
            val speedY = panelT + dp(142f)
            val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 170, 205, 245); textSize = dp(10f); typeface = Typeface.DEFAULT_BOLD }
            canvas.drawText("SIMULATION SPEED", panelL + dp(14f), speedY, speedPaint)
            val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 255, 195, 105); textSize = dp(12f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.RIGHT }
            canvas.drawText(String.format("%.2fx", rotationSpeed), panelR - dp(14f), speedY, valuePaint)
            val controlY = speedY + dp(18f)
            rotationSlowerHitRect.set(panelL + dp(12f), controlY, panelL + dp(58f), controlY + dp(34f))
            rotationFasterHitRect.set(panelR - dp(58f), controlY, panelR - dp(12f), controlY + dp(34f))
            canvas.drawRoundRect(rotationSlowerHitRect, dp(6f), dp(6f), buttonPaint)
            canvas.drawRoundRect(rotationFasterHitRect, dp(6f), dp(6f), buttonPaint)
            canvas.drawText("−", rotationSlowerHitRect.centerX(), rotationSlowerHitRect.centerY() + dp(5f), buttonText)
            canvas.drawText("+", rotationFasterHitRect.centerX(), rotationFasterHitRect.centerY() + dp(5f), buttonText)
            val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.7f).toInt(), 145, 170, 205); textSize = dp(8f); textAlign = Paint.Align.CENTER }
            canvas.drawText("0.25x MIN  ·  8.00x MAX", panelL + panelW / 2f, controlY + dp(48f), rangePaint)
            val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.72f).toInt(), 165, 185, 215); textSize = dp(8f) }
            canvas.drawText("All planets keep their relative orbital rates.", panelL + dp(14f), controlY + dp(74f), infoPaint)
        } else if (selectedMoon != null) {
            canvas.drawText("MOON SUBTOOLS", panelL + dp(14f), panelT + dp(62f), headerPaint)
            val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.8f).toInt(), 190, 210, 240); textSize = dp(9f) }
            canvas.drawText("Satellite of " + body.label, panelL + dp(14f), panelT + dp(78f), infoPaint)
            val pageSize = 3
            val pageCount = (moonSubTools.size + pageSize - 1) / pageSize
            moonToolPage = moonToolPage.coerceIn(0, pageCount - 1)
            val start = moonToolPage * pageSize
            val end = minOf(start + pageSize, moonSubTools.size)
            val rowH = dp(24f)
            var rowY = panelT + dp(94f)
            for (tool in moonSubTools.subList(start, end)) {
                val row = RectF(panelL + dp(8f), rowY, panelR - dp(8f), rowY + rowH)
                toolHitRects.add(RectF(row)); toolHitIds.add(tool)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.25f).toInt(), 40, 90, 180) }
                canvas.drawRoundRect(row, dp(4f), dp(4f), bg)
                toolLabelPaint.alpha = alpha; toolValuePaint.alpha = alpha
                canvas.drawText(tool.label, row.left + dp(8f), row.centerY() + dp(3.5f), toolLabelPaint)
                canvas.drawText("\u203A", row.right - dp(12f), row.centerY() + dp(3.5f), toolValuePaint)
                rowY += rowH + dp(3f)
            }
            val navY = panelB - dp(38f)
            previousToolPageHitRect.set(panelL + dp(8f), navY, panelL + dp(70f), navY + dp(24f))
            nextToolPageHitRect.set(panelR - dp(70f), navY, panelR - dp(8f), navY + dp(24f))
            val navPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 150, 190, 240); textSize = dp(9f); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
            canvas.drawRoundRect(previousToolPageHitRect, dp(4f), dp(4f), panelStrokePaint)
            canvas.drawRoundRect(nextToolPageHitRect, dp(4f), dp(4f), panelStrokePaint)
            canvas.drawText("PREV", previousToolPageHitRect.centerX(), previousToolPageHitRect.centerY() + dp(3f), navPaint)
            canvas.drawText("NEXT", nextToolPageHitRect.centerX(), nextToolPageHitRect.centerY() + dp(3f), navPaint)
            canvas.drawText("${moonToolPage + 1}/$pageCount", (panelL + panelR) / 2f, navY + dp(15f), navPaint)
        } else if (showingMoons) {
            canvas.drawText("MOONS · " + body.moons.size, panelL + dp(14f), panelT + dp(62f), headerPaint)
            moonBackHitRect.set(panelL + dp(8f), panelT + dp(48f), panelR - dp(8f), panelT + dp(70f))
            val rowH = dp(20f)
            var rowY = panelT + dp(76f)
            for (moon in body.moons) {
                val row = RectF(panelL + dp(8f), rowY, panelR - dp(8f), rowY + rowH)
                moonHitRects.add(RectF(row)); moonHitIds.add(moon)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.25f).toInt(), 40, 90, 180) }
                canvas.drawRoundRect(row, dp(4f), dp(4f), bg)
                toolLabelPaint.alpha = alpha
                canvas.drawText(moon, row.left + dp(8f), row.centerY() + dp(3.5f), toolLabelPaint)
                rowY += rowH + dp(2f)
            }
        } else {
            canvas.drawText("TOOLS", panelL + dp(14f), panelT + dp(62f), headerPaint)
            val pageSize = 2
            val pageCount = (body.tools.size + pageSize - 1) / pageSize
            planetToolPage = if (pageCount == 0) 0 else planetToolPage.coerceIn(0, pageCount - 1)
            val start = planetToolPage * pageSize
            val end = minOf(start + pageSize, body.tools.size)
            val rowH = dp(24f)
            var rowY = panelT + dp(76f)
            for (tool in body.tools.subList(start, end)) {
                val row = RectF(panelL + dp(8f), rowY, panelR - dp(8f), rowY + rowH)
                toolHitRects.add(RectF(row)); toolHitIds.add(tool)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.25f).toInt(), 40, 90, 180) }
                canvas.drawRoundRect(row, dp(4f), dp(4f), bg)
                toolLabelPaint.alpha = alpha; toolValuePaint.alpha = alpha
                canvas.drawText(tool.label, row.left + dp(8f), row.centerY() + dp(3.5f), toolLabelPaint)
                canvas.drawText("\u203A", row.right - dp(12f), row.centerY() + dp(3.5f), toolValuePaint)
                rowY += rowH + dp(3f)
            }
            if (pageCount > 1) {
                val navY = panelT + dp(76f) + pageSize * dp(27f)
                previousToolPageHitRect.set(panelL + dp(8f), navY, panelL + dp(70f), navY + dp(22f))
                nextToolPageHitRect.set(panelR - dp(70f), navY, panelR - dp(8f), navY + dp(22f))
                val navPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(alpha, 150, 190, 240); textSize = dp(8f); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
                canvas.drawRoundRect(previousToolPageHitRect, dp(4f), dp(4f), panelStrokePaint)
                canvas.drawRoundRect(nextToolPageHitRect, dp(4f), dp(4f), panelStrokePaint)
                canvas.drawText("PREV", previousToolPageHitRect.centerX(), previousToolPageHitRect.centerY() + dp(3f), navPaint)
                canvas.drawText("NEXT", nextToolPageHitRect.centerX(), nextToolPageHitRect.centerY() + dp(3f), navPaint)
                canvas.drawText("${planetToolPage + 1}/$pageCount", (panelL + panelR) / 2f, navY + dp(14f), navPaint)
            }
            if (body.moons.isNotEmpty()) {
                val moonRow = RectF(panelL + dp(8f), panelB - dp(34f), panelR - dp(8f), panelB - dp(8f))
                moonBackHitRect.set(moonRow)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.32f).toInt(), 30, 110, 125) }
                canvas.drawRoundRect(moonRow, dp(4f), dp(4f), bg)
                toolLabelPaint.alpha = alpha
                canvas.drawText("Moons · " + body.moons.size, moonRow.left + dp(8f), moonRow.centerY() + dp(3.5f), toolLabelPaint)
                toolValuePaint.alpha = alpha
                canvas.drawText("\u203A", moonRow.right - dp(12f), moonRow.centerY() + dp(3.5f), toolValuePaint)
            }
        }
        val descPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((alpha * 0.7f).toInt(), 160, 180, 220); textSize = dp(8f) }
        val desc = if (selectedMoon != null) "Moon selected" else if (showingMoons) "Select a moon to inspect." else "Tap a tool or view moons."
        canvas.drawText(desc, panelL + dp(12f), panelB - dp(12f), descPaint)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                cameraDragging = false
                scalingCamera = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                if (!scaleDetector.isInProgress && !scalingCamera && (cameraDragging || hypot(dx, dy) > dp(4f))) {
                    cameraDragging = true
                    cameraYaw = (cameraYaw + dx * 0.42f + 360f) % 360f
                    cameraPitch = (cameraPitch - dy * 0.42f + 360f) % 360f
                    notifyScene()
                    invalidate()
                }
                lastTouchX = event.x
                lastTouchY = event.y
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                scalingCamera = true
                cameraDragging = false
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                scalingCamera = false
                cameraDragging = false
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (remaining < event.pointerCount - 1) {
                    lastTouchX = event.getX(remaining)
                    lastTouchY = event.getY(remaining)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cameraDragging = false
                scalingCamera = false
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (cameraDragging || scalingCamera || scaleDetector.isInProgress) {
                    cameraDragging = false
                    scalingCamera = false
                    return true
                }
            }
            else -> return true
        }

        val x = event.x
        val y = event.y

        if (zoomedBody != null && zoomProgress > 0.7f) {
            if (backHitRect.contains(x, y)) {
                playTap()
                when {
                    selectedMoon != null -> { selectedMoon = null; notifyScene() }
                    showingRotationSettings -> showingRotationSettings = false
                    showingMoons -> showingMoons = false
                    else -> {
                        animateZoom(false)
                        onBackFromZoom?.invoke()
                    }
                }
                invalidate()
                return true
            }
            if (showingRotationSettings) {
                if (rotationPauseHitRect.contains(x, y)) {
                    rotationPaused = !rotationPaused
                    notifyScene(); invalidate(); return true
                }
                if (rotationSlowerHitRect.contains(x, y)) {
                    rotationSpeed = (rotationSpeed - 0.25f).coerceAtLeast(0.25f)
                    notifyScene(); invalidate(); return true
                }
                if (rotationFasterHitRect.contains(x, y)) {
                    rotationSpeed = (rotationSpeed + 0.25f).coerceAtMost(8f)
                    notifyScene(); invalidate(); return true
                }
                return true
            }
            if (selectedMoon != null) {
                for (i in toolHitRects.indices) if (toolHitRects[i].contains(x, y)) {
                    playTap(); onToolTapped?.invoke(toolHitIds[i]); return true
                }
                if (previousToolPageHitRect.contains(x, y)) {
                    playTap(); moonToolPage = (moonToolPage - 1).coerceAtLeast(0); invalidate(); return true
                }
                if (nextToolPageHitRect.contains(x, y)) {
                    playTap(); moonToolPage = (moonToolPage + 1).coerceAtMost((moonSubTools.size - 1) / 3); invalidate(); return true
                }
                if (onSceneTap?.invoke(x, y) == true) return true
                return true
            }
            if (showingMoons) {
                for (i in moonHitRects.indices) if (moonHitRects[i].contains(x, y)) {
                    playTap(); selectedMoon = moonHitIds[i]; moonToolPage = 0; notifyScene(); invalidate(); return true
                }
                if (onSceneTap?.invoke(x, y) == true) return true
                return true
            }
            if (moonBackHitRect.contains(x, y)) {
                playTap(); showingMoons = true; invalidate(); return true
            }
            for (i in toolHitRects.indices) if (toolHitRects[i].contains(x, y)) {
                playTap()
                if (zoomedBody == SolarBody.SUN && toolHitIds[i] == SolarTool.SOLAR_ROTATION) {
                    showingRotationSettings = true
                    invalidate()
                } else {
                    onToolTapped?.invoke(toolHitIds[i])
                }
                return true
            }
            if (previousToolPageHitRect.contains(x, y)) {
                playTap(); planetToolPage = (planetToolPage - 1).coerceAtLeast(0); invalidate(); return true
            }
            if (nextToolPageHitRect.contains(x, y)) {
                playTap(); planetToolPage = (planetToolPage + 1).coerceAtMost((((zoomedBody?.tools?.size ?: 0) - 1).coerceAtLeast(0)) / 2); invalidate(); return true
            }
            if (travelToBodyAt(x, y)) return true
            if (onSceneTap?.invoke(x, y) == true) return true
            return true
        }

        val sunIdx = bodies.indexOf(SolarBody.SUN)
        if (sunIdx >= 0) {
            val dx = x - bodyCenters[sunIdx][0]
            val dy = y - bodyCenters[sunIdx][1]
            if (hypot(dx, dy) <= sunHitRadius) {
                playTap()
                zoomedBody = SolarBody.SUN
                showingRotationSettings = false
                planetToolPage = 0
                showingMoons = false
                selectedMoon = null
                animateZoom(true)
                notifyScene()
                onSunTapped?.invoke()
                return true
            }
        }

        for (i in bodies.indices) {
            if (bodies[i] == SolarBody.SUN) continue
            val dx = x - bodyCenters[i][0]
            val dy = y - bodyCenters[i][1]
            if (hypot(dx, dy) <= bodyRadii[i] * 1.8f) {
                playTap()
                zoomedBody = bodies[i]
                showingRotationSettings = false
                planetToolPage = 0
                showingMoons = false
                selectedMoon = null
                animateZoom(true)
                notifyScene()
                onPlanetTapped?.invoke(bodies[i])
                return true
            }
        }
        return true
    }

    /** Travel between planets without closing the current tools panel. */
    private fun travelToBodyAt(x: Float, y: Float): Boolean {
        val current = zoomedBody ?: return false
        val projected = sceneBodyPositions?.invoke().orEmpty()
        var target: SolarBody? = null
        var best = dp(28f) * dp(28f)
        for (index in bodies.indices) {
            val body = bodies[index]
            if (body == current || body == SolarBody.SUN) continue
            val point = projected.getOrNull(index) ?: continue
            if (!point.first.isFinite() || !point.second.isFinite()) continue
            val dx = x - point.first
            val dy = y - point.second
            val distance = dx * dx + dy * dy
            if (distance < best) { best = distance; target = body }
        }
        val destination = target ?: return false
        if (animatingTravel) return true
        animatingTravel = true
        travelFromBody = current
        travelToBody = destination
        travelProgress = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1250L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                travelProgress = progress
                if (progress >= 0.5f && zoomedBody != destination) {
                    zoomedBody = destination
                    selectedMoon = null
                    showingMoons = false
                    showingRotationSettings = false
                    planetToolPage = 0
                    moonToolPage = 0
                    onPlanetTapped?.invoke(destination)
                }
                // Keep close-up scale constant: the camera flies directly between bodies.
                zoomProgress = 1f
                notifyScene()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    zoomProgress = 1f
                    travelFromBody = null
                    travelToBody = null
                    travelProgress = 0f
                    animatingTravel = false
                    notifyScene()
                    invalidate()
                }
            })
            start()
        }
        return true
    }

    private fun notifyScene() {
        onSceneChanged?.invoke(cameraYaw, cameraPitch, cameraZoom, zoomedBody, zoomProgress, selectedMoon, rotationPaused, rotationSpeed, travelFromBody, travelToBody, travelProgress)
    }

    private fun animateZoom(zoomIn: Boolean) {
        if (animatingZoom) return
        animatingZoom = true
        val start = zoomProgress
        val end = if (zoomIn) 1f else 0f
        ValueAnimator.ofFloat(start, end).apply {
            duration = 420L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                zoomProgress = it.animatedValue as Float
                notifyScene()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    animatingZoom = false
                    if (!zoomIn) zoomedBody = null
                    notifyScene()
                    invalidate()
                }
            })
            start()
        }
    }

    private fun playTap() {
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun lighten(color: Int, amount: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * amount).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * amount).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * amount).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun darken(color: Int, amount: Float): Int {
        val r = (Color.red(color) * (1f - amount)).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) * (1f - amount)).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) * (1f - amount)).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}

enum class SolarBody(
    val label: String,
    // orbitRadius is the phone-friendly overview projection; AU/eccentricity below are physical data.
    val orbitRadius: Float,
    val diameterKm: Float,
    val semiMajorAxisAu: Float,
    val orbitalPeriodDays: Float,
    val orbitalEccentricity: Float,
    val color: Int,
    val tools: List<SolarTool>,
    val moons: List<String> = emptyList()
) {
    SUN(
        "Sun", 0f, 1392700f, 0f, 0f, 0f,
        Color.rgb(255, 200, 60),
        listOf(SolarTool.MODE_CHANGER, SolarTool.SOLAR_ROTATION, SolarTool.LAYOUT_SWITCHER, SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH)
    ),
    MERCURY(
        "Mercury", 0.22f, 4879f, 0.387f, 87.969f, 0.2056f,
        Color.rgb(180, 170, 160),
        listOf(SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH, SolarTool.COUNTER, SolarTool.FPS)
    ),
    VENUS(
        "Venus", 0.32f, 12104f, 0.723f, 224.701f, 0.0068f,
        Color.rgb(230, 190, 120),
        listOf(SolarTool.TIMER, SolarTool.STOPWATCH, SolarTool.COUNTER, SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.REPORT)
    ),
    EARTH(
        "Earth", 0.42f, 12742f, 1.000f, 365.256f, 0.0167f,
        Color.rgb(70, 130, 220),
        listOf(SolarTool.FPS, SolarTool.PING, SolarTool.LOCK_HUD, SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.REPORT),
        listOf("Moon")
    ),
    MARS(
        "Mars", 0.52f, 6779f, 1.524f, 686.980f, 0.0934f,
        Color.rgb(210, 90, 60),
        listOf(SolarTool.BOOST, SolarTool.REPORT, SolarTool.FPS, SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.PING),
        listOf("Phobos", "Deimos")
    ),
    JUPITER(
        "Jupiter", 0.68f, 139820f, 5.203f, 4332.59f, 0.0489f,
        Color.rgb(210, 160, 100),
        listOf(SolarTool.FLASH, SolarTool.ROTATION, SolarTool.MAX_BRIGHT, SolarTool.FPS, SolarTool.SCREENSHOT, SolarTool.RECORD),
        listOf("Io", "Europa", "Ganymede", "Callisto")
    ),
    SATURN(
        "Saturn", 0.82f, 116460f, 9.537f, 10759.22f, 0.0565f,
        Color.rgb(220, 200, 140),
        listOf(SolarTool.VOLUME, SolarTool.BRIGHTNESS, SolarTool.MUTE, SolarTool.DND, SolarTool.VIBRATION, SolarTool.TIMER, SolarTool.STOPWATCH),
        listOf("Titan", "Enceladus", "Rhea", "Iapetus", "Dione", "Tethys", "Mimas")
    ),
    URANUS(
        "Uranus", 0.93f, 50724f, 19.191f, 30688.5f, 0.0457f,
        Color.rgb(120, 200, 210),
        listOf(SolarTool.DND, SolarTool.VIBRATION, SolarTool.MUTE, SolarTool.VOLUME, SolarTool.BRIGHTNESS, SolarTool.TIMER, SolarTool.STOPWATCH),
        listOf("Miranda", "Ariel", "Umbriel", "Titania", "Oberon")
    ),
    NEPTUNE(
        "Neptune", 1.04f, 49244f, 30.070f, 60182f, 0.0113f,
        Color.rgb(70, 100, 220),
        listOf(SolarTool.FPS, SolarTool.PING, SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH, SolarTool.COUNTER, SolarTool.VOLUME, SolarTool.BRIGHTNESS),
        listOf("Triton", "Proteus", "Nereid")
    ),
    PLUTO(
        "Pluto", 1.15f, 2376.6f, 39.482f, 90560f, 0.2488f,
        Color.rgb(190, 155, 125),
        listOf(SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH, SolarTool.FPS),
        listOf("Charon", "Styx", "Nix", "Kerberos", "Hydra")
    ),
    ERIS(
        "Eris", 1.32f, 2326f, 67.78f, 203830f, 0.44068f,
        Color.rgb(205, 205, 200),
        listOf(SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH),
        listOf("Dysnomia")
    ),
    HAUMEA(
        "Haumea", 1.19f, 1595f, 43.13f, 103774f, 0.191f,
        Color.rgb(205, 190, 170),
        listOf(SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH),
        listOf("Hi'iaka", "Namaka")
    ),
    MAKEMAKE(
        "Makemake", 1.23f, 1430f, 45.43f, 111845f, 0.159f,
        Color.rgb(190, 125, 100),
        listOf(SolarTool.SCREENSHOT, SolarTool.RECORD, SolarTool.TIMER, SolarTool.STOPWATCH),
        listOf("MK2")
    );

    val orbitSpeed: Float
        get() = if (orbitalPeriodDays <= 0f) 0f else 0.20f * 365.256f / orbitalPeriodDays

    val massKg: Double
        get() = when (this) {
            SUN -> 1.9885e30
            MERCURY -> 3.3011e23
            VENUS -> 4.8675e24
            EARTH -> 5.9724e24
            MARS -> 6.4171e23
            JUPITER -> 1.8982e27
            SATURN -> 5.6834e26
            URANUS -> 8.6810e25
            NEPTUNE -> 1.0241e26
            PLUTO -> 1.303e22
            ERIS -> 1.6466e22
            HAUMEA -> 4.006e21
            MAKEMAKE -> 3.1e21
        }

    // The Sun/planet radius ratio follows the real mean diameters. A tiny display floor keeps
    // the inner planets selectable at overview scale without inflating Jupiter.
    val physicalRenderRadius: Float get() = 0.18f * (diameterKm / 1392700f)
    val size: Float get() = if (this == SUN) 0.18f else maxOf(0.0045f, physicalRenderRadius)
}

enum class SolarTool(val label: String) {
    MODE_CHANGER("Performance Mode"),
    LAYOUT_SWITCHER("Overlay Layout"),
    SCREENSHOT("Screenshot"),
    RECORD("Record"),
    TIMER("Timer"),
    STOPWATCH("Stopwatch"),
    COUNTER("Counter"),
    BOOST("Boost"),
    FPS("FPS Readout"),
    PING("Ping"),
    LOCK_HUD("Lock Readout"),
    REPORT("Readout Report"),
    FLASH("Flashlight"),
    ROTATION("Rotation Lock"),
    SOLAR_ROTATION("Solar Rotation"),
    MAX_BRIGHT("Max Brightness"),
    VOLUME("Volume"),
    BRIGHTNESS("Brightness"),
    MUTE("Mute"),
    DND("Do Not Disturb"),
    VIBRATION("Vibration")
}
