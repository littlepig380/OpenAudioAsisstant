package com.openaudio.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * 翻页时钟数字面板（Fliqlo 风格）：
 *  - 深色渐变面板 + 中央缝线；数字用 clipBounds 上下对半剪裁
 *  - 翻页动画：上半页（旧数字）绕中缝向前翻落，露出后面的新上半；
 *    下半页（新数字）从中缝向前展开盖住旧下半——经典翻页钟两段式动作
 *  - 仅数字变化时翻页；连续快速变化或未布局完成时直接切换防错乱
 *  - 数字层为自绘文字（DigitLayer）：基线 = 视图中心 + 实测字高/2 的光学居中。
 *    不用 TextView 行盒居中——ColorOS 等替换字体的行盒度量与实际渲染不一致，
 *    行盒居中会把数字压到中缝以下（真机实测偏下 66px ≈ 1/7 面板高）。
 */
class FlipDigitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /**
     * 数字层：自绘单字符。显式基线定位，字体度量只用来测字形真实高度，
     * 行盒（ascent/descent）完全不参与定位，任何字体替换都无法破坏居中。
     */
    private class DigitLayer(ctx: Context) : View(ctx) {

        var text = "0"
            set(v) {
                field = v
                invalidate()
            }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // 最粗字重：sans-serif-black（API 21+ 系统自带）；缺失时回退常规粗体
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                .takeIf { it != Typeface.DEFAULT }
                ?: Typeface.create("sans-serif", Typeface.BOLD)
        }

        /** 数字顶到基线的实测高度（flat-top 数字共用同一字高/基线） */
        private var cap = 0f

        /** 绘制基线：使数字光学中心（基线 - cap/2）落在视图中心 */
        private var baseline = 0f

        /** 设置字号（面板尺寸确定后调用）；用"8"实测全部数字的字高 */
        fun applySize(tsPx: Float) {
            paint.textSize = tsPx
            val r = Rect()
            paint.getTextBounds("8", 0, 1, r)
            cap = -r.top.toFloat()
            if (height > 0) {
                baseline = height / 2f + cap / 2f
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            baseline = h / 2f + cap / 2f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (text.isEmpty()) return
            val tw = paint.measureText(text)
            canvas.drawText(text, (width - tw) / 2f, baseline, paint)
        }
    }

    private val topStatic: DigitLayer
    private val bottomStatic: DigitLayer
    private val leafTop: DigitLayer
    private val leafBottom: DigitLayer
    private val layers: List<DigitLayer>

    /** 文字渐变色（顶/底）；尺寸确定后铺到四层文字 */
    private var gradTop = 0xFFF3F6FA.toInt()
    private var gradBottom = Color.WHITE

    private var digit = "0"
    private var flipping = false
    /** 首次布局前暂存的目标数字：布局完成后从 0 翻到它（入场翻页） */
    private var pendingIntro: String? = null

    init {
        val dp = resources.displayMetrics.density
        // 面板：上亮下暗渐变 + 细描边 + 圆角
        background = GradientDrawable().apply {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(0xFF1B1E26.toInt(), 0xFF0D0F13.toInt())
            cornerRadius = 10 * dp
            setStroke((1 * dp).toInt(), 0xFF2B2E37.toInt())
        }

        fun layer() = DigitLayer(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        topStatic = layer()
        bottomStatic = layer()
        leafTop = layer()
        leafBottom = layer()
        leafTop.visibility = GONE
        leafBottom.visibility = GONE

        // 层序：静态层在下，翻动叶面在上，中缝线最顶
        addView(bottomStatic)
        addView(topStatic)
        addView(leafBottom)
        addView(leafTop)
        addView(View(context).apply {
            // 中缝线：翻页铰链
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, dp.toInt()), Gravity.CENTER_VERTICAL)
            setBackgroundColor(0xFF06070A.toInt())
        })
        layers = listOf(topStatic, bottomStatic, leafTop, leafBottom)
        // 面板初始显示 0：页面打开后从 0 翻到当前时间（入场翻页）
        topStatic.text = "0"
        bottomStatic.text = "0"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val half = h / 2
        topStatic.clipBounds = Rect(0, 0, w, half)
        leafTop.clipBounds = Rect(0, 0, w, half)
        bottomStatic.clipBounds = Rect(0, half, w, h)
        leafBottom.clipBounds = Rect(0, half, w, h)
        // 保持数字的原始宽高比例，并按面板宽度限制字号，避免裁切。
        topStatic.paint.textSize = 100f
        val widestDigit = ('0'..'9').maxOf { topStatic.paint.measureText(it.toString()) }
        val maxWidthSize = w * 0.96f * 100f / widestDigit
        val ts = minOf(h * 1.03f, maxWidthSize)
        layers.forEach { it.applySize(ts) }
        applyGradient()
        // 入场翻页：首布局完成后从 0 翻到暂存的目标数字
        pendingIntro?.let { p ->
            pendingIntro = null
            setDigit(p, true)
        }
    }

    /** 设置文字渐变（顶/底）；尺寸/主题变化时可重复调用 */
    fun setDigitColors(top: Int, bottom: Int) {
        gradTop = top
        gradBottom = bottom
        applyGradient()
    }

    private fun applyGradient() {
        if (height <= 0) return
        val shader = LinearGradient(
            0f, 0f, 0f, height * 0.85f,
            gradTop, gradBottom, Shader.TileMode.CLAMP
        )
        layers.forEach {
            it.paint.shader = shader
            it.invalidate()
        }
    }

    /** 设置数字；未变化不动作，变化时播放翻页动画 */
    fun setDigit(d: String, animate: Boolean) {
        if (d == digit) return
        if (width == 0) {                    // 首次布局前：暂存，等布局后入场翻页
            pendingIntro = d
            return
        }
        val old = digit
        digit = d
        if (!animate || flipping) {          // 翻页中：直接切换防错乱
            topStatic.text = d
            bottomStatic.text = d
            leafTop.visibility = GONE
            leafBottom.visibility = GONE
            flipping = false
            return
        }
        flipping = true

        // ---- 上半页：叶面(旧)向前翻落，露出背后的新上半 ----
        topStatic.text = d            // 藏在叶面后面，随翻落逐渐显现
        bottomStatic.text = old       // 下半暂保持旧
        leafTop.text = old
        leafTop.pivotY = height / 2f
        leafTop.rotationX = 0f
        leafTop.visibility = VISIBLE
        leafTop.animate()
            .rotationX(-90f)          // 顶边朝观察者方向翻落至中缝
            .setDuration(170)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                leafTop.visibility = GONE
                leafTop.rotationX = 0f

                // ---- 下半页：新叶面从中缝向前展开，盖住旧下半 ----
                leafBottom.text = d
                leafBottom.pivotY = height / 2f
                leafBottom.rotationX = -90f   // 从中缝边沿立起
                leafBottom.visibility = VISIBLE
                leafBottom.animate()
                    .rotationX(0f)     // 落平盖住下半
                    .setDuration(200)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        bottomStatic.text = d
                        leafBottom.visibility = GONE
                        leafBottom.rotationX = 0f
                        flipping = false
                    }.start()
            }.start()
    }
}
