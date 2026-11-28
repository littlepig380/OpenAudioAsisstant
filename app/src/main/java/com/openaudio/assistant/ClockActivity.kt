package com.openaudio.assistant

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.ClockWeather
import com.openaudio.assistant.core.Lunar
import com.openaudio.assistant.service.AssistantService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 时钟音箱待机模式：
 *  - 全屏沉浸：翻页时钟（Fliqlo 风，四块面板）+ 中间冒号圆点按秒闪动 + 年月日星期 + 农历干支
 *  - 天气卡：定位城市 + 未来 3 天预报（矢量气象小图标 + 温度）；
 *    和风免费 Key，30 分钟缓存刷新；未配 Key 时优雅隐藏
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
    private lateinit var lnWeatherCard: View
    private lateinit var tvWeatherCity: TextView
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

    /** 500ms 心跳：秒针节拍 + 冒号呼吸；对齐半秒边界防累计漂移 */
    private val ticker = object : Runnable {
        override fun run() {
            renderTime()
            handler.postDelayed(this, 500 - System.currentTimeMillis() % 500)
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
        lnWeatherCard = findViewById(R.id.lnWeatherCard)
        tvWeatherCity = findViewById(R.id.tvWeatherCity)
        lnWeatherDays = findViewById(R.id.lnWeatherDays)
        tvWaveState = findViewById(R.id.tvClockWaveState)
        tvHint = findViewById(R.id.tvClockHint)

        // 律动条与农历行用主题强调色（呼应外观设置）；农历行做胶囊徽章
        waveClock.barColor = ThemeEngine.accent()
        tvLunar.setTextColor(ThemeEngine.accent())
        val dpV = resources.displayMetrics.density
        tvLunar.background = GradientDrawable().apply {
            cornerRadius = 99f * dpV
            setColor(ContextCompat.getColor(this@ClockActivity, R.color.primary_light))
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
        refreshWeather()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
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
        tvDate.text = fmtDate.format(Date(now))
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
        val monthKey = cal.get(Calendar.YEAR) * 100 + cal.get(Calendar.MONTH)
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
        // 行高加大填满版面：横屏近满屏填高（补掉旧按钮区的空白），竖屏宽松大气
        val cellH = if (resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE) 48 else 56

        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val today = cal.get(Calendar.DAY_OF_MONTH)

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
        val first = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        val lead = first.get(Calendar.DAY_OF_WEEK) - 1            // 1=周日 → 前置空格数
        val days = first.getActualMaximum(Calendar.DAY_OF_MONTH)
        val weeks = (lead + days + 6) / 7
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
        accent: Int, red: Int, primary: Int, secondary: Int, dp: Float, cellH: Int
    ): View {
        val isWeekend = col == 0 || col == 6
        val lunar = Lunar.solarToLunar(y, m, day)
        val lunarText = when {
            lunar == null -> ""
            lunar.day == 1 -> Lunar.monthName(lunar.month, lunar.isLeapMonth)   // 初一标月名（历法惯例）
            else -> Lunar.dayName(lunar.day)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (cellH * dp).toInt()).apply {
                weight = 1f
            }
            addView(TextView(this@ClockActivity).apply {
                // 固定 32dp 方框承载日号：今日选中圈为标准圆、列宽节奏一致
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt())
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = day.toString()
                textSize = 18f
                setTextColor(when {
                    isToday -> 0xFFFFFFFF.toInt()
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
            })
            addView(TextView(this@ClockActivity).apply {
                // 与日号同宽的 32dp 盒 + 居中：农历与公历数字严格同轴对齐
                // （修复：竖向 LinearLayout 默认子宽 match_parent + 文字左对齐导致整体左偏）
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = lunarText
                textSize = 11f
                setTextColor(when {
                    isToday -> accent
                    isWeekend -> red
                    else -> secondary
                })
            })
        }
    }

    /** 上下月补位格：整体最淡灰（含农历副行），不参与周末红/今日圈 */
    private fun outCell(day: Int, y: Int, m: Int, hint: Int, dp: Float, cellH: Int): View {
        val lunar = Lunar.solarToLunar(y, m, day)
        val lunarText = when {
            lunar == null -> ""
            lunar.day == 1 -> Lunar.monthName(lunar.month, lunar.isLeapMonth)
            else -> Lunar.dayName(lunar.day)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (cellH * dp).toInt()).apply {
                weight = 1f
            }
            addView(TextView(this@ClockActivity).apply {
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt())
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = day.toString()
                textSize = 18f
                setTextColor(hint)
            })
            addView(TextView(this@ClockActivity).apply {
                // 同样固定 32dp 居中盒，与补位日号同轴
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = lunarText
                textSize = 11f
                setTextColor(hint)
            })
        }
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
        tvHint.text = when (state) {
            AssistantService.State.OFF -> "语音助手未运行，唤醒不生效"
            AssistantService.State.ERROR -> "服务异常，请回聊天页查看"
            else -> "待机监听中，喊「${Config.wakeKeyword()}」唤醒我"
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

    /** 刷新天气：Key 未配 → 显示配置引导（不再静默隐藏）；配了 → 缓存渲染 + 过期后台拉新 */
    private fun refreshWeather() {
        if (weatherRendering) return
        if (Config.quickWeatherKey().isBlank()) {
            renderWeatherSetupHint()
            return
        }
        if (Config.quickWeatherCity().isBlank()) {
            renderWeatherSetupHint("定位中，稍后可见天气")
            return
        }
        // 先渲染已有数据（缓存命中时同步完成）
        ClockWeather.get(this)?.let { runOnUiThread { renderWeather(it) } }
        if (!ClockWeather.needRefresh(this)) return
        weatherRendering = true
        Thread {
            try {
                val info = ClockWeather.refresh(this)
                if (info != null) runOnUiThread { renderWeather(info) }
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

    /** 未配置引导态：一行提示 + 点击跳通用设置（填和风 Key 的入口）；不再静默隐藏 */
    private fun renderWeatherSetupHint(msg: String? = null) {
        runOnUiThread {
            lnWeatherCard.visibility = View.VISIBLE
            tvWeatherCity.text = msg ?: "天气未配置"
            lnWeatherDays.removeAllViews()
            val dp = resources.displayMetrics.density
            val hint = ContextCompat.getColor(this, R.color.text_hint)
            lnWeatherDays.addView(TextView(this).apply {
                text = "通用设置 → 快速回答 → 填和风 Key 与专属 API Host"
                textSize = 11f
                setTextColor(hint)
                setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
            })
            // 整卡可点 → 直达通用设置（填 Key 的页面）
            lnWeatherCard.setOnClickListener {
                startActivity(android.content.Intent(this@ClockActivity, GeneralSettingsActivity::class.java))
            }
        }
    }

    /** 渲染天气卡：城市 + 三天（图标 + 日期 + 温度） */
    private fun renderWeather(info: ClockWeather.Info) {
        lnWeatherCard.visibility = View.VISIBLE
        lnWeatherCard.setOnClickListener(null)   // 有数据后取消引导态的跳转
        tvWeatherCity.text = info.city
        lnWeatherDays.removeAllViews()
        val dp = resources.displayMetrics.density
        val accent = ThemeEngine.accent()
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val hint = ContextCompat.getColor(this, R.color.text_hint)
        val compact = resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        info.days.forEach { d ->
            val col = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    if (compact) LinearLayout.LayoutParams.WRAP_CONTENT
                    else 0, LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (compact) 1f else 1f
                ).apply {
                    if (compact) marginEnd = (14 * dp).toInt()
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            // 日期标签
            col.addView(TextView(this).apply {
                text = d.dateLabel
                textSize = if (compact) 10f else 11f
                setTextColor(if (d.dateLabel == "今天") accent else secondary)
                gravity = Gravity.CENTER
            })
            // 气象图标
            val iconDp = if (compact) 26 else 34
            col.addView(WeatherIconView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (iconDp * dp).toInt(), (iconDp * dp).toInt()
                ).apply { topMargin = (3 * dp).toInt(); bottomMargin = (2 * dp).toInt() }
                setWeather(d.iconCode, d.textDay)
            })
            // 温度
            col.addView(TextView(this).apply {
                text = "${d.tempMin}° ${d.tempMax}°"
                textSize = if (compact) 11f else 12f
                setTextColor(ContextCompat.getColor(this@ClockActivity, R.color.text_primary))
                gravity = Gravity.CENTER
            })
            lnWeatherDays.addView(col)
        }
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
