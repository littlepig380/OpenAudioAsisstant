package com.openaudio.assistant

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config
import java.io.File

/**
 * 通用设置：
 *  - 外观与个性化：
 *      · 应用图标：四款预设人物形象（activity-alias 热切换，桌面即时生效）+ 自定义上传（裁剪导出→烘焙）
 *      · 主题强调色：圆形色彩盘点选 / RGB 输入双向联动 / 历史用色回溯，选择即生效
 *  - 屏幕方向：跟随系统（默认）/锁定竖屏——仅本应用，不碰系统自动旋转设置
 *  - 定位城市覆盖（写透定位缓存，优先级最高）
 */
class GeneralSettingsActivity : BaseSettingsActivity() {

    companion object {
        /** 自定义图标保存位置（app 私有目录；导出副本在 Download/OpenAudioAssistant/） */
        const val CUSTOM_ICON_FILE = "icon_custom.png"
    }

    private val screenOptions = listOf("跟随系统自动旋转（默认）", "锁定竖屏")

    /** Spinner 当前选中位（位置变化检测：初始绑定回调与用户选择靠对比前后位置区分，无竞态） */
    private var screenSpinnerPos = -1

    /** 天气源 Spinner 当前选中位（同上，防初始绑定误写配置） */
    private var weatherSpinnerPos = -1

    private val presetIds = listOf(R.id.ivPreset0, R.id.ivPreset1, R.id.ivPreset2, R.id.ivPreset3)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_general)
        setupTopBar(getString(R.string.general_title))
        ThemeEngine.apply(this)

        // ---- 外观：应用图标（四款预设热切换 + 自定义上传） ----
        presetIds.forEachIndexed { i, id ->
            findViewById<ImageView>(id).setOnClickListener {
                IconEngine.apply(this, i)
                refreshAppearance()
                Toast.makeText(this, "已切换为「${IconEngine.name(i)}」，桌面图标即时生效", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnIconCustom).setOnClickListener {
            startActivity(Intent(this, IconCropActivity::class.java))
        }

        // ---- 外观：主题强调色（色彩盘） ----
        findViewById<View>(R.id.btnAccentEdit).setOnClickListener { showColorDialog() }

        // ---- 屏幕方向（写透，选择即生效；不修改系统设置） ----
        val spScreen = findViewById<Spinner>(R.id.spScreen)
        spScreen.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, screenOptions)
        screenSpinnerPos = if (Config.screenPortrait()) 1 else 0
        spScreen.setSelection(screenSpinnerPos)
        spScreen.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos == screenSpinnerPos) return   // 初始绑定/未变化 → 静默跳过
                screenSpinnerPos = pos
                Config.putS(Config.K_SCREEN_MODE, if (pos == 1) "portrait" else "system")
                Toast.makeText(this@GeneralSettingsActivity, "已切换：${screenOptions[pos]}", Toast.LENGTH_SHORT).show()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        // ---- 定位 ----
        bindText(R.id.etManualCity, Config.K_LOCATION_MANUAL)

        // ---- 快速回答（高频时效问题本地/专用 API 直答） ----
        findViewById<MaterialSwitch>(R.id.swQuick).apply {
            isChecked = Config.quickEnabled()
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_QUICK_ENABLED, c) }
        }
        // 天气数据源：Open-Meteo（默认，免 Key）/ 和风（需 Key+Host）
        val weatherOptions = listOf("Open-Meteo（默认 · 免注册免 Key）", "和风天气（国内精度 · 需配 Key）")
        val spWeather = findViewById<Spinner>(R.id.spWeatherProvider)
        spWeather.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, weatherOptions)
        weatherSpinnerPos = if (Config.s(Config.K_WEATHER_PROVIDER) == "qweather") 1 else 0
        spWeather.setSelection(weatherSpinnerPos)
        spWeather.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos == weatherSpinnerPos) return
                weatherSpinnerPos = pos
                Config.putS(Config.K_WEATHER_PROVIDER, if (pos == 1) "qweather" else "openmeteo")
                Toast.makeText(
                    this@GeneralSettingsActivity,
                    "天气源：${if (pos == 1) "和风（保存后需配 Key 与 Host）" else "Open-Meteo（免 Key 即刻可用）"}",
                    Toast.LENGTH_SHORT
                ).show()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        bindText(R.id.etQuickWeatherKey, Config.K_QUICK_WEATHER_KEY)
        bindText(R.id.etQuickWeatherHost, Config.K_QUICK_WEATHER_HOST)
        bindText(R.id.etQuickWeatherCity, Config.K_QUICK_WEATHER_CITY)

        findViewById<View>(R.id.btnSave).setOnClickListener {
            val manualCity = findViewById<EditText>(R.id.etManualCity).text.toString().trim()
            Config.putS(Config.K_LOCATION_MANUAL, manualCity)
            if (manualCity.isNotBlank()) {
                Config.putS(Config.K_LOCATION_CITY, manualCity)
                Config.putS(Config.K_LOCATION_REGION, "")
                Config.putS(Config.K_LOCATION_TS, System.currentTimeMillis().toString())
                Config.putS(Config.K_LOCATION_SRC, "manual")
            } else {
                Config.putS(Config.K_LOCATION_CITY, "")
                Config.putS(Config.K_LOCATION_REGION, "")
            }
            // 快速回答：和风 Key/专属 Host/城市覆盖（保存即时生效——每次提问实时读配置）
            saveText(R.id.etQuickWeatherKey, Config.K_QUICK_WEATHER_KEY)
            saveText(R.id.etQuickWeatherHost, Config.K_QUICK_WEATHER_HOST)
            saveText(R.id.etQuickWeatherCity, Config.K_QUICK_WEATHER_CITY)
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        ThemeEngine.apply(this)
        refreshAppearance()
    }

    /** 外观区当前状态（预设缩略图 + 强调色） */
    private fun refreshAppearance() {
        // 预设图标缩略图（圆形）+ 选中环
        val cur = IconEngine.currentIndex()
        val accent = ThemeEngine.accent()
        val dp = resources.displayMetrics.density
        presetIds.forEachIndexed { i, id ->
            findViewById<ImageView>(id).apply {
                val bmp = android.graphics.BitmapFactory.decodeResource(resources, IconEngine.iconRes(i))
                if (bmp != null) {
                    val d = RoundedBitmapDrawableFactory.create(resources, bmp)
                    d.cornerRadius = bmp.width / 2f
                    setImageDrawable(d)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (i == cur) setStroke((2.5f * dp).toInt(), accent) else setStroke(0, 0)
                }
            }
        }
        val hasCustom = File(filesDir, CUSTOM_ICON_FILE).exists()
        findViewById<TextView>(R.id.tvIconState).text =
            if (hasCustom) "当前：${IconEngine.name(cur)}（预设）· 另有自定义图已导出待烘焙"
            else "当前：${IconEngine.name(cur)}（预设）"

        // 强调色圆点 + 文案
        (findViewById<View>(R.id.vAccentDot).background as? GradientDrawable)?.setColor(accent)
        val raw = Config.s(Config.K_THEME_COLOR).trim()
        findViewById<TextView>(R.id.tvAccentHex).text =
            if (raw.isEmpty()) "当前：#5B8CFF（默认蓝）" else "当前：${raw.uppercase()}"
    }

    /** 应用主题色（写配置 + 记历史 + 本页即时重着色） */
    private fun applyAccent(hex: String) {
        Config.putS(Config.K_THEME_COLOR, hex.uppercase())
        Config.pushThemeHistory(hex.uppercase())
        ThemeEngine.apply(this)
        refreshAppearance()
    }

    /** 主题色选择：圆形色彩盘 + RGB 双向联动 + 历史回溯 */
    private fun showColorDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_theme_color, null)
        val wheel = view.findViewById<ColorWheelView>(R.id.colorWheel)
        val slider = view.findViewById<ValueSliderView>(R.id.valueSlider)
        val preview = view.findViewById<View>(R.id.vColorPreview)
        val previewHex = view.findViewById<TextView>(R.id.tvColorPreviewHex)
        val etR = view.findViewById<EditText>(R.id.etR)
        val etG = view.findViewById<EditText>(R.id.etG)
        val etB = view.findViewById<EditText>(R.id.etB)
        val rowHistory = view.findViewById<LinearLayout>(R.id.rowHistory)
        val dp = resources.displayMetrics.density

        preview.background = GradientDrawable().apply { shape = GradientDrawable.OVAL }

        // RGB 输入框编辑状态：盘面/滑条联动时不回写（避免焦点抢夺死循环）
        var editing = false

        fun render(color: Int, fromInputs: Boolean) {
            (preview.background as? GradientDrawable)?.setColor(color)
            previewHex.text = String.format("#%06X", 0xFFFFFF and color)
            wheel.setColor(color)
            slider.setColor(color)
            if (!fromInputs) {
                editing = true
                etR.setText(Color.red(color).toString())
                etG.setText(Color.green(color).toString())
                etB.setText(Color.blue(color).toString())
                editing = false
            }
        }

        fun renderHistory() {
            rowHistory.removeAllViews()
            Config.themeHistory().take(8).forEach { hex ->
                val c = try {
                    Color.parseColor(hex)
                } catch (e: Exception) {
                    return@forEach
                }
                val dot = View(this)
                dot.layoutParams = LinearLayout.LayoutParams(0, (34 * dp).toInt()).apply {
                    weight = 1f
                    marginEnd = (8 * dp).toInt()
                }
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                }
                // 历史点回溯：选它 + 把它挪到历史最前（去重置顶）
                dot.setOnClickListener {
                    render(c, false)
                    applyAccent(hex)
                    renderHistory()
                }
                rowHistory.addView(dot)
            }
        }

        /** 弹窗内选色：应用强调色 + 历史区即时刷新（不必重开弹窗） */
        fun pick(hex: String) {
            applyAccent(hex)
            renderHistory()
        }

        // 色彩盘点选 → 直接设为主题色；RGB 值实时联动
        wheel.onPicked = { color ->
            render(color, false)
            pick(String.format("#%06X", 0xFFFFFF and color))
        }
        // 亮度条 → 直接设色
        slider.onPicked = { color ->
            render(color, false)
            pick(String.format("#%06X", 0xFFFFFF and color))
        }
        // RGB 输入 → 盘面点位与亮度条实时联动（三者合法即设色）
        val rgbWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (editing) return
                val r = etR.text.toString().toIntOrNull() ?: return
                val g = etG.text.toString().toIntOrNull() ?: return
                val b = etB.text.toString().toIntOrNull() ?: return
                if (r !in 0..255 || g !in 0..255 || b !in 0..255) return
                val color = Color.rgb(r, g, b)
                render(color, true)
                wheel.setColor(color)
                slider.setColor(color)
                pick(String.format("#%06X", 0xFFFFFF and color))
            }
        }
        etR.addTextChangedListener(rgbWatcher)
        etG.addTextChangedListener(rgbWatcher)
        etB.addTextChangedListener(rgbWatcher)

        render(ThemeEngine.accent(), false)
        renderHistory()

        AlertDialog.Builder(this)
            .setTitle("主题强调色")
            .setView(view)
            .setPositiveButton("恢复默认") { _, _ ->
                ThemeEngine.resetAccent()
                ThemeEngine.apply(this)
                refreshAppearance()
                Toast.makeText(this, "已恢复默认蓝 #5B8CFF", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }
}
