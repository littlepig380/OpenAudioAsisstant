package com.openaudio.assistant

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.openaudio.assistant.core.ClockWeather

/** 紧凑的实况行和可横向滚动的逐日预报，两种方向使用相同的信息布局。 */
object WeatherCardRenderer {
    fun render(activity: ClockActivity, container: LinearLayout, info: ClockWeather.Info) {
        val density = activity.resources.displayMetrics.density
        fun dp(n: Int) = (n * density + 0.5f).toInt()
        val primary = ContextCompat.getColor(activity, R.color.text_primary)
        val secondary = ContextCompat.getColor(activity, R.color.text_secondary)
        val accent = ThemeEngine.accent()
        val landscape = activity.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val currentTextSize = if (landscape) 28f else 25f
        val current = info.nowText.trim().split(Regex("\\s+"), limit = 2)
        val description = current.firstOrNull().orEmpty().ifBlank { "天气暂无数据" }
        val temp = current.getOrNull(1)?.takeIf { it.isNotBlank() && it != "--" }
        val oldScroll = (0 until container.childCount)
            .mapNotNull { container.getChildAt(it) as? HorizontalScrollView }
            .map { it.scrollX }
        container.removeAllViews()
        container.orientation = LinearLayout.VERTICAL

        val now = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        fun gap(size: Int) = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), 1)
        }
        fun label(value: String, size: Float, color: Int = primary, bold: Boolean = false) = TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setSingleLine(true)
        }
        now.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(5) }
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(accent)
            }
        })
        now.addView(label(info.city.ifBlank { "未知地点" }, currentTextSize, primary, true))
        now.addView(gap(8))
        now.addView(WeatherIconView(activity).apply {
            val size = dp(if (landscape) 52 else 38)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(4) }
            setWeather(info.nowIcon, description)
        })
        now.addView(label(description, currentTextSize, primary, true))
        now.addView(gap(8))
        now.addView(label(temp?.let { "${it.removeSuffix("°")}°" } ?: "--°", currentTextSize, primary, true))
        now.addView(gap(10))
        fun metric(title: String, value: String, color: Int) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(label(title, if (landscape) 12f else 11f, secondary).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })
            addView(label(value, if (landscape) 16f else 14f, color, true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            })
        }
        val humidity = info.humidity.takeIf { it.isNotBlank() && it != "--" }
            ?.let { "${it.removeSuffix("%").removeSuffix("％")}%" } ?: "--"
        now.addView(metric("湿度", humidity, primary))
        now.addView(gap(10))
        val air = info.air
        now.addView(metric("空气", air?.category ?: "--", if (air == null) secondary else accent))
        now.addView(gap(10))
        now.addView(metric(air?.standard ?: "AQI", air?.index?.toString() ?: "--",
            if (air == null) secondary else accent))
        val currentScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(12))
            contentDescription = "当前天气，左右滑动查看完整信息"
            addView(now)
        }
        container.addView(currentScroll)
        container.addView(View(activity).apply {
            setBackgroundColor(0x22FFFFFF)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(4); bottomMargin = dp(5)
            }
        })
        val days = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val columns = mutableListOf<LinearLayout>()
        info.days.forEach { day ->
            val column = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(dp(68), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            column.addView(TextView(activity).apply {
                text = day.dateLabel
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (day.dateLabel == "今天") accent else secondary)
                includeFontPadding = false
            })
            column.addView(WeatherIconView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(27), dp(27)).apply { topMargin = dp(2); bottomMargin = dp(2) }
                setWeather(day.iconCode, day.textDay)
            })
            column.addView(TextView(activity).apply {
                val low = day.tempMin.takeIf { it.isNotBlank() } ?: "--"
                val high = day.tempMax.takeIf { it.isNotBlank() } ?: "--"
                text = "$low° / $high°"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(primary)
                setSingleLine(true)
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            })
            days.addView(column)
            columns.add(column)
        }
        val forecast = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            contentDescription = "天气预报，可左右滑动查看更多天数"
            addView(days)
        }
        if (landscape) {
            // 预报列均分可见宽度，横屏空间足够时完整显示六天。
            forecast.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                val width = right - left - forecast.paddingLeft - forecast.paddingRight
                if (width > 0 && width != oldRight - oldLeft) {
                    val visibleCount = (width / dp(60)).coerceIn(1, 6)
                    columns.forEachIndexed { index, column ->
                        val params = column.layoutParams
                        params.width = width / visibleCount + if (index % visibleCount < width % visibleCount) 1 else 0
                        column.layoutParams = params
                    }
                }
            }
        } else {
            // 根据实际字体和温度长度选择 5 列或 4 列，再把余数分配到各列，避免边缘半列。
            forecast.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                val width = right - left - forecast.paddingLeft - forecast.paddingRight
                if (width > 0 && width != oldRight - oldLeft) {
                    val paint = android.graphics.Paint().apply {
                        textSize = 11f * activity.resources.displayMetrics.scaledDensity
                    }
                    val widestTemp = info.days.maxOfOrNull { day ->
                        paint.measureText("${day.tempMin.ifBlank { "--" }}° / ${day.tempMax.ifBlank { "--" }}°")
                    } ?: 0f
                    val minColumn = maxOf(dp(60).toFloat(), widestTemp + dp(6))
                    val visibleCount = if (width / 5f >= minColumn) 5 else 4
                    columns.forEachIndexed { index, column ->
                        val params = column.layoutParams
                        params.width = width / visibleCount + if (index % visibleCount < width % visibleCount) 1 else 0
                        column.layoutParams = params
                    }
                }
            }
        }
        container.addView(forecast)
        oldScroll.getOrNull(0)?.let { x -> currentScroll.post { currentScroll.scrollTo(x, 0) } }
        oldScroll.getOrNull(1)?.let { x -> forecast.post { forecast.scrollTo(x, 0) } }
    }
}
