package com.gamecore.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import com.gamecore.runtime.GameMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Colours of one performance mode: the accent, a lighter tone for text and highlights, a deeper tone for fills. */
internal class Tone(val main: Int, val light: Int, val deep: Int)

/** Each mode has its own colour, from hot red for Overclock to cool teal for Ultra Power Saver. */
internal fun modeTone(mode: GameMode): Tone = when (mode) {
    GameMode.OVERCLOCK -> Tone(Color.rgb(255, 69, 88), Color.rgb(255, 122, 136), Color.rgb(214, 26, 52))
    GameMode.DIABLO -> Tone(Color.rgb(255, 122, 26), Color.rgb(255, 168, 96), Color.rgb(204, 86, 8))
    GameMode.PERFORMANCE -> Tone(Color.rgb(255, 196, 31), Color.rgb(255, 224, 120), Color.rgb(201, 150, 4))
    GameMode.STANDARD -> Tone(Color.rgb(61, 139, 255), Color.rgb(128, 178, 255), Color.rgb(30, 92, 205))
    GameMode.POWER_SAVER -> Tone(Color.rgb(46, 213, 115), Color.rgb(116, 232, 165), Color.rgb(22, 160, 84))
    GameMode.ULTRA_POWER_SAVER -> Tone(Color.rgb(25, 211, 197), Color.rgb(104, 233, 223), Color.rgb(12, 150, 140))
}

/**
 * The overlay's live accent colour. It follows the performance mode and is blended from the old
 * mode's colour to the new one when the mode changes. Custom-drawn parts read it while drawing, so
 * they change colour with it; parts that bake colours into drawables are rebuilt by the service.
 */
internal object Accent {
    var main: Int = Color.rgb(255, 77, 99)
        private set
    var light: Int = Color.rgb(255, 107, 125)
        private set
    var deep: Int = Color.rgb(217, 25, 59)
        private set

    fun a(alpha: Int): Int = withAlpha(main, alpha)
    fun lightA(alpha: Int): Int = withAlpha(light, alpha)
    fun deepA(alpha: Int): Int = withAlpha(deep, alpha)

    /** A very light tint, readable on dark glass. */
    val pale: Int get() = mix(light, Color.WHITE, 0.62f)

    /** Top colour of the hatched band, a little brighter than [light]. */
    val bandTop: Int get() = mix(light, Color.WHITE, 0.22f)

    fun set(tone: Tone) {
        main = tone.main
        light = tone.light
        deep = tone.deep
    }

    fun blend(from: Tone, to: Tone, t: Float) {
        main = mix(from.main, to.main, t)
        light = mix(from.light, to.light, t)
        deep = mix(from.deep, to.deep, t)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun mix(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * f).roundToInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * f).roundToInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).roundToInt()
        )
    }
}

/** GameCore palette: the accent (crimson until a mode colours it) on deep black glass. */
internal object Pal {
    val CRIMSON: Int get() = Accent.main
    val CRIMSON_LIGHT: Int get() = Accent.light
    val CRIMSON_DEEP: Int get() = Accent.deep
    val TEXT: Int = Color.rgb(244, 238, 240)
    val MUTED: Int = Color.rgb(185, 174, 178)
    val GLASS: Int = Color.argb(238, 14, 7, 10)
    val GLASS_EDGE: Int get() = Accent.lightA(170)
    val TRACK: Int = Color.argb(36, 255, 255, 255)
}

/** 24x24 stroke icons, the same path data as the design mockups. */
internal object OverlayIcons {
    const val SCREENSHOT = "M4 9V5h4 M16 5h4v4 M20 15v4h-4 M8 19H4v-4 M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5"
    const val RECORD = "M12 3a9 9 0 1 0 0 18a9 9 0 0 0 0-18z M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6"
    const val TIMER = "M7 3h10 M7 21h10 M8 3v3.5L12 12l-4 5.5V21 M16 3v3.5L12 12l4 5.5V21"
    const val COUNTER = "M6 5v14 M10 5v14 M14 5v14 M18 5v14 M3.5 17L20.5 7"
    const val STOPWATCH = "M12 21a7 7 0 1 0 0-14a7 7 0 0 0 0 14z M12 10v4 M10 2.5h4 M18.5 6.5l1.5-1.5"
    const val BOOST = "M12 3c3 2 5 5 5 9l-2 3H9l-2-3c0-4 2-7 5-9z M9 15l-2 4 M15 15l2 4 M12 8.5a1.5 1.5 0 1 0 0 3a1.5 1.5 0 1 0 0-3"
    const val DND = "M20.5 13.2A8.5 8.5 0 1 1 10.8 3.5a6.6 6.6 0 0 0 9.7 9.7z"
    const val VIBRATION = "M8 5h8a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z M3.5 9v6 M20.5 9v6"
    const val POPUPS = "M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15z M10 20.5a2 2 0 0 0 4 0"
    const val VOLUME = "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z M15.5 9a4 4 0 0 1 0 6 M18 6.5a7.5 7.5 0 0 1 0 11"
    const val BRIGHTNESS = "M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8 M12 2.5v2.5 M12 19v2.5 M2.5 12H5 M19 12h2.5 M5.3 5.3l1.8 1.8 M16.9 16.9l1.8 1.8 M5.3 18.7l1.8-1.8 M16.9 7.1l1.8-1.8"
    const val CHEVRON = "M6 15l6-6 6 6"
    const val COLLAPSE = "M6 9l6 6 6-6"
    const val GAUGE = "M4.5 17a8.5 8.5 0 1 1 15 0 M12 14l4-5 M7 20h10"
    const val FLAME = "M12 3c.6 3.2 4.6 5.2 4.6 10a4.6 4.6 0 0 1-9.2 0c0-2.1 1-3.6 2.5-4.6.1 1.6.8 2.6 1.8 2.6C11.6 8.4 11 6 12 3z"
    const val SLIDERS = "M5 8h14 M5 16h14 M9 5v6 M15 13v6"
    const val LEAF = "M5 19c0-8.5 5-13.5 14-14.5 0 9-5 14.5-13 14.5 M5 19l7-7"
    const val BATTERY = "M3.5 8h14a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-14a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z M21 11v2 M5.5 11v2"
    const val HOME = "M4 11l8-7 8 7 M6 10v10h12V10 M10 20v-6h4v6"
    const val MUTE = "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z M16 9.5l5 5 M21 9.5l-5 5"
    const val FLASH = "M9 2.5h6v4H9z M10 6.5L8 10v11.5h8V10l-2-3.5 M12 12v3"
    const val ROTATE = "M4.5 12a7.5 7.5 0 0 1 13-5 M18 3v4h-4 M19.5 12a7.5 7.5 0 0 1-13 5 M6 21v-4h4"
    const val BRIGHT_MAX = "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6 M12 2v3 M12 19v3 M2 12h3 M19 12h3 M4.9 4.9l2.1 2.1 M17 17l2.1 2.1 M4.9 19.1L7 17 M17 7l2.1-2.1"
    const val PING = "M3 9a14 14 0 0 1 18 0 M6 12.5a9.5 9.5 0 0 1 12 0 M9 16a5 5 0 0 1 6 0 M12 19.5v.01"
    const val CUBE = "M12 3l8 4.5v9L12 21l-8-4.5v-9z M12 12l8-4.5 M12 12v9 M12 12L4 7.5"
    const val PULSE = "M3 12h4l2-6 4 12 2-6h6"
    const val GRID = "M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z"
    const val BOLT = "M13 2L4 14h7l-1 8 9-12h-7z"
    const val LEVELS = "M4 7h10 M18 7h2 M4 17h2 M10 17h10 M14 4v6 M6 14v6"
    const val SWITCH = "M4 8h13 M14 5l3 3-3 3 M20 16H7 M10 13l-3 3 3 3"
    const val CLOSE = "M6 6l12 12 M18 6L6 18"
    const val LOCK = "M7 11V8a5 5 0 0 1 10 0v3 M6 11h12v9H6z M12 14.5v2"
    const val REPORT = "M7 3h7l4 4v14H7z M14 3v4h4 M9.5 12h5 M9.5 15.5h5"
    /** A chip with pins on every side, for the hardware check. */
    const val CHIP = "M8 8h8v8H8z M10 3v3 M14 3v3 M10 18v3 M14 18v3 M3 10h3 M3 14h3 M18 10h3 M18 14h3"
}

/** Corner-cut rectangle as a polygon in reference (dp) coordinates. */
internal fun cutPoints(w: Float, h: Float, tl: Float, tr: Float, br: Float, bl: Float): FloatArray =
    floatArrayOf(tl, 0f, w - tr, 0f, w, tr, w, h - br, w - br, h, bl, h, 0f, h - bl, 0f, tl)

/**
 * Filled and outlined polygon. Points are given in reference coordinates (refW x refH) and are
 * scaled to the bounds the view ends up with, so the same shape works at any density.
 */
internal class PolyDrawable(
    private val fillColor: Int,
    private val strokeColor: Int,
    private val strokePx: Float,
    private val points: FloatArray,
    private val refW: Float,
    private val refH: Float
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = strokeColor
        strokeWidth = strokePx
        strokeJoin = Paint.Join.MITER
    }
    private val path = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        path.reset()
        val half = strokePx / 2f
        val w = (bounds.width() - strokePx).coerceAtLeast(1f)
        val h = (bounds.height() - strokePx).coerceAtLeast(1f)
        var i = 0
        while (i + 1 < points.size) {
            val x = bounds.left + half + points[i] / refW * w
            val y = bounds.top + half + points[i + 1] / refH * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            i += 2
        }
        path.close()
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, fillPaint)
        if (strokePx > 0f && Color.alpha(strokeColor) > 0) canvas.drawPath(path, linePaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        linePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        linePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Which arrow the chevron panel shows on its band. */
internal enum class BandGlyph { NONE, HIDE, SHOW }

private val HATCH: Int = Color.argb(238, 12, 6, 9)

/**
 * Core side panel: dark glass body whose inner edge is a chevron carrying a hatched crimson band,
 * the look of the game-space panels this overlay follows. The panel can be any height: the chevron
 * and the band stretch top to bottom, only their horizontal size is fixed.
 *
 * Geometry is written for a panel on the left (inner edge on the right) in dp, with x = 0 at the
 * screen edge, and mirrored for [innerOnRight] false. [refW] is the design width, [topInset] and
 * [bottomInset] pull the chevron back from that width at the top and bottom, [thickness] is the
 * band width and [apexRatio] is where the point sits along the height.
 *
 * [outerExtraPx] widens the body past the design width on the screen-edge side, so the panel can be
 * drawn into a camera cutout while the controls keep their place.
 */
internal class ChevronPanelDrawable(
    private val innerOnRight: Boolean,
    private val refW: Float,
    private val topInset: Float,
    private val bottomInset: Float,
    private val thickness: Float,
    private val apexRatio: Float,
    private val glyph: BandGlyph,
    private val strokePx: Float
) : Drawable() {
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Pal.GLASS
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Pal.GLASS_EDGE
        strokeWidth = strokePx
        strokeJoin = Paint.Join.MITER
    }
    private val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(34, 255, 255, 255)
    }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hatchPaint = Paint().apply {
        style = Paint.Style.FILL
        color = HATCH
    }
    private val bandEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(235, 255, 150, 165)
        strokeWidth = strokePx
        strokeJoin = Paint.Join.MITER
    }
    private val glyphShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(230, 12, 6, 9)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokePx * 4.2f
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokePx * 2f
    }

    private val body = Path()
    private val band = Path()
    private val soft = Path()
    private val arrow = Path()
    private var hatchPeriod = 1f
    private var hatchGap = 1f
    private var bandTopPx = 0f
    private var bandBottomPx = 1f
    private var shaderKey = 0

    // A bright sweep that runs down the band when the mode changes. 0 and 1 mean idle.
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sweepMatrix = Matrix()
    private val sweepShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(225, 255, 238, 242), Color.argb(0, 255, 255, 255)),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP
    )

    var phase: Float = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    /** Extra body width on the screen-edge side, in px. Set once the cutout depth is known. */
    var outerExtraPx: Int = 0
        set(value) {
            if (field == value) return
            field = value
            onBoundsChange(bounds)
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val extra = outerExtraPx.toFloat()
        val unit = ((bounds.width() - extra) / refW).coerceAtLeast(0.01f)
        val top = bounds.top.toFloat()
        val bottom = bounds.bottom.toFloat()
        val apexY = top + bounds.height() * apexRatio
        val outerEdge = if (innerOnRight) bounds.left.toFloat() else bounds.right.toFloat()
        fun px(x: Float): Float =
            if (innerOnRight) bounds.left + extra + x * unit else bounds.right - extra - x * unit

        val topX = refW - topInset
        val bottomX = refW - bottomInset
        val strip = 6f

        body.reset()
        body.moveTo(outerEdge, top)
        body.lineTo(px(topX), top)
        body.lineTo(px(refW), apexY)
        body.lineTo(px(bottomX), bottom)
        body.lineTo(outerEdge, bottom)
        body.close()

        band.reset()
        band.moveTo(px(topX), top)
        band.lineTo(px(refW), apexY)
        band.lineTo(px(bottomX), bottom)
        band.lineTo(px(bottomX - thickness), bottom)
        band.lineTo(px(refW - thickness), apexY)
        band.lineTo(px(topX - thickness), top)
        band.close()

        soft.reset()
        soft.moveTo(px(topX - thickness), top)
        soft.lineTo(px(refW - thickness), apexY)
        soft.lineTo(px(bottomX - thickness), bottom)
        soft.lineTo(px(bottomX - thickness - strip), bottom)
        soft.lineTo(px(refW - thickness - strip), apexY)
        soft.lineTo(px(topX - thickness - strip), top)
        soft.close()

        arrow.reset()
        val cx = refW - thickness / 2f
        val reach = if (glyph == BandGlyph.HIDE) -3f else 3f
        arrow.moveTo(px(cx - reach), apexY - 8f * unit)
        arrow.lineTo(px(cx + reach), apexY)
        arrow.lineTo(px(cx - reach), apexY + 8f * unit)

        bandTopPx = top
        bandBottomPx = bottom
        shaderKey = 0
        hatchPeriod = 9f * unit
        hatchGap = 3.2f * unit
    }

    /** The band and its edges follow the live accent, so a mode change recolours them frame by frame. */
    private fun followAccent() {
        edgePaint.color = Pal.GLASS_EDGE
        bandEdgePaint.color = Accent.lightA(235)
        val key = Accent.main xor (Accent.deep * 31)
        if (key != shaderKey || bandPaint.shader == null) {
            shaderKey = key
            bandPaint.shader = LinearGradient(0f, bandTopPx, 0f, bandBottomPx, Accent.bandTop, Accent.deep, Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        followAccent()
        canvas.drawPath(body, bodyPaint)
        canvas.drawPath(body, edgePaint)
        canvas.drawPath(soft, softPaint)
        canvas.drawPath(band, bandPaint)

        // Dark bars across the band give the hatched look.
        canvas.save()
        canvas.clipPath(band)
        var y = b.top + hatchPeriod * 0.5f
        while (y < b.bottom) {
            canvas.drawRect(b.left.toFloat(), y, b.right.toFloat(), y + hatchGap, hatchPaint)
            y += hatchPeriod
        }
        canvas.restore()

        if (phase > 0f && phase < 1f) {
            val span = b.height() * 0.22f
            val top = b.top - span + (b.height() + span) * phase
            sweepMatrix.reset()
            sweepMatrix.setScale(1f, span)
            sweepMatrix.postTranslate(0f, top)
            sweepShader.setLocalMatrix(sweepMatrix)
            sweepPaint.shader = sweepShader
            canvas.save()
            canvas.clipPath(band)
            canvas.drawRect(b.left.toFloat(), top, b.right.toFloat(), top + span, sweepPaint)
            canvas.restore()
        }

        canvas.drawPath(band, bandEdgePaint)
        if (glyph != BandGlyph.NONE) {
            canvas.drawPath(arrow, glyphShadow)
            canvas.drawPath(arrow, glyphPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        bodyPaint.alpha = alpha
        bandPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bodyPaint.colorFilter = colorFilter
        bandPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The one trigger that opens a collapsed overlay: a thin glowing line in the mode's colour that
 * fades out at both ends. The view around it is a little wider than the line so a finger can hit it.
 * [pulse] (0 to 1) swells the glow, used when the overlay starts and when the mode changes.
 */
internal class TriggerDrawable(private val unit: Float) : Drawable() {
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * unit
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1f * unit
        color = Color.argb(235, 255, 255, 255)
    }
    private val fade = floatArrayOf(0f, 0.22f, 0.78f, 1f)
    private var lineShader: LinearGradient? = null
    private var glowShader: LinearGradient? = null
    private var shaderKey = 0
    private var shaderTop = 0f
    private var shaderBottom = 0f

    var pulse: Float = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val top = b.top + 3f * unit
        val bottom = b.bottom - 3f * unit
        if (bottom <= top) return
        if (accentKey() != shaderKey || top != shaderTop || bottom != shaderBottom) {
            shaderKey = accentKey()
            shaderTop = top
            shaderBottom = bottom
            lineShader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(Accent.a(0), Accent.light, Accent.light, Accent.a(0)), fade, Shader.TileMode.CLAMP
            )
            glowShader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(Accent.a(0), Accent.a(120), Accent.a(120), Accent.a(0)), fade, Shader.TileMode.CLAMP
            )
        }
        glowPaint.shader = glowShader
        glowPaint.strokeWidth = (7f + 7f * pulse) * unit
        canvas.drawLine(cx, top, cx, bottom, glowPaint)
        linePaint.shader = lineShader
        linePaint.strokeWidth = (3f + 1.5f * pulse) * unit
        canvas.drawLine(cx, top, cx, bottom, linePaint)
        val inner = (bottom - top) * 0.2f
        canvas.drawLine(cx, top + inner, cx, bottom - inner, corePaint)
    }

    private fun accentKey(): Int = Accent.main xor (Accent.light * 17)

    override fun setAlpha(alpha: Int) {
        linePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        linePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Draws one 24x24 stroke icon from SVG path data. */
internal class IconView(context: Context, pathData: String, initialTint: Int) : View(context) {
    private val iconPath: Path = runCatching { PathParser.createPathFromPathData(pathData) }.getOrDefault(Path())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = initialTint
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.7f
    }

    var tint: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidate()
        }

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height).toFloat()
        val scale = side / 24f
        canvas.save()
        canvas.translate((width - side) / 2f, (height - side) / 2f)
        canvas.scale(scale, scale)
        canvas.drawPath(iconPath, paint)
        canvas.restore()
    }
}

/** Round icon button used for tools and switches. */
internal class CircleIconButton(
    context: Context,
    iconPath: String,
    private val description: String,
    sizeDp: Int
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val icon = IconView(context, iconPath, Pal.TEXT)

    init {
        isClickable = true
        isFocusable = true
        contentDescription = description
        val iconPx = (sizeDp * 0.5f * density).roundToInt()
        addView(icon, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
        idle()
    }

    fun look(fill: Int, ring: Int, ringDp: Float, tint: Int) {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke((ringDp * density).roundToInt().coerceAtLeast(1), ring)
        }
        icon.tint = tint
    }

    fun idle() {
        look(Color.argb(18, 255, 255, 255), Color.argb(46, 255, 255, 255), 1f, Pal.TEXT)
    }

    fun primary() {
        look(Accent.a(51), Pal.CRIMSON, 1.5f, Color.WHITE)
    }

    fun setOn(on: Boolean) {
        if (on) {
            look(Accent.deepA(170), Pal.CRIMSON_LIGHT, 1.5f, Color.WHITE)
        } else {
            look(Color.argb(204, 22, 12, 16), Color.argb(50, 255, 255, 255), 1f, Pal.CRIMSON_LIGHT)
        }
        contentDescription = description + if (on) ", on" else ", off"
    }
}

/** 66x58 icon-over-label tile with cut corners, used for tools and switches. */
internal class TileButton(
    context: Context,
    iconPath: String,
    private val label: String,
    private val refW: Float = 66f,
    private val refH: Float = 58f,
    private val captionSp: Float = 10.5f
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val icon = IconView(context, iconPath, Pal.CRIMSON_LIGHT)
    private val caption = TextView(context)

    init {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = label
        val iconPx = (20 * density).roundToInt()
        addView(icon, LinearLayout.LayoutParams(iconPx, iconPx))
        caption.text = label
        caption.textSize = captionSp
        caption.includeFontPadding = false
        caption.maxLines = 1
        caption.gravity = Gravity.CENTER
        caption.typeface = Typeface.DEFAULT_BOLD
        caption.setTextColor(Pal.TEXT)
        val captionParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        captionParams.topMargin = (4 * density).roundToInt()
        addView(caption, captionParams)
        look(false)
    }

    private fun look(on: Boolean) {
        val fill = if (on) Accent.deepA(160) else Color.argb(206, 22, 12, 16)
        val edge = if (on) Pal.CRIMSON_LIGHT else Color.argb(64, 255, 255, 255)
        background = PolyDrawable(fill, edge, density, cutPoints(refW, refH, 0f, 8f, 0f, 8f), refW, refH)
        icon.tint = if (on) Color.WHITE else Pal.CRIMSON_LIGHT
        caption.setTextColor(if (on) Color.WHITE else Pal.TEXT)
    }

    fun setActive(on: Boolean) {
        look(on)
        contentDescription = label + if (on) ", on" else ", off"
    }

    /** Highlight for a tool that is available right now (no on/off wording). */
    fun markPrimary() {
        look(true)
    }
}

/** Circular gauge with a value and a label. A null fraction draws the empty track only. */
internal class RingGauge(context: Context, private val label: String) : View(context) {
    var fraction: Float? = null
        set(value) {
            field = value
            invalidate()
        }
    var valueText: String = "\u2014"
        set(value) {
            field = value
            invalidate()
        }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(34, 255, 255, 255)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Pal.CRIMSON
    }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(56, 255, 255, 255)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.CRIMSON_LIGHT
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        arc.color = Pal.CRIMSON
        labelPaint.color = Pal.CRIMSON_LIGHT
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = w / 64f
        val stroke = 5f * unit
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        dots.strokeWidth = unit
        dots.pathEffect = DashPathEffect(floatArrayOf(unit, 4.5f * unit), 0f)
        oval.set(1.5f * unit, 1.5f * unit, w - 1.5f * unit, h - 1.5f * unit)
        canvas.drawArc(oval, 0f, 360f, false, dots)
        oval.set(7f * unit, 7f * unit, w - 7f * unit, h - 7f * unit)
        canvas.drawArc(oval, 0f, 360f, false, track)
        val f = fraction
        if (f != null) canvas.drawArc(oval, -90f, 360f * f.coerceIn(0f, 1f), false, arc)
        valuePaint.textSize = 15f * unit
        labelPaint.textSize = 11f * unit
        labelPaint.letterSpacing = 0.12f
        canvas.drawText(valueText, w / 2f, h * 0.49f, valuePaint)
        canvas.drawText(label, w / 2f, h * 0.70f, labelPaint)
    }
}

/** Skewed segmented bar. A null fraction draws the empty track only. */
internal class SegmentBar(context: Context) : View(context) {
    var fraction: Float? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.TRACK }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.CRIMSON }

    override fun onDraw(canvas: Canvas) {
        fillPaint.color = Pal.CRIMSON
        val h = height.toFloat()
        val pad = 4f * density
        val segment = 6f * density
        val gap = 3f * density
        val usable = width - 2f * pad
        val count = ((usable + gap) / (segment + gap)).toInt()
        val filled = ((fraction ?: 0f).coerceIn(0f, 1f) * count).roundToInt()
        canvas.save()
        canvas.translate(0f, h / 2f)
        canvas.skew(-0.325f, 0f)
        for (i in 0 until count) {
            val left = pad + i * (segment + gap)
            canvas.drawRect(left, -h / 2f, left + segment, h / 2f, if (i < filled) fillPaint else trackPaint)
        }
        canvas.restore()
    }
}

/** What the volume and brightness rows need from a slider, whatever it looks like. */
internal interface LevelControl {
    var level: Float
    var onLevel: ((Float) -> Unit)?
    var onBlockedTouch: (() -> Unit)?
    val dragging: Boolean
    var blocked: Boolean
}

/** Touch slider drawn as a skewed segmented bar with a white thumb. */
internal class LevelSlider(context: Context) : View(context), LevelControl {
    override var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    override var onLevel: ((Float) -> Unit)? = null
    override var onBlockedTouch: (() -> Unit)? = null
    override var dragging: Boolean = false
        private set
    override var blocked: Boolean = false
        set(value) {
            field = value
            alpha = if (value) 0.5f else 1f
        }

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.TRACK }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.CRIMSON }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val thumb = Path()

    override fun onDraw(canvas: Canvas) {
        fillPaint.color = Pal.CRIMSON
        val pad = 6f * density
        val cy = height / 2f
        val barH = 6f * density
        val segment = 6f * density
        val gap = 3f * density
        val usable = width - 2f * pad
        val count = ((usable + gap) / (segment + gap)).toInt()
        val filled = (count * level).roundToInt()
        canvas.save()
        canvas.translate(0f, cy)
        canvas.skew(-0.325f, 0f)
        for (i in 0 until count) {
            val left = pad + i * (segment + gap)
            canvas.drawRect(left, -barH / 2f, left + segment, barH / 2f, if (i < filled) fillPaint else trackPaint)
        }
        canvas.restore()
        val tx = pad + usable * level
        val tw = 12f * density
        val th = 20f * density
        val slant = 3f * density
        thumb.reset()
        thumb.moveTo(tx - tw / 2f + slant, cy - th / 2f)
        thumb.lineTo(tx + tw / 2f, cy - th / 2f)
        thumb.lineTo(tx + tw / 2f - slant, cy + th / 2f)
        thumb.lineTo(tx - tw / 2f, cy + th / 2f)
        thumb.close()
        canvas.drawPath(thumb, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            if (blocked) {
                if (action == MotionEvent.ACTION_DOWN) onBlockedTouch?.invoke()
                return true
            }
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            val pad = 6f * density
            level = ((event.x - pad) / (width - 2f * pad)).coerceIn(0f, 1f)
            onLevel?.invoke(level)
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false
        }
        return true
    }
}

/** Half-circle FPS dial. A null fraction draws the empty track only. */
internal class FpsDial(context: Context) : View(context) {
    var fraction: Float? = null
        set(value) {
            field = value
            invalidate()
        }
    var valueText: String = "\u2014"
        set(value) {
            field = value
            invalidate()
        }

    private val ticks = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(71, 255, 255, 255)
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(31, 255, 255, 255)
    }
    private val progress = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Pal.CRIMSON
    }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.CRIMSON_LIGHT
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val s = width / 240f
        val cx = width / 2f
        val cy = 90f * s
        val r = 76f * s
        ticks.strokeWidth = 2f * s
        ticks.pathEffect = DashPathEffect(floatArrayOf(s, 6f * s), 0f)
        oval.set(cx - 88f * s, cy - 88f * s, cx + 88f * s, cy + 88f * s)
        canvas.drawArc(oval, 180f, 180f, false, ticks)

        val unit = (PI.toFloat() * r) / 120f
        val dash = DashPathEffect(floatArrayOf(1.6f * unit, 0.8f * unit), 0f)
        track.strokeWidth = 8f * s
        track.pathEffect = dash
        progress.strokeWidth = 8f * s
        progress.pathEffect = dash
        oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, 180f, 180f, false, track)
        val f = fraction
        if (f != null) canvas.drawArc(oval, 180f, 180f * f.coerceIn(0f, 1f), false, progress)

        number.textSize = 38f * s
        caption.textSize = 11f * s
        caption.letterSpacing = 0.22f
        canvas.drawText(valueText, cx, cy - 22f * s, number)
        canvas.drawText("FPS", cx, cy - 5f * s, caption)
    }
}


/**
 * Tall vertical slider made of horizontal stripes that taper toward the bottom, the way the game
 * space panels draw them. The slanted side faces the chevron band ([bandOnRight] says which side
 * that is). Same contract as [LevelSlider] so volume and brightness reuse their wiring.
 */
internal class WedgeSlider(context: Context, private val bandOnRight: Boolean) : View(context), LevelControl {
    override var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    override var onLevel: ((Float) -> Unit)? = null
    override var onBlockedTouch: (() -> Unit)? = null
    override var dragging: Boolean = false
        private set
    override var blocked: Boolean = false
        set(value) {
            field = value
            alpha = if (value) 0.5f else 1f
        }

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.TRACK }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.CRIMSON }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bar = RectF()

    private var intro = 1f

    /** Startup animation: the stripes fill up from the bottom to the current level. */
    fun playIntro(delayMs: Long) {
        intro = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = delayMs
            duration = 650L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                intro = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun pad(): Float = 8f * density

    /** Width of the stripe at [frac] along the slider, 0 at the bottom and 1 at the top. */
    private fun stripeWidth(frac: Float): Float = width * (0.34f + 0.66f * frac)

    private fun place(frac: Float, top: Float, bottom: Float): RectF {
        val w = stripeWidth(frac)
        if (bandOnRight) bar.set(0f, top, w, bottom) else bar.set(width - w, top, width.toFloat(), bottom)
        return bar
    }

    override fun onDraw(canvas: Canvas) {
        fillPaint.color = Pal.CRIMSON
        val pad = pad()
        val stripe = 4f * density
        val gap = 3f * density
        val usable = height - 2f * pad
        val count = ((usable + gap) / (stripe + gap)).toInt().coerceAtLeast(2)
        val shown = level * intro
        val filled = (count * shown).roundToInt()
        for (i in 0 until count) {
            val frac = i / (count - 1f)
            val bottom = height - pad - i * (stripe + gap)
            canvas.drawRect(place(frac, bottom - stripe, bottom), if (i < filled) fillPaint else trackPaint)
        }
        val y = height - pad - usable * shown
        val frac = shown
        val w = stripeWidth(frac) + 8f * density
        val thick = 3f * density
        if (bandOnRight) bar.set(-2f * density, y - thick / 2f, w - 2f * density, y + thick / 2f)
        else bar.set(width - w + 2f * density, y - thick / 2f, width + 2f * density, y + thick / 2f)
        canvas.drawRoundRect(bar, thick / 2f, thick / 2f, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            if (blocked) {
                if (action == MotionEvent.ACTION_DOWN) onBlockedTouch?.invoke()
                return true
            }
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            val pad = pad()
            level = (1f - (event.y - pad) / (height - 2f * pad)).coerceIn(0f, 1f)
            onLevel?.invoke(level)
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false
        }
        return true
    }
}

/**
 * Big italic readout with two thin ellipse swooshes behind it, like the CPU frequency in the game
 * space panels. A dash is drawn when there is no real reading.
 */
internal class ReadoutGauge(
    context: Context,
    private val label: String,
    private val unit: String
) : View(context) {
    var valueText: String = "\u2014"
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density

    /** 0 hides the readout, 1 shows it. The swooshes rotate into place while it grows from 0 to 1. */
    var reveal: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    /** Startup animation: the swooshes spin in and the value fades up. */
    fun playIntro(delayMs: Long) {
        reveal = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = delayMs
            duration = 700L
            interpolator = DecelerateInterpolator()
            addUpdateListener { reveal = it.animatedValue as Float }
            start()
        }
    }

    private val swoosh = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Pal.CRIMSON
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.CRIMSON_LIGHT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.CRIMSON_LIGHT
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.18f
    }
    private val oval = RectF()

    init {
        contentDescription = label
    }

    override fun onDraw(canvas: Canvas) {
        swoosh.color = Pal.CRIMSON
        unitPaint.color = Pal.CRIMSON_LIGHT
        labelPaint.color = Pal.CRIMSON_LIGHT
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h * 0.56f

        val r = reveal
        swoosh.strokeWidth = 1.6f * density
        swoosh.color = Pal.CRIMSON
        swoosh.alpha = (170 * r).toInt()
        canvas.save()
        canvas.rotate(-14f - 70f * (1f - r), cx, cy)
        oval.set(cx - w * 0.47f, cy - h * 0.27f, cx + w * 0.47f, cy + h * 0.27f)
        canvas.drawOval(oval, swoosh)
        canvas.restore()
        swoosh.strokeWidth = 1f * density
        swoosh.alpha = (95 * r).toInt()
        canvas.save()
        canvas.rotate(11f + 60f * (1f - r), cx, cy)
        oval.set(cx - w * 0.40f, cy - h * 0.2f, cx + w * 0.40f, cy + h * 0.2f)
        canvas.drawOval(oval, swoosh)
        canvas.restore()

        labelPaint.textSize = 9.5f * density
        labelPaint.alpha = (255 * r).toInt()
        canvas.drawText(label, 4f * density, 12f * density, labelPaint)
        valuePaint.alpha = (255 * r).toInt()
        unitPaint.alpha = (255 * r).toInt()

        valuePaint.textSize = (h * 0.40f).coerceAtMost(w * 0.30f)
        unitPaint.textSize = valuePaint.textSize * 0.38f
        val valueW = valuePaint.measureText(valueText)
        val unitW = unitPaint.measureText(unit)
        val gap = 3f * density
        val total = valueW + gap + unitW
        val x = (cx - total / 2f).coerceAtLeast(2f * density)
        val baseline = cy + valuePaint.textSize * 0.36f
        canvas.drawText(valueText, x, baseline, valuePaint)
        canvas.drawText(unit, x + valueW + gap, baseline, unitPaint)
    }
}

/** Pointed-end chip used for the mode name and for the Do Not Disturb state. */
internal class ModeChip(
    context: Context,
    private val wDp: Float,
    private val hDp: Float
) : TextView(context) {
    private val density = resources.displayMetrics.density

    init {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.DEFAULT_BOLD
        textSize = 9.5f
        letterSpacing = 0.05f
        isClickable = true
        isFocusable = true
        setPadding((10 * density).roundToInt(), 0, (10 * density).roundToInt(), 0)
        look(false)
    }

    fun look(on: Boolean) {
        val tip = hDp / 2f
        background = PolyDrawable(
            if (on) Accent.deepA(120) else Accent.a(46),
            if (on) Pal.CRIMSON_LIGHT else Accent.a(160),
            density,
            floatArrayOf(tip, 0f, wDp - tip, 0f, wDp, tip, wDp - tip, hDp, tip, hDp, 0f, tip),
            wDp,
            hDp
        )
        setTextColor(if (on) Color.WHITE else Accent.pale)
    }

    /** Sets the text and, if it changed while on screen, slides the new text in. */
    fun swapText(value: String) {
        if (text.toString() == value) return
        text = value
        if (!isAttachedToWindow) return
        animate().cancel()
        alpha = 0.15f
        translationY = 6f * density
        animate().alpha(1f).translationY(0f).setStartDelay(0L).setDuration(170L).start()
    }
}

/** Outlined feature card: icon and one line at the top, name below. The chosen one is outlined in crimson. */
internal class FeatureCard(
    context: Context,
    iconPath: String,
    line: String,
    name: String,
    private val wDp: Float,
    private val hDp: Float
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val icon = IconView(context, iconPath, Pal.CRIMSON_LIGHT)
    private val nameView = TextView(context)
    private val lineView = TextView(context)
    private var chosen = false

    init {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        isFocusable = true
        contentDescription = name
        val pad = (7 * density).roundToInt()
        setPadding(pad, (6 * density).roundToInt(), pad, (6 * density).roundToInt())

        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        val iconPx = (20 * density).roundToInt()
        top.addView(icon, LinearLayout.LayoutParams(iconPx, iconPx))
        lineView.text = line
        lineView.textSize = 8.5f
        lineView.includeFontPadding = false
        lineView.maxLines = 2
        lineView.ellipsize = TextUtils.TruncateAt.END
        lineView.setTextColor(Pal.MUTED)
        val lineParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lineParams.marginStart = (5 * density).roundToInt()
        top.addView(lineView, lineParams)
        addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        nameView.text = name
        nameView.textSize = 9.5f
        nameView.includeFontPadding = false
        nameView.maxLines = 1
        nameView.ellipsize = TextUtils.TruncateAt.END
        nameView.typeface = Typeface.DEFAULT_BOLD
        addView(nameView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setChosen(false)
    }

    fun setChosen(on: Boolean) {
        chosen = on
        background = PolyDrawable(
            if (on) Accent.a(70) else Color.argb(190, 22, 12, 16),
            if (on) Pal.CRIMSON_LIGHT else Color.argb(64, 255, 255, 255),
            if (on) 1.5f * density else density,
            cutPoints(wDp, hDp, 0f, 8f, 0f, 8f),
            wDp,
            hDp
        )
        icon.tint = if (on) Color.WHITE else Pal.CRIMSON_LIGHT
        nameView.setTextColor(if (on) Color.WHITE else Pal.TEXT)
        contentDescription = nameView.text.toString() + if (on) ", selected" else ""
    }

    /** A short grow-and-settle when this card has just been chosen. */
    fun pulse() {
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        animate().scaleX(1.08f).scaleY(1.08f).setStartDelay(0L).setDuration(110L).withEndAction {
            animate().scaleX(1f).scaleY(1f).setStartDelay(0L).setDuration(190L).start()
        }.start()
    }
}


/**
 * The Neon Frame layout: the purple visor rim stretched over the screen (the picture holds the rim
 * only, the middle is transparent), with thin holographic dials floating inside it like the
 * display in a helmet: GPU on the left, CPU on the right, memory and battery panels under them and
 * the frame rate in the dome at the bottom. It only draws; the window
 * it sits in lets every touch through to the game. The picture's glow breathes slowly, a band of
 * light sweeps along its neon lines every few seconds (clipped to the picture's own pixels, so it
 * never spills into the see-through middle) and [flare] sends one quick extra sweep when the mode
 * changes. The animation runs only while the view is on screen, at about 30 frames a second.
 *
 * With no picture (it could not be decoded) the outline is drawn from paths instead: a few strokes
 * of different widths, not a blur, which costs nothing and moves nothing.
 */
internal class NeonFrameView(
    context: Context,
    private val art: Bitmap? = null,
    private val animated: Boolean = false
) : View(context) {
    private val density = resources.displayMetrics.density

    var cpu: Float? = null
    var gpu: Float? = null
    var ram: Float? = null
    var battery: Float? = null
    var cpuText: String = "\u2014"
    var gpuText: String = "\u2014"
    var ramText: String = "\u2014"
    var batteryText: String = "\u2014"
    var fpsText: String = "\u2014"
    var frameText: String = ""
    /** A short note under the GPU bar, such as "CLOCK ONLY" when the number is a clock and not a load. */
    var gpuSub: String = ""
    var insetLeft: Int = 0
    var insetRight: Int = 0

    private val frame = Path()
    private val inner = Path()
    private val lowerRail = Path()
    private val sideDetail = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        isSubpixelText = true
    }
    private val box = RectF()
    private val oval = RectF()
    private val panelPath = Path()
    private val lavender = Color.rgb(196, 150, 255)
    private val magenta = Color.rgb(238, 92, 255)
    private val snow = Color.rgb(246, 238, 255)
    private val mist = Color.rgb(212, 176, 255)

    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
    private val source = Rect()
    private val bandMatrix = Matrix()
    private var band: LinearGradient? = null
    private var bandWidth = 0f
    private var loop = 0f
    private var burst = -1f
    private var loopAnimator: ValueAnimator? = null
    private var burstAnimator: ValueAnimator? = null
    private var lastDraw = 0L

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One quick bright sweep along the neon lines, for a mode change. */
    fun flare() {
        if (!animated || art == null) return
        burstAnimator?.cancel()
        burstAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100L
            addUpdateListener {
                burst = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    burst = -1f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animated) return
        loopAnimator?.cancel()
        loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LOOP_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                loop = it.animatedValue as Float
                val now = SystemClock.uptimeMillis()
                if (now - lastDraw >= FRAME_GAP_MS) {
                    lastDraw = now
                    invalidate()
                }
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        loopAnimator?.cancel()
        loopAnimator = null
        burstAnimator?.cancel()
        burstAnimator = null
        super.onDetachedFromWindow()
    }

    /** The picture over the screen's usable width, its glow breathing and a band of light crossing it. */
    private fun drawPicture(canvas: Canvas, picture: Bitmap, l: Float, r: Float, h: Float) {
        source.set(0, 0, picture.width, picture.height)
        box.set(l, 0f, r, h)
        val breath = 0.5f + 0.5f * sin(loop * 2f * PI.toFloat())
        val lift = if (burst >= 0f) (1f - burst) * 0.25f else 0f
        picturePaint.alpha = ((0.82f + 0.18f * breath + lift).coerceAtMost(1f) * 255f).roundToInt()
        val layer = canvas.saveLayer(box, null)
        canvas.drawBitmap(picture, source, box, picturePaint)
        if (animated) {
            // The loop sweeps through the second half of every cycle; a flare is a faster extra one.
            if (loop > SWEEP_FROM) drawBand(canvas, l, r, h, (loop - SWEEP_FROM) / (1f - SWEEP_FROM))
            if (burst >= 0f) drawBand(canvas, l, r, h, burst)
        }
        canvas.restoreToCount(layer)
    }

    /** [t] runs 0 to 1 as the band crosses; it leans a little so it reads as light, not a wipe. */
    private fun drawBand(canvas: Canvas, l: Float, r: Float, h: Float, t: Float) {
        val span = r - l
        val width = span * 0.2f
        if (band == null || bandWidth != width) {
            val edge = Color.argb(0, 150, 235, 255)
            val core = Color.argb(215, 235, 252, 255)
            band = LinearGradient(0f, 0f, width, 0f, intArrayOf(edge, core, edge), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            bandWidth = width
            bandPaint.shader = band
        }
        val lean = h * 0.36f
        val x = l - width - lean + (span + width + 2f * lean) * t
        bandMatrix.reset()
        bandMatrix.setRotate(20f, 0f, 0f)
        bandMatrix.postTranslate(x, 0f)
        band?.setLocalMatrix(bandMatrix)
        canvas.drawRect(box, bandPaint)
    }

    override fun onDraw(canvas: Canvas) {
        val l = insetLeft.toFloat() + 2f * density
        val r = width.toFloat() - insetRight.toFloat() - 2f * density
        val w = r - l
        val h = height.toFloat()
        if (w < 160f * density || h < 120f * density) return

        val picture = art
        if (picture != null) drawPicture(canvas, picture, l, r, h) else drawOutline(canvas, l, w, r, h)

        // Thin holographic readouts floating in the visor, like the heads-up display inside a helmet:
        // a dial for the GPU on the left and one for the CPU on the right, each leaning a little
        // toward the middle like the glass it is drawn on, a small panel under each (memory on the
        // left, battery on the right) and the frame rate in a half dial in the dome. The middle
        // stays clear. Sizes are in design units of h / 720.
        val u = h / 720f
        val spin = loop * 360f
        val dialR = 86f * u
        val dialY = h * 0.41f
        val leftX = l + w * 0.15f
        val rightX = r - w * 0.15f
        drawDial(canvas, leftX, dialY, dialR, u, gpu, "GPU", gpuText, gpuSub, spin, 1)
        drawDial(canvas, rightX, dialY, dialR, u, cpu, "CPU", cpuText, "", spin + 120f, -1)
        val panelY = dialY + dialR + 30f * u
        drawPanel(canvas, leftX + 18f * u, panelY, dialY, u, "RAM", ramText, ram, 1)
        drawPanel(canvas, rightX - 18f * u, panelY, dialY, u, "BATTERY", batteryText, battery, -1)

        // The dome's bump rises to about 82% of the height with the picture; the outline fallback
        // has it a little lower.
        val fpsY = if (art != null) h * 0.80f else h * 0.84f
        drawFpsDial(canvas, l + w * 0.5f, fpsY, 68f * u, u)
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb((alpha * 255f).roundToInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    /** An arc around the current origin. Angles run clockwise from three o'clock, in degrees. */
    private fun arcLine(canvas: Canvas, radius: Float, from: Float, sweep: Float, color: Int, alpha: Float, widthPx: Float) {
        oval.set(-radius, -radius, radius, radius)
        paint.strokeWidth = widthPx
        paint.color = withAlpha(color, alpha)
        paint.pathEffect = null
        canvas.drawArc(oval, from, sweep, false, paint)
    }

    /** The lit part of a dial: a wide faint halo under a narrower one under the bright line. */
    private fun glowArc(canvas: Canvas, radius: Float, from: Float, sweep: Float, widthPx: Float) {
        arcLine(canvas, radius, from, sweep, magenta, 0.10f, widthPx * 3.2f)
        arcLine(canvas, radius, from, sweep, magenta, 0.22f, widthPx * 1.8f)
        arcLine(canvas, radius, from, sweep, magenta, 0.95f, widthPx)
    }

    private fun tickLine(canvas: Canvas, angleDeg: Float, inner: Float, outer: Float, color: Int, alpha: Float, widthPx: Float) {
        val a = Math.toRadians(angleDeg.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        paint.strokeWidth = widthPx
        paint.color = withAlpha(color, alpha)
        paint.pathEffect = null
        canvas.drawLine(c * inner, s * inner, c * outer, s * outer, paint)
    }

    /** Text that shrinks until it fits [maxWidth]. The paint's alignment and colour are set by the caller. */
    private fun fitText(canvas: Canvas, s: String, x: Float, y: Float, size: Float, maxWidth: Float) {
        text.textSize = max(size, 6.5f * density)
        val wide = text.measureText(s)
        if (wide > maxWidth && wide > 0f) text.textSize = max(text.textSize * maxWidth / wide, 5f * density)
        canvas.drawText(s, x, y, text)
    }

    /**
     * One dial: a faint outer ring with a marker circling it, 54 ticks that light up to the value, a
     * thick arc for the value, a thin inner ring with three dashes turning slowly, and the label,
     * the number and a short note in the middle. [fraction] null means there is no reading: the
     * ticks and arc stay dark and the number is a dash. [side] is +1 on the left, -1 on the right.
     */
    private fun drawDial(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, u: Float, fraction: Float?,
        label: String, value: String, sub: String, spin: Float, side: Int
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.skew(0.14f * side, 0f)
        val startAngle = 135f
        val sweepAngle = 270f
        arcLine(canvas, radius + 15f * u, 0f, 360f, lavender, 0.35f, 1.1f * u)
        arcLine(canvas, radius + 15f * u, -spin * 0.6f, 34f, magenta, 0.9f, 3f * u)
        arcLine(canvas, radius + 22f * u, -spin * 0.6f + 180f, 25f, lavender, 0.7f, 1.6f * u)
        val ticks = 54
        for (i in 0..ticks) {
            val lit = fraction != null && i.toFloat() / ticks <= fraction
            val long = i % 9 == 0
            tickLine(
                canvas, startAngle + sweepAngle * i / ticks, radius + u, radius + (if (long) 9f else 5f) * u,
                if (lit) magenta else lavender, if (lit) 0.95f else 0.45f, (if (long) 1.6f else 1f) * u
            )
        }
        arcLine(canvas, radius - 16f * u, startAngle, sweepAngle, lavender, 0.16f, 9f * u)
        if (fraction != null && fraction > 0f) {
            glowArc(canvas, radius - 16f * u, startAngle, sweepAngle * fraction.coerceIn(0f, 1f), 9f * u)
        }
        arcLine(canvas, radius - 34f * u, 0f, 360f, lavender, 0.55f, 1.2f * u)
        for (i in 0 until 3) arcLine(canvas, radius - 42f * u, spin + i * 120f, 46f, lavender, 0.85f, 2.2f * u)
        arcLine(canvas, radius - 50f * u, 0f, 360f, lavender, 0.30f, 0.9f * u)

        text.textAlign = Paint.Align.CENTER
        text.letterSpacing = 0.12f
        text.color = mist
        fitText(canvas, label, 0f, -radius * 0.30f, radius * 0.17f, radius * 0.8f)
        text.letterSpacing = 0f
        text.color = snow
        fitText(canvas, value, 0f, radius * 0.14f, radius * 0.44f, radius * 1.05f)
        if (sub.isNotEmpty()) {
            text.letterSpacing = 0.06f
            text.color = withAlpha(mist, 0.85f)
            fitText(canvas, sub, 0f, radius * 0.42f, radius * 0.13f, radius * 1.05f)
        }
        text.letterSpacing = 0f
        text.color = withAlpha(mist, 0.7f)
        fitText(canvas, "0", -radius * 0.62f, radius * 0.98f, radius * 0.12f, radius * 0.3f)
        fitText(canvas, "100", radius * 0.62f, radius * 0.98f, radius * 0.12f, radius * 0.4f)
        canvas.restore()
    }

    /**
     * A small glass panel with a cut corner hanging from a dial on a thin line: a title on the left,
     * the value on the right and a bar under them. [pivotY] is the dial's centre, so the panel
     * leans exactly as the dial above it does.
     */
    private fun drawPanel(
        canvas: Canvas, cx: Float, top: Float, pivotY: Float, u: Float,
        title: String, value: String, fraction: Float?, side: Int
    ) {
        canvas.save()
        canvas.translate(cx, pivotY)
        canvas.skew(0.14f * side, 0f)
        val y0 = top - pivotY
        val pw = 140f * u
        val ph = 48f * u
        val cut = 10f * u
        val x0 = -pw / 2f
        val x1 = pw / 2f
        val y1 = y0 + ph

        paint.strokeWidth = 1.2f * u
        paint.color = withAlpha(lavender, 0.6f)
        canvas.drawLine(0f, y0 - 10f * u, 0f, y0, paint)
        fill.color = withAlpha(magenta, 0.95f)
        canvas.drawCircle(0f, y0 - 10f * u, 3f * u, fill)

        panelPath.reset()
        panelPath.moveTo(x0 + cut, y0)
        panelPath.lineTo(x1, y0)
        panelPath.lineTo(x1, y1 - cut)
        panelPath.lineTo(x1 - cut, y1)
        panelPath.lineTo(x0, y1)
        panelPath.lineTo(x0, y0 + cut)
        panelPath.close()
        fill.color = Color.argb(97, 70, 24, 120)
        canvas.drawPath(panelPath, fill)
        paint.strokeWidth = 1.4f * u
        paint.color = withAlpha(lavender, 0.85f)
        paint.pathEffect = null
        canvas.drawPath(panelPath, paint)

        text.letterSpacing = 0.08f
        text.textAlign = Paint.Align.LEFT
        text.color = mist
        fitText(canvas, title, x0 + 10f * u, y0 + 17f * u, ph * 0.26f, pw * 0.5f)
        text.letterSpacing = 0f
        text.textAlign = Paint.Align.RIGHT
        text.color = snow
        fitText(canvas, value, x1 - 10f * u, y0 + 17f * u, ph * 0.30f, pw * 0.42f)

        val barY = y1 - 12f * u
        paint.strokeWidth = 3f * u
        paint.color = withAlpha(lavender, 0.28f)
        canvas.drawLine(x0 + 10f * u, barY, x1 - 10f * u, barY, paint)
        if (fraction != null && fraction > 0f) {
            paint.color = withAlpha(magenta, 0.95f)
            canvas.drawLine(x0 + 10f * u, barY, x0 + 10f * u + (pw - 20f * u) * fraction.coerceIn(0f, 1f), barY, paint)
        }
        canvas.restore()
    }

    /** The frame rate: a half dial over the top of the dome, full at 120 frames a second. */
    private fun drawFpsDial(canvas: Canvas, cx: Float, cy: Float, radius: Float, u: Float) {
        val fraction = fpsText.toFloatOrNull()?.let { (it / 120f).coerceIn(0f, 1f) }
        canvas.save()
        canvas.translate(cx, cy)
        val ticks = 36
        for (i in 0..ticks) {
            val lit = fraction != null && i.toFloat() / ticks <= fraction
            val long = i % 6 == 0
            tickLine(
                canvas, 180f + 180f * i / ticks, radius + u, radius + (if (long) 9f else 5f) * u,
                if (lit) magenta else lavender, if (lit) 0.95f else 0.45f, (if (long) 1.6f else 1f) * u
            )
        }
        arcLine(canvas, radius - 12f * u, 180f, 180f, lavender, 0.16f, 7f * u)
        if (fraction != null && fraction > 0f) glowArc(canvas, radius - 12f * u, 180f, 180f * fraction, 7f * u)
        arcLine(canvas, radius - 26f * u, 180f, 180f, lavender, 0.5f, 1f * u)
        text.textAlign = Paint.Align.CENTER
        text.letterSpacing = 0f
        text.color = snow
        fitText(canvas, fpsText, 0f, -radius * 0.18f, radius * 0.52f, radius * 1.0f)
        text.letterSpacing = 0.18f
        text.color = mist
        fitText(canvas, "FPS", 0f, -radius * 0.18f + radius * 0.24f, radius * 0.15f, radius * 0.6f)
        text.letterSpacing = 0f
        canvas.restore()
    }

    /** The fallback outline, drawn from paths when the picture is missing. */
    private fun drawOutline(canvas: Canvas, l: Float, w: Float, r: Float, h: Float) {
        // The frame is intentionally outline-only: the game remains visible through the centre.
        frame.reset()
        frame.moveTo(l, h * 0.205f)
        frame.cubicTo(l + w * 0.10f, h * 0.105f, l + w * 0.31f, h * 0.055f, l + w * 0.49f, h * 0.055f)
        frame.cubicTo(l + w * 0.70f, h * 0.055f, r - w * 0.10f, h * 0.105f, r, h * 0.205f)
        frame.lineTo(l + w * 0.885f, h * 0.755f)
        frame.cubicTo(l + w * 0.855f, h * 0.825f, l + w * 0.765f, h * 0.845f, l + w * 0.675f, h * 0.885f)
        frame.cubicTo(l + w * 0.60f, h * 0.925f, l + w * 0.56f, h * 0.865f, l + w * 0.50f, h * 0.865f)
        frame.cubicTo(l + w * 0.44f, h * 0.865f, l + w * 0.40f, h * 0.925f, l + w * 0.325f, h * 0.885f)
        frame.cubicTo(l + w * 0.235f, h * 0.845f, l + w * 0.145f, h * 0.825f, l + w * 0.115f, h * 0.755f)
        frame.close()

        // Broad, low-opacity violet body edge, followed by restrained magenta keylines.
        stroke(canvas, frame, 27f, Color.argb(18, 190, 35, 255))
        stroke(canvas, frame, 14f, Color.argb(30, 190, 45, 255))
        stroke(canvas, frame, 5.0f, Color.argb(105, 202, 72, 245))
        stroke(canvas, frame, 1.7f, Color.argb(205, 239, 151, 255))

        // Inner angular rail: the pale cyan line visible just inside the purple frame.
        inner.reset()
        inner.moveTo(l + w * 0.085f, h * 0.245f)
        inner.cubicTo(l + w * 0.20f, h * 0.17f, l + w * 0.34f, h * 0.145f, l + w * 0.50f, h * 0.145f)
        inner.cubicTo(l + w * 0.66f, h * 0.145f, l + w * 0.80f, h * 0.17f, r - w * 0.085f, h * 0.245f)
        inner.lineTo(l + w * 0.825f, h * 0.69f)
        inner.cubicTo(l + w * 0.75f, h * 0.765f, l + w * 0.65f, h * 0.79f, l + w * 0.58f, h * 0.82f)
        inner.cubicTo(l + w * 0.54f, h * 0.84f, l + w * 0.53f, h * 0.80f, l + w * 0.50f, h * 0.80f)
        inner.cubicTo(l + w * 0.47f, h * 0.80f, l + w * 0.46f, h * 0.84f, l + w * 0.42f, h * 0.82f)
        inner.cubicTo(l + w * 0.35f, h * 0.79f, l + w * 0.25f, h * 0.765f, l + w * 0.175f, h * 0.69f)
        inner.close()
        stroke(canvas, inner, 7f, Color.argb(22, 0, 190, 255))
        stroke(canvas, inner, 2.2f, Color.argb(155, 0, 202, 255))

        // Lower dome rail and its short cyan centre accents.
        lowerRail.reset()
        lowerRail.moveTo(l + w * 0.31f, h * 0.925f)
        lowerRail.cubicTo(l + w * 0.40f, h * 0.89f, l + w * 0.44f, h * 0.875f, l + w * 0.50f, h * 0.875f)
        lowerRail.cubicTo(l + w * 0.56f, h * 0.875f, l + w * 0.60f, h * 0.89f, l + w * 0.69f, h * 0.925f)
        stroke(canvas, lowerRail, 9f, Color.argb(22, 0, 195, 255))
        stroke(canvas, lowerRail, 2.6f, Color.argb(175, 0, 205, 255))

        // Inner cyan tool rails: short stepped lines to either side of the FPS dome.
        sideDetail.reset()
        sideDetail.moveTo(l + w * 0.285f, h * 0.925f)
        sideDetail.lineTo(l + w * 0.315f, h * 0.925f)
        sideDetail.lineTo(l + w * 0.335f, h * 0.905f)
        sideDetail.lineTo(l + w * 0.405f, h * 0.905f)
        sideDetail.moveTo(r - w * 0.285f, h * 0.925f)
        sideDetail.lineTo(r - w * 0.315f, h * 0.925f)
        sideDetail.lineTo(r - w * 0.335f, h * 0.905f)
        sideDetail.lineTo(r - w * 0.405f, h * 0.905f)
        stroke(canvas, sideDetail, 2.1f, Color.argb(180, 0, 205, 255))

        // Small cyan side plates and short broken circuit marks.
        sideDetail.reset()
        sideDetail.moveTo(l + w * 0.075f, h * 0.59f)
        sideDetail.lineTo(l + w * 0.145f, h * 0.64f)
        sideDetail.lineTo(l + w * 0.165f, h * 0.72f)
        sideDetail.moveTo(r - w * 0.075f, h * 0.59f)
        sideDetail.lineTo(r - w * 0.145f, h * 0.64f)
        sideDetail.lineTo(r - w * 0.165f, h * 0.72f)
        sideDetail.moveTo(l + w * 0.32f, h * 0.095f)
        sideDetail.lineTo(l + w * 0.345f, h * 0.115f)
        sideDetail.moveTo(r - w * 0.32f, h * 0.095f)
        sideDetail.lineTo(r - w * 0.345f, h * 0.115f)
        stroke(canvas, sideDetail, 2f, Color.argb(170, 0, 190, 255))
    }

    private fun stroke(canvas: Canvas, path: Path, widthDp: Float, color: Int) {
        paint.strokeWidth = widthDp * density
        paint.color = color
        paint.pathEffect = null
        canvas.drawPath(path, paint)
    }

    private companion object {
        const val LOOP_MS = 5200L
        const val FRAME_GAP_MS = 32L
        const val SWEEP_FROM = 0.55f
    }
}

/**
 * One of the two Energy Rails: a slim glass bar flush with a screen edge, with a bright conduit
 * along that edge, a readout on top, segments that light from the bottom, and a small arrow that
 * says which way its flyout opens. The whole bar is one touch target.
 */
internal class EnergyRailView(
    context: Context,
    private val title: String,
    private val onRight: Boolean
) : View(context) {
    private val density = resources.displayMetrics.density

    var fraction: Float? = null
        set(value) {
            field = value
            invalidate()
        }
    var value: String = "\u2014"
        set(v) {
            field = v
            invalidate()
        }
    var caption: String = ""
        set(v) {
            field = v
            invalidate()
        }

    /** Whether the flyout beside this rail is open, which flips the arrow. */
    var open: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    private val body = Path()
    private val box = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val d = density
        val cut = 10f * d
        body.reset()
        if (!onRight) {
            body.moveTo(0f, 0f); body.lineTo(w - cut, 0f); body.lineTo(w, cut)
            body.lineTo(w, h - cut); body.lineTo(w - cut, h); body.lineTo(0f, h)
        } else {
            body.moveTo(w, 0f); body.lineTo(cut, 0f); body.lineTo(0f, cut)
            body.lineTo(0f, h - cut); body.lineTo(cut, h); body.lineTo(w, h)
        }
        body.close()
        fill.color = Pal.GLASS
        canvas.drawPath(body, fill)
        line.strokeWidth = d
        line.color = Pal.GLASS_EDGE
        canvas.drawPath(body, line)

        // The conduit along the screen edge.
        val edgeX = if (onRight) w - 2f * d else 2f * d
        line.strokeWidth = 2f * d
        line.color = Accent.a(215)
        canvas.drawLine(edgeX, 6f * d, edgeX, h - 6f * d, line)

        val centre = w / 2f + (if (onRight) -1f else 1f) * d
        text.letterSpacing = 0f
        text.color = Color.WHITE
        text.textSize = 13f * d
        canvas.drawText(value, centre, 24f * d, text)
        text.color = Pal.MUTED
        text.textSize = 7.5f * d
        canvas.drawText(caption, centre, 35f * d, text)

        val count = 16
        val gap = 2f * d
        val top = 46f * d
        val bottom = h - 36f * d
        val segment = ((bottom - top) - gap * (count - 1)) / count
        val segW = w - 22f * d
        val left = centre - segW / 2f
        val filled = ((fraction ?: 0f).coerceIn(0f, 1f) * count).roundToInt()
        for (i in 0 until count) {
            val low = bottom - i * (segment + gap)
            box.set(left, low - segment, left + segW, low)
            fill.color = when {
                i >= filled -> Color.argb(34, 255, 255, 255)
                i == filled - 1 -> Accent.pale
                else -> Accent.a(230)
            }
            canvas.drawRoundRect(box, d, d, fill)
        }

        text.color = Accent.light
        text.textSize = 8.5f * d
        text.letterSpacing = 0.12f
        canvas.drawText(title, centre, h - 20f * d, text)
        text.letterSpacing = 0f

        // An arrow that points where the flyout will go, or back when it is open.
        val towardCentre = !onRight
        val pointsRight = if (open) !towardCentre else towardCentre
        val ay = h - 10f * d
        val sign = if (pointsRight) 1f else -1f
        line.strokeWidth = 1.6f * d
        line.color = Accent.light
        canvas.drawLine(centre - 3f * d * sign, ay - 4f * d, centre + 3f * d * sign, ay, line)
        canvas.drawLine(centre + 3f * d * sign, ay, centre - 3f * d * sign, ay + 4f * d, line)
    }
}

/**
 * The hub of the Orbit layout: a round glass button whose ring shows the CPU load and whose
 * middle shows the frame rate. In the collapsed state it is the whole overlay.
 */
internal class OrbitHubView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density

    var load: Float? = null
        set(value) {
            field = value
            invalidate()
        }
    var fpsText: String = "\u2014"
        set(value) {
            field = value
            invalidate()
        }

    private val oval = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val radius = side / 2f - 2f * density
        fill.color = Pal.GLASS
        canvas.drawCircle(cx, cy, radius, fill)
        ring.strokeWidth = density
        ring.color = Accent.lightA(170)
        canvas.drawCircle(cx, cy, radius, ring)

        val inset = side * 0.11f
        oval.set(cx - radius + inset, cy - radius + inset, cx + radius - inset, cy + radius - inset)
        ring.strokeWidth = side * 0.07f
        ring.color = Color.argb(40, 255, 255, 255)
        canvas.drawArc(oval, 0f, 360f, false, ring)
        val f = load
        if (f != null) {
            ring.color = Accent.main
            canvas.drawArc(oval, -90f, 360f * f.coerceIn(0f, 1f), false, ring)
        }

        text.letterSpacing = 0f
        text.color = Color.WHITE
        text.textSize = side * 0.30f
        canvas.drawText(fpsText, cx, cy + side * 0.08f, text)
        text.color = Accent.light
        text.textSize = side * 0.14f
        text.letterSpacing = 0.15f
        canvas.drawText("FPS", cx, cy + side * 0.27f, text)
        text.letterSpacing = 0f
    }
}
