package com.openaudio.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.openaudio.assistant.service.AssistantService
import kotlin.math.abs
import kotlin.math.sin

/**
 * 语音律动条：对话按钮「结束对话」状态下替代麦克风图标的动态波浪。
 *  - 五根圆头白条，相位错开的正弦呼吸（基础生命感）
 *  - 聆听中叠加服务共享的实时麦克风 RMS：安静时低空呼吸，说话时条高随音量起舞
 *  - 用法：visibility 控制 + start()/stop() 成对调用
 */
class WaveBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()   // 白色，与主按钮蓝青渐变对比清晰
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    /** 条颜色（默认白色；时钟音箱页设为主题强调色） */
    var barColor: Int = 0xFFFFFFFF.toInt()
        set(v) {
            field = v
            paint.color = v
            invalidate()
        }

    /** 实时音量平滑值（0..1），由 [AssistantService.liveRms] 归一化 + 指数平滑 */
    private var liveLevel = 0f

    /** 动画相位（0..2π 循环） */
    private var phase = 0f
    private var animator: ValueAnimator? = null

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    fun start() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
            duration = 1700
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                tickLiveLevel()
                invalidate()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        liveLevel = 0f
        phase = 0f
        invalidate()
    }

    /** 读取服务共享的麦克风 RMS，归一化后指数平滑（防条高抖动） */
    private fun tickLiveLevel() {
        val rms = AssistantService.liveRms
        val target = if (rms > 0) (rms / 900f).coerceIn(0f, 1f) else 0f
        liveLevel += (target - liveLevel) * 0.2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val slot = w / BAR_COUNT
        val barW = slot * 0.34f
        for (i in 0 until BAR_COUNT) {
            // 相位错开的正弦呼吸：0.30~1.00
            val breathe = 0.30f + 0.70f * abs(sin(phase + i * 0.85f))
            // 安静时低空呼吸，说话时随音量走高
            val level = breathe * (0.25f + 0.75f * liveLevel)
            val barH = h * (0.16f + 0.84f * level)
            val cx = slot * (i + 0.5f)
            rect.set(cx - barW / 2f, (h - barH) / 2f, cx + barW / 2f, (h + barH) / 2f)
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
    }

    companion object {
        private const val BAR_COUNT = 5
    }
}
