package com.openaudio.assistant

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.VelocityTracker
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min

/** 在日历网格下绘制月份水印，同时将水平滑动转换为翻月。 */
class CalendarMonthView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {
    var onMonthChange: ((Int) -> Boolean)? = null
    private var month = 1
    private var year = 0
    private var downX = 0f
    private var downY = 0f
    private var horizontal = false
    private var dragOffset = 0f
    private var outgoingOffset = 0f
    private var incomingOffset = 0f
    private var outgoing: Bitmap? = null
    private var animator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(54, 146, 169, 217)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
    }

    fun setMonth(year: Int, month: Int) {
        this.year = year
        this.month = month
        contentDescription = "${year}年${month}月日历，左右滑动切换月份"
        invalidate()
    }

    private fun drawPage(canvas: Canvas) {
        val label = "${month}月"
        val monthSize = min(width * 0.32f, height * 0.40f)
        val yearSize = min(monthSize * 0.45f, width * 0.15f)
        ink.textSize = monthSize
        val monthAscent = ink.ascent()
        val monthHeight = ink.descent() - monthAscent
        ink.textSize = yearSize
        val yearAscent = ink.ascent()
        val yearHeight = ink.descent() - yearAscent
        val gap = yearSize * 0.12f
        val top = (height - monthHeight - gap - yearHeight) / 2f
        ink.textSize = monthSize
        canvas.drawText(label, width / 2f, top - monthAscent, ink)
        ink.textSize = yearSize
        ink.alpha = 75
        canvas.drawText(year.toString(), width / 2f, top + monthHeight + gap - yearAscent, ink)
        ink.alpha = 54
        super.dispatchDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val old = outgoing
        if (old != null) {
            canvas.drawBitmap(old, outgoingOffset, 0f, null)
            canvas.save()
            canvas.translate(incomingOffset, 0f)
            drawPage(canvas)
            canvas.restore()
        } else {
            canvas.save()
            canvas.translate(dragOffset, 0f)
            drawPage(canvas)
            canvas.restore()
        }
    }

    private fun animateBack() {
        val start = dragOffset
        animator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { dragOffset = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun turnPage(delta: Int) {
        if (width <= 0 || height <= 0 || outgoing != null) return
        // 保存当前页面，更新网格后两页并行滑动，避免切月时瞬间跳变。
        val previous = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawPage(Canvas(previous))
        if (onMonthChange?.invoke(delta) != true) {
            previous.recycle()
            animateBack()
            return
        }
        outgoing = previous
        val direction = if (delta > 0) -1f else 1f
        val from = dragOffset.coerceIn(-width * 0.8f, width * 0.8f)
        dragOffset = 0f
        outgoingOffset = from
        incomingOffset = from - direction * width
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val fraction = it.animatedValue as Float
                outgoingOffset = from + (direction * width - from) * fraction
                incomingOffset = outgoingOffset - direction * width
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    outgoing?.recycle()
                    outgoing = null
                    incomingOffset = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (outgoing != null) return true
                animator?.cancel()
                downX = event.x
                downY = event.y
                horizontal = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                    horizontal = true
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (outgoing != null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                dragOffset = 0f
                downX = event.x
                downY = event.y
                horizontal = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                if (abs(dx) > touchSlop && abs(dx) > abs(event.y - downY) * 1.2f) {
                    horizontal = true
                    parent.requestDisallowInterceptTouchEvent(true)
                    dragOffset = (dx * 0.85f).coerceIn(-width * 0.8f, width * 0.8f)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val dx = event.x - downX
                val speed = velocityTracker?.xVelocity ?: 0f
                val threshold = maxOf(touchSlop * 2f, width * 0.12f)
                if (horizontal && (abs(dx) >= threshold ||
                            (abs(dx) > touchSlop * 2 && abs(speed) > 600 * resources.displayMetrics.density))) {
                    turnPage(if (dx < 0) 1 else -1)
                } else if (horizontal) animateBack() else performClick()
                velocityTracker?.recycle()
                velocityTracker = null
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                horizontal = false
                velocityTracker?.recycle()
                velocityTracker = null
                if (outgoing == null) animateBack()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> turnPage(1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> turnPage(-1)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        outgoing?.recycle()
        outgoing = null
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}
