package com.openaudio.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * 矢量气象小图标（自绘，任意分辨率清晰）：
 *  - 按和风天气代码/文字映射 12 种形态：晴、多云、阴、阵雨、小雨、中雨、大雨、
 *    雷阵雨、雨夹雪、小雪、大雪、雾
 *  - 太阳用暖金色，云/雨/雪/雷用浅灰蓝，随暗色底面优化对比
 *  - 用法：setWeather(code, text) → invalidate
 */
class WeatherIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 图标形态 */
    enum class Kind { SUN, MOON, SUN_CLOUD, MOON_CLOUD, CLOUD, SHOWER, RAIN_L, RAIN_M, RAIN_H, THUNDER, SLEET, SNOW_L, SNOW_H, FOG }

    private var kind = Kind.SUN

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        strokeCap = Paint.Cap.ROUND
    }

    /** 按和风天气代码（icon字段）映射形态 */
    fun setWeather(code: String, text: String) {
        val qweather = code.toIntOrNull()
        kind = when (qweather) {
            100 -> Kind.SUN
            150 -> Kind.MOON
            in 101..103 -> Kind.SUN_CLOUD
            in 151..153 -> Kind.MOON_CLOUD
            104 -> Kind.CLOUD
            in 300..399 -> when (qweather) {
                in 302..304, 392 -> Kind.THUNDER
                300, 301, 350, 351 -> Kind.SHOWER
                in 310..318, 399 -> Kind.RAIN_H
                else -> Kind.RAIN_M
            }
            in 400..499 -> if (qweather in 404..407) Kind.SLEET else Kind.SNOW_L
            in 500..599 -> Kind.FOG
            else -> null
        } ?: if (text.contains("雾") || text.contains("霾")) Kind.FOG else mapOf(
            "0" to Kind.SUN, "1" to Kind.SUN, "2" to Kind.SUN, "3" to Kind.SUN,
            "4" to Kind.SUN_CLOUD, "5" to Kind.SUN_CLOUD, "6" to Kind.CLOUD,
            "7" to Kind.CLOUD, "8" to Kind.CLOUD, "9" to Kind.CLOUD,
            "10" to Kind.SUN, "11" to Kind.CLOUD, "12" to Kind.SHOWER,
            "13" to Kind.RAIN_L, "14" to Kind.RAIN_M, "15" to Kind.RAIN_M, "16" to Kind.RAIN_M,
            "17" to Kind.RAIN_H, "18" to Kind.RAIN_H,
            "19" to Kind.RAIN_H, "20" to Kind.SLEET, "21" to Kind.RAIN_H, "22" to Kind.RAIN_H,
            "23" to Kind.RAIN_H, "24" to Kind.SLEET, "25" to Kind.RAIN_H,
            "30" to Kind.THUNDER, "31" to Kind.THUNDER, "32" to Kind.SUN,
            "33" to Kind.SHOWER, "34" to Kind.SHOWER, "35" to Kind.SLEET,
            "36" to Kind.SLEET, "37" to Kind.THUNDER, "38" to Kind.SHOWER, "39" to Kind.RAIN_M,
            "40" to Kind.SLEET, "51" to Kind.SNOW_L, "52" to Kind.SNOW_L, "53" to Kind.SNOW_L,
            "54" to Kind.SNOW_H, "55" to Kind.SNOW_H, "56" to Kind.SNOW_H, "57" to Kind.SNOW_L,
            "58" to Kind.SNOW_H, "99" to Kind.CLOUD
        )[code] ?: mapByText(text)
        invalidate()
    }

    /** 代码缺失时按文字兜底 */
    private fun mapByText(t: String): Kind = when {
        t.contains("雷") -> Kind.THUNDER
        t.contains("雨夹雪") || t.contains("雨雪") -> Kind.SLEET
        t.contains("雪") -> if (t.contains("大")) Kind.SNOW_H else Kind.SNOW_L
        t.contains("暴雨") || t.contains("大雨") -> Kind.RAIN_H
        t.contains("雨") -> if (t.contains("阵雨")) Kind.SHOWER else Kind.RAIN_M
        t.contains("雾") || t.contains("霾") -> Kind.FOG
        t.contains("阴") -> Kind.CLOUD
        t.contains("云") -> Kind.SUN_CLOUD
        else -> Kind.SUN
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width / 2f
        val h = height / 2f
        val s = kotlin.math.min(width, height).toFloat() * 0.90f
        when (kind) {
            Kind.SUN -> drawSun(canvas, w, h, s)
            Kind.MOON -> drawMoon(canvas, w, h, s)
            Kind.SUN_CLOUD -> { drawSun(canvas, w - s * 0.17f, h - s * 0.13f, s * 0.60f); drawCloud(canvas, w + s * 0.10f, h + s * 0.09f, s, 0.72f) }
            Kind.MOON_CLOUD -> { drawMoon(canvas, w - s * 0.16f, h - s * 0.13f, s * 0.68f); drawCloud(canvas, w + s * 0.10f, h + s * 0.09f, s, 0.72f) }
            Kind.CLOUD -> drawCloud(canvas, w, h, s, 1f)
            Kind.SHOWER -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawDrops(canvas, w, h, s, 2) }
            Kind.RAIN_L -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawDrops(canvas, w, h, s, 2) }
            Kind.RAIN_M -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawDrops(canvas, w, h, s, 3) }
            Kind.RAIN_H -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawDrops(canvas, w, h, s, 4) }
            Kind.THUNDER -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawBolt(canvas, w, h, s) }
            Kind.SLEET -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawDrops(canvas, w, h, s, 2); drawFlakes(canvas, w, h, s, 2) }
            Kind.SNOW_L -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawFlakes(canvas, w, h, s, 2) }
            Kind.SNOW_H -> { drawCloud(canvas, w, h - s * 0.16f, s, 0.82f); drawFlakes(canvas, w, h, s, 4) }
            Kind.FOG -> drawFog(canvas, w, h, s)
        }
    }

    private fun drawMoon(c: Canvas, cx: Float, cy: Float, s: Float) {
        val path = Path().apply {
            moveTo(cx + s * 0.18f, cy - s * 0.32f)
            cubicTo(cx - s * 0.35f, cy - s * 0.28f, cx - s * 0.37f, cy + s * 0.34f, cx + s * 0.12f, cy + s * 0.34f)
            cubicTo(cx + s * 0.30f, cy + s * 0.32f, cx + s * 0.37f, cy + s * 0.20f, cx + s * 0.39f, cy + s * 0.10f)
            cubicTo(cx + s * 0.04f, cy + s * 0.18f, cx - s * 0.01f, cy - s * 0.10f, cx + s * 0.18f, cy - s * 0.32f)
            close()
        }
        paint.color = 0xFFFFD775.toInt()
        c.drawPath(path, paint)
    }

    /** 太阳：暖金圆 + 径向光晕 */
    private fun drawSun(c: Canvas, cx: Float, cy: Float, s: Float) {
        val r = s * 0.26f
        // 光晕
        paint.shader = RadialGradient(
            cx, cy, r * 2.1f,
            0x33FFC94D.toInt(), 0x00FFC94D.toInt(), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r * 2.1f, paint)
        paint.shader = null
        // 日轮
        paint.color = 0xFFFFC94D.toInt()
        c.drawCircle(cx, cy, r, paint)
        // 日辉短线
        paint.color = 0xFFFFC94D.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.045f
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val x0 = cx + (r + s * 0.10f) * cos(a).toFloat()
            val y0 = cy + (r + s * 0.10f) * sin(a).toFloat()
            val x1 = cx + (r + s * 0.22f) * cos(a).toFloat()
            val y1 = cy + (r + s * 0.22f) * sin(a).toFloat()
            c.drawLine(x0, y0, x1, y1, paint)
        }
        paint.style = Paint.Style.FILL
    }

    /** 云：三圆叠底 + 顶圆，浅灰蓝 */
    private fun drawCloud(c: Canvas, cx: Float, cy: Float, s: Float, scale: Float) {
        val color = 0xFFAEB9C6.toInt()
        paint.color = color
        val ss = s * scale
        val w = ss * 0.84f
        val hh = ss * 0.56f
        val x = cx - w / 2
        val y = cy - hh / 2
        c.drawCircle(x + w * 0.30f, y + hh * 0.55f, hh * 0.45f, paint)
        c.drawCircle(x + w * 0.50f, y + hh * 0.42f, hh * 0.55f, paint)
        c.drawCircle(x + w * 0.70f, y + hh * 0.55f, hh * 0.45f, paint)
        val rect = android.graphics.RectF(x + w * 0.26f, y + hh * 0.55f, x + w * 0.74f, y + hh)
        c.drawRoundRect(rect, hh * 0.2f, hh * 0.2f, paint)
    }

    /** 雨滴：斜短线 */
    private fun drawDrops(c: Canvas, cx: Float, cy: Float, s: Float, n: Int) {
        paint.color = 0xFF6FA8FF.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.055f
        paint.strokeCap = Paint.Cap.ROUND
        val span = s * 0.60f
        val x0 = cx - span / 2
        for (i in 0 until n) {
            val x = x0 + span * i / (n - 1).coerceAtLeast(1)
            c.drawLine(x - s * 0.02f, cy + s * 0.28f, x - s * 0.10f, cy + s * 0.44f, paint)
        }
        paint.style = Paint.Style.FILL
    }

    /** 雪花：小圆点 */
    private fun drawFlakes(c: Canvas, cx: Float, cy: Float, s: Float, n: Int) {
        paint.color = 0xFFE8F1FF.toInt()
        val span = s * 0.60f
        val x0 = cx - span / 2
        for (i in 0 until n) {
            val x = x0 + span * i / (n - 1).coerceAtLeast(1)
            c.drawCircle(x, cy + s * 0.34f, s * 0.045f, paint)
        }
    }

    /** 闪电：折线多边形，暖黄 */
    private fun drawBolt(c: Canvas, cx: Float, cy: Float, s: Float) {
        paint.color = 0xFFFFD34D.toInt()
        val p = Path()
        p.moveTo(cx - s * 0.02f, cy + s * 0.22f)
        p.lineTo(cx + s * 0.14f, cy + s * 0.22f)
        p.lineTo(cx + s * 0.04f, cy + s * 0.36f)
        p.lineTo(cx + s * 0.18f, cy + s * 0.36f)
        p.lineTo(cx - s * 0.04f, cy + s * 0.49f)
        p.lineTo(cx + s * 0.02f, cy + s * 0.44f)
        p.lineTo(cx - s * 0.10f, cy + s * 0.44f)
        p.lineTo(cx + s * 0.02f, cy + s * 0.30f)
        p.close()
        c.drawPath(p, paint)
    }

    /** 雾：三条横圆头线 */
    private fun drawFog(c: Canvas, cx: Float, cy: Float, s: Float) {
        paint.color = 0xFFB8C2CE.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.075f
        paint.strokeCap = Paint.Cap.ROUND
        val w = s * 0.66f
        for (i in 0 until 3) {
            val y = cy - s * 0.12f + s * 0.15f * i
            c.drawLine(cx - w / 2, y, cx + w / 2, y, paint)
        }
        paint.style = Paint.Style.FILL
    }
}
