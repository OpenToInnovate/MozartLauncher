package dev.opentoinnovate.mozart.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Interactive HSV circular Color Wheel for live accent theme selection.
 */
class ColorWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onColorChanged: ((Int) -> Unit)? = null

    private var hue = 35f
    private var sat = 0.48f
    private var value = 0.89f

    private var centerX = 0f
    private var centerY = 0f
    private var radius = 1f

    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = Color.argb(120, 255, 255, 255)
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbWhiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * resources.displayMetrics.density
        color = Color.WHITE
    }
    private val thumbDarkStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * resources.displayMetrics.density
        color = Color.argb(190, 12, 12, 10)
    }

    private val wheelColors = intArrayOf(
        Color.RED,
        Color.YELLOW,
        Color.GREEN,
        Color.CYAN,
        Color.BLUE,
        Color.MAGENTA,
        Color.RED
    )

    fun setColor(argb: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hue = hsv[0]
        sat = hsv[1]
        value = hsv[2].coerceIn(0.35f, 1.0f)
        invalidate()
    }

    fun setValue(v: Float) {
        value = v.coerceIn(0.35f, 1.0f)
        invalidate()
        onColorChanged?.invoke(getCurrentColor())
    }

    fun getCurrentValue(): Float = value

    fun getCurrentColor(): Int = Color.HSVToColor(floatArrayOf(hue, sat, value))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerX = w * 0.5f
        centerY = h * 0.5f
        val thumbPad = 14f * resources.displayMetrics.density
        radius = (min(w, h) * 0.5f - thumbPad).coerceAtLeast(16f)

        wheelPaint.shader = SweepGradient(centerX, centerY, wheelColors, null)
        satPaint.shader = RadialGradient(
            centerX,
            centerY,
            radius,
            Color.WHITE,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 1f) return

        canvas.drawCircle(centerX, centerY, radius, wheelPaint)
        canvas.drawCircle(centerX, centerY, radius, satPaint)

        val dimAlpha = ((1f - value).coerceIn(0f, 0.70f) * 255f).toInt()
        if (dimAlpha > 0) {
            dimPaint.alpha = dimAlpha
            canvas.drawCircle(centerX, centerY, radius, dimPaint)
        }

        canvas.drawCircle(centerX, centerY, radius, ringPaint)

        val rad = (hue / 180f) * PI
        val dist = sat * radius
        val tx = centerX + (cos(rad) * dist).toFloat()
        val ty = centerY + (sin(rad) * dist).toFloat()
        val thumbR = 11f * resources.displayMetrics.density

        thumbFillPaint.color = getCurrentColor()
        canvas.drawCircle(tx, ty, thumbR, thumbFillPaint)
        canvas.drawCircle(tx, ty, thumbR, thumbDarkStroke)
        canvas.drawCircle(tx, ty, thumbR, thumbWhiteStroke)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromTouch(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun updateFromTouch(x: Float, y: Float) {
        val dx = x - centerX
        val dy = y - centerY
        val dist = hypot(dx, dy)
        var angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (angleDeg < 0f) angleDeg += 360f
        hue = angleDeg.coerceIn(0f, 360f)
        sat = (dist / radius).coerceIn(0f, 1f)
        invalidate()
        onColorChanged?.invoke(getCurrentColor())
    }
}
