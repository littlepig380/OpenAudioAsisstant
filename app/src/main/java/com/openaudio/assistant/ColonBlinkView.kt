package com.openaudio.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * 翻页时钟中间的冒号圆点：两个圆点按秒闪动（替代秒数小字，秒的视觉表达）。
 * 每秒在「亮 / 暗」间渐变切换一次（300ms 淡入淡出），1Hz 闪动节奏；
 * 驱动方在每个时钟心跳里把当前秒传给 [tick]，秒不变则不动作。
 */
class ColonBlinkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF3F6FA.toInt()
    }
    private var lastSec = -1

    /** 圆点颜色与翻页数字渐变联动（由 ClockActivity 在主题变化时铺色） */
    fun setColor(c: Int) {
        if (paint.color == c) return
        paint.color = c
        invalidate()
    }

    /** 时钟心跳驱动：秒变化时在亮/暗间切换（偶数秒亮、奇数秒暗） */
    fun tick(sec: Int) {
        if (sec == lastSec) return
        lastSec = sec
        val on = sec % 2 == 0
        animate().alpha(if (on) 1f else 0.12f)
            .setDuration(300)
            .start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = height / 20f       // 竖屏 100dp → 5dp；横屏 120dp → 6dp（随面板同比例放大）
        val gap = height / 10f     // 上下两点与中心的间距
        canvas.drawCircle(cx, cy - gap, r, paint)
        canvas.drawCircle(cx, cy + gap, r, paint)
    }
}
