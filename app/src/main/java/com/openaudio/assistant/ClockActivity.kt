package com.openaudio.assistant

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.ClockWeather
import com.openaudio.assistant.core.CalendarFestivals
import com.openaudio.assistant.core.HolidayData
import com.openaudio.assistant.core.Lunar
import com.openaudio.assistant.service.AssistantService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 时钟音箱待机模式：
 *  - 全屏沉浸：翻页时钟（Fliqlo 风，四块面板）+ 中间冒号圆点按秒闪动 + 年月日星期 + 农历干支
 *  - 天气卡：城市、实况温度与湿度，以及可横向滑动的多日预报；30 分钟缓存刷新
 *  - 整月月历：周日开头 7 列网格；周末红字、今日强调色选中圈、每格公历下带农历（初一标月名）
 *  - 唤醒接管：IDLE 显示时钟；LISTENING/THINKING/SPEAKING 全屏切换为律动条
 *    （律动条实时跟随麦克风音量，颜色取主题强调色）
 *  - 方向：跟随「通用设置-屏幕方向」——锁定竖屏则竖屏，否则随设备姿态自动旋转横竖屏
 *  - 无退出按钮：系统后退键退出；语音说「退出时钟」也可退出（ClockCommand）
 *  - 屏幕常亮（FLAG_KEEP_SCREEN_ON），不做锁屏/息屏管理
 */
class ClockActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var clockPanel: View
    private lateinit var wavePanel: View
    private lateinit var waveClock: WaveBarsView
    private lateinit var flipH0: FlipDigitView
    private lateinit var flipH1: FlipDigitView
    private lateinit var flipM0: FlipDigitView
    private lateinit var flipM1: FlipDigitView
    private lateinit var colonBlink: ColonBlinkView
    private lateinit var tvDate: TextView
    private lateinit var tvLunar: TextView
    private lateinit var lnCalendar: LinearLayout
    private lateinit var calendarMonthView: CalendarMonthView
    private lateinit var lnWeatherCard: View
    private lateinit var lnWeatherDays: LinearLayout
    private lateinit var tvWaveState: TextView
    private lateinit var tvHint: TextView

    private val fmtHm = SimpleDateFormat("HHmm", Locale.CHINA)
    private val fmtDate = SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)

    /** 翻页数字渐变已铺的主题色（变化时重铺） */
    private var digitAccentHex = ""

    /** 农历文案按天缓存（跨天时才重算一次转换） */
    private var cachedDayKey = -1
    private var cachedLunar: String? = null

    /** 月历重建条件：月份或日期变化（今日选中圈跨天要挪动） */
    private var calMonthKey = -1
    private var calDayKey = -1
    // null 跟随当前月；手动翻页后固定显示所选年月，避免心跳把页面切回。
    private var selectedMonth: Int? = null

    /** 500ms 心跳：秒针节拍 + 冒号呼吸；对齐半秒边界防累计漂移 */
    private val ticker = object : Runnable {
        override fun run() {
            renderTime()
            handler.postDelayed(this, 500 - System.currentTimeMillis() % 500)
        }
    }

    private val weatherTicker = object : Runnable {
        override fun run() {
            refreshWeather()
            handler.postDelayed(this, 60_000L)
        }
    }

    private val stateListener: (AssistantService.State, String, String?, String?) -> Unit =
        { state, _, _, _ ->
            runOnUiThread { renderState(state) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clock)

        // 方向跟随「通用设置-屏幕方向」：锁定竖屏则竖屏，否则随姿态自动旋转
        applyOrientation()
        // 音箱钟常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 全面屏铺满：横屏默认会在摄像头挖孔侧留黑边，改为延伸进挖孔区
        window.attributes.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        clockPanel = findViewById(R.id.clockPanel)
        val baseLeft = clockPanel.paddingLeft
        val baseTop = clockPanel.paddingTop
        val baseRight = clockPanel.paddingRight
        val baseBottom = clockPanel.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(clockPanel) { view, insets ->
            // 沉浸模式下避开挖孔/刘海，普通屏幕保留布局中的固定留白。
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(maxOf(baseLeft, cutout.left), maxOf(baseTop, cutout.top),
                maxOf(baseRight, cutout.right), maxOf(baseBottom, cutout.bottom))
            insets
        }
        wavePanel = findViewById(R.id.wavePanel)
        waveClock = findViewById(R.id.waveClock)
        flipH0 = findViewById(R.id.flipH0)
        flipH1 = findViewById(R.id.flipH1)
        flipM0 = findViewById(R.id.flipM0)
        flipM1 = findViewById(R.id.flipM1)
        colonBlink = findViewById(R.id.colonBlink)
        tvDate = findViewById(R.id.tvClockDate)
        tvLunar = findViewById(R.id.tvClockLunar)
        lnCalendar = findViewById(R.id.lnCalendar)
        calendarMonthView = findViewById(R.id.calendarMonthView)
        selectedMonth = savedInstanceState?.let {
            if (it.containsKey("calendar_month")) it.getInt("calendar_month") else null
        }
        calendarMonthView.onMonthChange = { delta ->
            val now = Calendar.getInstance()
            val current = now.get(Calendar.YEAR) * 12 + now.get(Calendar.MONTH)
            val displayed = selectedMonth ?: current
            val target = (displayed + delta).coerceIn(1900 * 12, 2100 * 12 + 11)
            selectedMonth = if (target == current) null else target
            renderCalendar(now, now.get(Calendar.YEAR) * 1000 + now.get(Calendar.DAY_OF_YEAR))
            target != displayed
        }
        lnWeatherCard = findViewById(R.id.lnWeatherCard)
        lnWeatherDays = findViewById(R.id.lnWeatherDays)
        findViewById<View>(R.id.clockDivider)?.let { divider ->
            // 日历随月份增减周数时，让分隔线始终与日历卡上下沿对齐。
            findViewById<View>(R.id.lnCalendarCard).addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val height = bottom - top
                if (height > 0 && divider.layoutParams.height != height) {
                    divider.layoutParams = divider.layoutParams.apply { this.height = height }
                }
            }
        }
        tvWaveState = findViewById(R.id.tvClockWaveState)
        tvHint = findViewById(R.id.tvClockHint)

        // 律动条与农历行用主题强调色（呼应外观设置）；农历行做胶囊徽章
        waveClock.barColor = ThemeEngine.accent()
        tvLunar.setTextColor(ThemeEngine.accent())
        val dpV = resources.displayMetrics.density
        tvLunar.background = GradientDrawable().apply {
            cornerRadius = 99f * dpV
            setColor(ContextCompat.getColor(this@ClockActivity, R.color.primary_light))
            setStroke(maxOf(1, dpV.toInt()), (ThemeEngine.accent() and 0x00FFFFFF) or 0x55000000)
        }
        tvLunar.setPadding(
            (10 * dpV).toInt(), (4 * dpV).toInt(),
            (10 * dpV).toInt(), (4 * dpV).toInt()
        )

        // 语音「退出时钟」的直调钩子（ClockCommand.requestExit → finish）
        alive = true
        exitHook = { runOnUiThread { finish() } }

        // 注册即同步当前状态（服务可能正处于会话中），心跳由 onResume 启动
        AssistantService.addListener(stateListener)
    }

    override fun onResume() {
        super.onResume()
        // 返回本页时重读方向设置（用户可能刚在通用设置里改过锁定竖屏）
        applyOrientation()
        handler.post(ticker)
        immersive()
        handler.post(weatherTicker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(weatherTicker)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        selectedMonth?.let { outState.putInt("calendar_month", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        alive = false
        exitHook = null
        AssistantService.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()   // 沉浸模式被系统栏短暂顶掉后重新进入
    }

    // ---------------- 渲染 ----------------

    /** 时钟面板：时间（冒号透明度呼吸，布局恒定零位移）+ 日期 + 农历 + 月历 */
    private fun renderTime() {
        val now = System.currentTimeMillis()
        // 翻页时钟：仅变化的数字面板翻页（打开页面/跨分钟时有翻页动画）
        val hm = fmtHm.format(Date(now))
        flipH0.setDigit(hm.substring(0, 1), true)
        flipH1.setDigit(hm.substring(1, 2), true)
        flipM0.setDigit(hm.substring(2, 3), true)
        flipM1.setDigit(hm.substring(3, 4), true)
        colonBlink.tick(((now / 1000) % 60).toInt())   // 冒号圆点按秒闪动（秒的视觉表达）
        val dateText = fmtDate.format(Date(now))
        tvDate.text = SpannableString(dateText).apply {
            val weekdayStart = dateText.lastIndexOf(' ') + 1
            if (weekdayStart > 0 && weekdayStart < length) {
                setSpan(ForegroundColorSpan(ThemeEngine.accent()), weekdayStart, length, 0)
            }
        }
        applyTimeStyle()

        val cal = Calendar.getInstance()
        val dayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        if (dayKey != cachedDayKey) {
            cachedDayKey = dayKey
            cachedLunar = Lunar.describe(
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH)
            )
        }
        tvLunar.text = cachedLunar ?: ""
        renderCalendar(cal, dayKey)
    }

    /** 翻页数字渐变：白 → 主题色混色（随主题色联动）；主题变化时重铺 */
    private fun applyTimeStyle() {
        val acc = ThemeEngine.accent()
        val accHex = "#${String.format("%06X", 0xFFFFFF and acc)}"
        if (accHex == digitAccentHex) return
        digitAccentHex = accHex
        // 55% 白 + 45% 主题色 → 底部色：随主题联动又不刺眼
        val bottom = Color.rgb(
            (Color.red(acc) * 45 + 255 * 55) / 100,
            (Color.green(acc) * 45 + 255 * 55) / 100,
            (Color.blue(acc) * 45 + 255 * 55) / 100
        )
        listOf(flipH0, flipH1, flipM0, flipM1).forEach {
            it.setDigitColors(0xFFF3F6FA.toInt(), bottom)
        }
        colonBlink.setColor(bottom)   // 冒号圆点与数字底色同调，随主题联动
    }

    /** 整月月历：周日开头 7 列网格；周末红、今日强调色选中圈、每格公历下带农历（初一标月名） */
    private fun renderCalendar(cal: Calendar, dayKey: Int) {
        val displayed = selectedMonth ?: (cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH))
        val monthKey = displayed
        if (monthKey == calMonthKey && dayKey == calDayKey) return   // 同月同日不重建
        calMonthKey = monthKey
        calDayKey = dayKey

        lnCalendar.removeAllViews()
        val accent = ThemeEngine.accent()
        val red = ContextCompat.getColor(this, R.color.calendar_weekend)
        val primary = ContextCompat.getColor(this, R.color.text_primary)
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val hint = ContextCompat.getColor(this, R.color.text_hint)
        val dp = resources.displayMetrics.density
        val year = displayed / 12
        val month = displayed % 12 + 1
        val today = if (year == cal.get(Calendar.YEAR) && month == cal.get(Calendar.MONTH) + 1)
            cal.get(Calendar.DAY_OF_MONTH) else -1
        calendarMonthView.setMonth(year, month)

        // ---- 表头：日 一 二 三 四 五 六（周日/周六红） ----
        lnCalendar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            listOf("日", "一", "二", "三", "四", "五", "六").forEachIndexed { i, h ->
                addView(TextView(this@ClockActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        weight = 1f
                    }
                    gravity = Gravity.CENTER
                    text = h
                    textSize = 13f
                    setTextColor(if (i == 0 || i == 6) red else secondary)
                })
            }
        })

        // 表头分隔线（日历时钟风：星期行与日期行之间的细线）
        lnCalendar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = (4 * dp).toInt()
                bottomMargin = (6 * dp).toInt()
            }
            setBackgroundColor(ContextCompat.getColor(this@ClockActivity, R.color.divider))
        })

        // ---- 月网格（头尾补上下月淡灰日期，网格完整） ----
        val first = (cal.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
        }
        val lead = first.get(Calendar.DAY_OF_WEEK) - 1            // 1=周日 → 前置空格数
        val days = first.getActualMaximum(Calendar.DAY_OF_MONTH)
        val weeks = (lead + days + 6) / 7
        // 六行月份略收紧行间距，为日历底边和唤醒提示留出空间。
        val cellH = when {
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE -> 48
            weeks == 6 -> 52
            else -> 56
        }
        val prevCal = (first.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
        val prevDays = prevCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val prevY = prevCal.get(Calendar.YEAR); val prevM = prevCal.get(Calendar.MONTH) + 1
        val nextCal = (first.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
        val nextY = nextCal.get(Calendar.YEAR); val nextM = nextCal.get(Calendar.MONTH) + 1
        for (w in 0 until weeks) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            for (col in 0 until 7) {
                val day = w * 7 + col - lead + 1
                when {
                    day < 1 -> row.addView(                          // 上月尾：淡灰补位
                        outCell(prevDays + day, prevY, prevM, hint, dp, cellH)
                    )
                    day > days -> row.addView(                       // 下月头：淡灰补位
                        outCell(day - days, nextY, nextM, hint, dp, cellH)
                    )
                    else -> row.addView(
                        dayCell(day, col, day == today, year, month,
                            accent, red, primary, secondary, dp, cellH)
                    )
                }
            }
            lnCalendar.addView(row)
        }
    }

    /** 单日格：公历日号 + 下方农历（初一标月名）；周末红字、今日强调色圆选中 */
    private fun dayCell(
        day: Int, col: Int, isToday: Boolean, y: Int, m: Int,
        accent: Int, red: Int, primary: Int, secondary: Int, dp: Float, cellH: Int,
        outside: Boolean = false
    ): View {
        val isWeekend = col == 0 || col == 6
        val lunar = Lunar.solarToLunar(y, m, day)
        val festival = CalendarFestivals.name(y, m, day, lunar)
        val lunarText = festival ?: when {
            lunar == null -> ""
            lunar.day == 1 -> Lunar.monthName(lunar.month, lunar.isLeapMonth)   // 初一标月名（历法惯例）
            else -> Lunar.dayName(lunar.day)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                weight = 1f
            }
            minimumHeight = (cellH * dp).toInt()
            val dayBox = FrameLayout(this@ClockActivity).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (32 * dp).toInt())
            }
            val hasRestBadge = HolidayData.isMultiDayRest(y, m, day)
            val dayNumber = TextView(this@ClockActivity).apply {
                layoutParams = FrameLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt(), Gravity.CENTER)
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = day.toString()
                textSize = 18f
                setAutoSizeTextTypeUniformWithConfiguration(8, 18, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setTextColor(when {
                    isToday -> 0xFFFFFFFF.toInt()
                    outside -> secondary
                    isWeekend -> red
                    else -> primary
                })
                if (isToday) {
                    setTypeface(null, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accent)
                    }
                }
            }
            dayBox.addView(dayNumber)
            if (hasRestBadge) {
                dayBox.addView(TextView(this@ClockActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        (12 * dp).toInt(), (12 * dp).toInt(),
                        Gravity.TOP or Gravity.END
                    )
                    text = "休"
                    textSize = 9f
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                    setAutoSizeTextTypeUniformWithConfiguration(6, 9, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(accent)
                    contentDescription = "假期休息"
                })
            }
            dayBox.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val width = right - left
                // 所有日期均使用相同列宽和字号，休息标记叠放在右上角。
                val size = minOf((32 * dp).toInt(), width.coerceAtLeast(1))
                val params = dayNumber.layoutParams as FrameLayout.LayoutParams
                if (params.width != size || params.height != size) {
                    params.width = size
                    params.height = size
                    dayNumber.layoutParams = params
                }
            }
            addView(dayBox)
            addView(TextView(this@ClockActivity).apply {
                // 与日号同宽的 32dp 盒 + 居中：农历与公历数字严格同轴对齐
                // （修复：竖向 LinearLayout 默认子宽 match_parent + 文字左对齐导致整体左偏）
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = lunarText
                textSize = 11f
                setSingleLine(true)
                setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setTextColor(when {
                    isToday -> accent
                    outside -> secondary
                    festival != null -> accent
                    isWeekend -> red
                    else -> secondary
                })
            })
        }
    }

    /** 上下月补位格：整体最淡灰（含农历副行），不参与周末红/今日圈 */
    private fun outCell(day: Int, y: Int, m: Int, hint: Int, dp: Float, cellH: Int): View {
        return dayCell(day, 0, false, y, m, ThemeEngine.accent(), hint, hint, hint, dp, cellH, outside = true)
    }

    /** 服务状态 → 时钟/律动层切换 */
    private fun renderState(state: AssistantService.State) {
        val inSession = state == AssistantService.State.LISTENING ||
                state == AssistantService.State.THINKING ||
                state == AssistantService.State.SPEAKING

        clockPanel.visibility = if (inSession) View.INVISIBLE else View.VISIBLE
        wavePanel.visibility = if (inSession) View.VISIBLE else View.GONE
        if (inSession) waveClock.start() else waveClock.stop()

        tvWaveState.text = when (state) {
            AssistantService.State.LISTENING -> getString(R.string.status_listening)
            AssistantService.State.THINKING -> getString(R.string.status_thinking)
            AssistantService.State.SPEAKING -> getString(R.string.status_speaking)
            else -> ""
        }
        tvHint.visibility = if (inSession) View.GONE else View.VISIBLE
        tvHint.text = when (state) {
            AssistantService.State.OFF -> "语音助手未运行，唤醒不生效"
            AssistantService.State.ERROR -> "服务异常，请回聊天页查看"
            else -> if (!Config.wakeBootListening && !Config.wakeAppOpenListening) "语音唤醒已关闭，可在设置中开启" else "喊「${Config.wakeKeyword()}」唤醒我"
        }
    }

    companion object {
        @Volatile private var alive = false
        @Volatile private var exitHook: (() -> Unit)? = null

        /** 时钟页是否在前台（ClockCommand 防重复叠开用） */
        fun isAlive(): Boolean = alive

        /** 语音指令退出时钟页；页面未打开时静默忽略 */
        fun requestExit() {
            exitHook?.invoke()
        }
    }

    // ---------------- 天气卡 ----------------

    /** 天气数据是否已渲染（刷新后重画；后台线程拉新） */
    @Volatile private var weatherRendering = false
    @Volatile private var airRendering = false
    private var lastAirAttempt = 0L
    private var lastAirLocation = ""
    private var renderedWeather: ClockWeather.Info? = null

    /** 刷新天气：默认 Open-Meteo 免 Key，城市未知才引导；配了 → 缓存渲染 + 过期后台拉新 */
    private fun refreshWeather() {
        if (Config.quickWeatherCity().isBlank()) {
            renderWeatherSetupHint("定位中，稍后可见天气")
            return
        }
        // 先渲染已有数据（缓存命中时同步完成）
        val cached = ClockWeather.get(this)
        if (cached != null) renderWeather(cached)
        else if (!weatherRendering) renderWeatherSetupHint("正在更新天气")
        refreshAir()
        if (weatherRendering || !ClockWeather.needRefresh(this)) return
        weatherRendering = true
        Thread {
            try {
                val info = ClockWeather.refresh(this)
                if (info != null) runOnUiThread { ClockWeather.get(this)?.let { renderWeather(it) } }
                else runOnUiThread {
                    // 拉新失败但有旧缓存则保持现状；完全无数据转引导态
                    val cached = ClockWeather.get(this)
                    if (cached == null) renderWeatherSetupHint("天气暂时取不到，稍后自动重试")
                }
            } finally {
                weatherRendering = false
            }
        }.apply { isDaemon = true }.start()
    }

    private fun refreshAir() {
        val now = android.os.SystemClock.elapsedRealtime()
        val key = "${Config.quickWeatherCity()}|${Config.useQWeather()}"
        if (airRendering || (key == lastAirLocation && lastAirAttempt != 0L && now - lastAirAttempt < 5 * 60_000L) ||
            !ClockWeather.needAirRefresh(this)) return
        airRendering = true
        lastAirAttempt = now
        lastAirLocation = key
        Thread {
            try {
                if (ClockWeather.refreshAir(this)) runOnUiThread {
                    if (!isFinishing && !isDestroyed) ClockWeather.get(this)?.let { renderWeather(it) }
                }
            } finally { airRendering = false }
        }.apply { isDaemon = true }.start()
    }

    /** 引导态：一行提示 + 点击跳通用设置（默认源免 Key，只有城市未知/全挂才会到这） */
    private fun renderWeatherSetupHint(msg: String? = null) {
        runOnUiThread {
            lnWeatherCard.visibility = View.VISIBLE
            renderedWeather = null
            lnWeatherDays.removeAllViews()
            val dp = resources.displayMetrics.density
            val hint = ContextCompat.getColor(this, R.color.text_hint)
            lnWeatherDays.addView(TextView(this).apply {
                text = msg ?: "天气未配置"
                textSize = 11f
                setTextColor(hint)
                setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
            })
            // 整卡可点 → 直达通用设置
            lnWeatherCard.setOnClickListener {
                startActivity(android.content.Intent(this@ClockActivity, GeneralSettingsActivity::class.java))
            }
        }
    }

    private fun renderWeather(info: ClockWeather.Info) {
        if (renderedWeather == info) return
        renderedWeather = info
        lnWeatherCard.visibility = View.VISIBLE
        lnWeatherCard.setOnClickListener(null)
        WeatherCardRenderer.render(this, lnWeatherDays, info)
    }

    // ---------------- 工具 ----------------

    /** 方向：跟随「通用设置-屏幕方向」——锁定竖屏则竖屏，否则随设备姿态自动旋转横竖屏 */
    private fun applyOrientation() {
        requestedOrientation = if (Config.screenPortrait()) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    /** 沉浸全屏：隐藏状态栏与导航栏（粘性：滑动短暂呼出后自动隐藏） */
    private fun immersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }
}
