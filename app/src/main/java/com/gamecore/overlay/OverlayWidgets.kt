package com.gamecore.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.roundToInt

/** GameCore palette: crimson accent on deep black glass. */
internal object Pal {
    val CRIMSON: Int = Color.rgb(255, 77, 99)
    val CRIMSON_LIGHT: Int = Color.rgb(255, 107, 125)
    val CRIMSON_DEEP: Int = Color.rgb(217, 25, 59)
    val TEXT: Int = Color.rgb(244, 238, 240)
    val MUTED: Int = Color.rgb(185, 174, 178)
    val GLASS: Int = Color.argb(238, 14, 7, 10)
    val GLASS_EDGE: Int = Color.argb(170, 255, 107, 125)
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
    const val PULSE = "M3 12h4l2-6 4 12 2-6h6"
    const val GRID = "M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z"
    const val BOLT = "M13 2L4 14h7l-1 8 9-12h-7z"
    const val LEVELS = "M4 7h10 M18 7h2 M4 17h2 M10 17h10 M14 4v6 M6 14v6"
    const val SWITCH = "M4 8h13 M14 5l3 3-3 3 M20 16H7 M10 13l-3 3 3 3"
    const val CLOSE = "M6 6l12 12 M18 6L6 18"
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

private val BAND_TOP: Int = Color.rgb(255, 138, 156)
private val BAND_BOTTOM: Int = Color.rgb(222, 24, 62)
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

        bandPaint.shader = LinearGradient(0f, top, 0f, bottom, BAND_TOP, BAND_BOTTOM, Shader.TileMode.CLAMP)
        hatchPeriod = 9f * unit
        hatchGap = 3.2f * unit
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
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
 * The one slim trigger that opens a collapsed overlay: a hatched crimson pill with a chevron that
 * points toward the middle of the screen ([pointsRight] is updated after it is dragged across).
 */
internal class TriggerDrawable(private val unit: Float) : Drawable() {
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Pal.GLASS
    }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hatchPaint = Paint().apply {
        style = Paint.Style.FILL
        color = HATCH
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(235, 255, 150, 165)
        strokeWidth = unit
        strokeJoin = Paint.Join.MITER
    }
    private val glyphShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(230, 12, 6, 9)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = unit * 4.2f
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = unit * 2f
    }
    private val shape = Path()
    private val arrow = Path()

    var pointsRight: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            onBoundsChange(bounds)
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val half = unit / 2f
        val l = bounds.left + half
        val t = bounds.top + half
        val r = bounds.right - half
        val b = bounds.bottom - half
        val cut = 6f * unit
        shape.reset()
        shape.moveTo(l + cut, t)
        shape.lineTo(r - cut, t)
        shape.lineTo(r, t + cut)
        shape.lineTo(r, b - cut)
        shape.lineTo(r - cut, b)
        shape.lineTo(l + cut, b)
        shape.lineTo(l, b - cut)
        shape.lineTo(l, t + cut)
        shape.close()

        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val reach = 3f * unit * (if (pointsRight) 1f else -1f)
        arrow.reset()
        arrow.moveTo(cx - reach, cy - 8f * unit)
        arrow.lineTo(cx + reach, cy)
        arrow.lineTo(cx - reach, cy + 8f * unit)

        bandPaint.shader = LinearGradient(
            0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), BAND_TOP, BAND_BOTTOM, Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawPath(shape, bodyPaint)
        canvas.save()
        canvas.clipPath(shape)
        canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), bandPaint)
        val period = 9f * unit
        var y = b.top + period * 0.5f
        while (y < b.bottom) {
            canvas.drawRect(b.left.toFloat(), y, b.right.toFloat(), y + 3.2f * unit, hatchPaint)
            y += period
        }
        canvas.restore()
        canvas.drawPath(shape, outlinePaint)
        canvas.drawPath(arrow, glyphShadow)
        canvas.drawPath(arrow, glyphPaint)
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
        look(Color.argb(51, 255, 50, 80), Pal.CRIMSON, 1.5f, Color.WHITE)
    }

    fun setOn(on: Boolean) {
        if (on) {
            look(Color.argb(170, 200, 20, 50), Pal.CRIMSON_LIGHT, 1.5f, Color.WHITE)
        } else {
            look(Color.argb(204, 22, 12, 16), Color.argb(50, 255, 255, 255), 1f, Pal.CRIMSON_LIGHT)
        }
        contentDescription = description + if (on) ", on" else ", off"
    }
}

/** 66x58 icon-over-label tile with cut corners, used for tools and switches. */
internal class TileButton(context: Context, iconPath: String, private val label: String) : LinearLayout(context) {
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
        caption.textSize = 10.5f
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
        val fill = if (on) Color.argb(160, 190, 20, 50) else Color.argb(206, 22, 12, 16)
        val edge = if (on) Pal.CRIMSON_LIGHT else Color.argb(64, 255, 255, 255)
        background = PolyDrawable(fill, edge, density, cutPoints(66f, 58f, 0f, 8f, 0f, 8f), 66f, 58f)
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

/** Touch slider drawn as a skewed segmented bar with a white thumb. */
internal class LevelSlider(context: Context) : View(context) {
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    var onLevel: ((Float) -> Unit)? = null
    var onBlockedTouch: (() -> Unit)? = null
    var dragging: Boolean = false
        private set
    var blocked: Boolean = false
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
