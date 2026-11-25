package com.openaudio.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 圆形色彩盘：色相环（角度）× 饱和度（半径），亮度恒定 1.0（亮度由 [ValueSliderView] 单独调）。
 * 点击盘面任意位置取色；setColor() 由 RGB 输入框反向驱动点位。
 */
class ColorWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 点选/取色回调（颜色变化时触发） */
    var onPicked: ((Int) -> Unit)? = null

    private var wheel: Bitmap? = null
    private var curColor = 0xFF5B8CFF.toInt()

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    private val markerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0xFF16171D.toInt()
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0x33FFFFFF
    }

    /** 外部反向设色（RGB 输入驱动点位），不触发回调 */
    fun setColor(color: Int) {
        curColor = color
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) buildWheel(min(w, h))
    }

    /** 生成色盘位图：角度=色相，半径=饱和度，亮度 1.0 */
    private fun buildWheel(size: Int) {
        val r = size / 2f
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val hsv = floatArrayOf(0f, 0f, 1f)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = x - r
                val dy = y - r
                val d = kotlin.math.sqrt(dx * dx + dy * dy) / r
                if (d > 1f) continue
                var hue = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                if (hue < 0) hue += 360f
                hsv[0] = hue
                hsv[1] = d.coerceIn(0f, 1f)
                bmp.setPixel(x, y, Color.HSVToColor(hsv))
            }
        }
        wheel = bmp
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f
        wheel?.let { canvas.drawBitmap(it, cx - r, cy - r, bmpPaint) }
        canvas.drawCircle(cx, cy, r - 2f, rimPaint)

        // 当前颜色点位
        val hsv = floatArrayOf(0f, 0f, 1f)
        Color.colorToHSV(curColor, hsv)
        val ang = Math.toRadians(hsv[0].toDouble())
        val d = hsv[1] * (r - 6f)
        val mx = (cx + d * cos(ang)).toFloat()
        val my = (cy + d * sin(ang)).toFloat()
        canvas.drawCircle(mx, my, 11f, markerStroke)
        canvas.drawCircle(mx, my, 9f, markerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN ||
            event.action == MotionEvent.ACTION_MOVE ||
            event.action == MotionEvent.ACTION_UP
        ) {
            val r = min(width, height) / 2f
            val cx = width / 2f
            val cy = height / 2f
            val dx = event.x - cx
            val dy = event.y - cy
            val d = kotlin.math.sqrt(dx * dx + dy * dy) / r
            if (d > 1.15f) return true
            var hue = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            if (hue < 0) hue += 360f
            val hsv = floatArrayOf(hue, d.coerceIn(0f, 1f), 1f)
            val color = Color.HSVToColor(hsv)
            curColor = color
            invalidate()
            onPicked?.invoke(color)
            return true
        }
        return super.onTouchEvent(event)
    }
}

/**
 * 亮度条：黑 → 当前色相/饱和度满亮（HSV 的 V 维度）。
 */
class ValueSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onPicked: ((Int) -> Unit)? = null

    /** 当前色相/饱和度（V 由本条控制） */
    private val hs = floatArrayOf(0f, 0f)
    private var value = 1f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0xFFFFFFFF.toInt()
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x33FFFFFF
    }

    /** 外部反向设色（色盘/RGB 输入驱动），不触发回调 */
    fun setColor(color: Int) {
        val hsv = floatArrayOf(0f, 0f, 0f)
        Color.colorToHSV(color, hsv)
        hs[0] = hsv[0]
        hs[1] = hsv[1]
        value = hsv[2]
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cy = h / 2f
        // 黑 → 满亮 渐变粗线条
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = h - 8f
            strokeCap = Paint.Cap.ROUND
        }
        var x = 0f
        val step = 8f
        while (x < w) {
            val v = (x / w).coerceIn(0f, 1f)
            barPaint.color = Color.HSVToColor(floatArrayOf(hs[0], hs[1], v))
            canvas.drawLine(x, cy, min(x + step, w), cy, barPaint)
            x += step
        }
        // 位置标记（白色描边圆点）
        val mx = value * w
        canvas.drawCircle(mx, cy, (h / 2f - 2f), markerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN ||
            event.action == MotionEvent.ACTION_MOVE ||
            event.action == MotionEvent.ACTION_UP
        ) {
            value = (event.x / width).coerceIn(0f, 1f)
            val color = Color.HSVToColor(floatArrayOf(hs[0], hs[1], value))
            invalidate()
            onPicked?.invoke(color)
            return true
        }
        return super.onTouchEvent(event)
    }
}
