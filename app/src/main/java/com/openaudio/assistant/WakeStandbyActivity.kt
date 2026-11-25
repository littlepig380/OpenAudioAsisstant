package com.openaudio.assistant

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.KeywordsGen

/**
 * 唤醒与待机：
 *  - 唤醒方式（KWS 唤醒词 / 能量触发）、Agent 名字、唤醒词（拼音实时预览）
 *  - KWS 命中阈值可调（0.1~0.9，越小越灵敏；默认 0.4）
 *  - 待机监听开关、开机自启
 * 保存后自动重启服务，新唤醒词与灵敏度立即生效。
 */
class WakeStandbyActivity : BaseSettingsActivity() {

    private val wakeModeOptions = listOf("唤醒词模式（说出唤醒词才醒，推荐）", "声音触发模式（任何持续声音唤醒）")
    private val wakeModeValues = listOf("kws", "energy")

    private lateinit var spWakeMode: Spinner
    private lateinit var etKeyword: EditText
    private lateinit var etAgentName: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wake_standby)
        setupTopBar(getString(R.string.wake_standby_title))
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）

        // ---- 唤醒方式 ----
        spWakeMode = findViewById(R.id.spWakeMode)
        spWakeMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, wakeModeOptions)
        spWakeMode.setSelection(wakeModeValues.indexOf(Config.wakeMode).let { if (it < 0) 0 else it })

        // ---- 唤醒词与 Agent 名字 ----
        etKeyword = findViewById(R.id.etKeyword)
        etKeyword.setText(Config.s(Config.K_WAKE_KEYWORD))
        etAgentName = findViewById(R.id.etAgentName)
        etAgentName.setText(Config.s(Config.K_AGENT_NAME, "柚子"))
        val tvPreview = findViewById<TextView>(R.id.tvPinyinPreview)

        // 生效唤醒词：用户显式设置 > Agent 名字重复两次（如 桃子→桃子桃子）
        fun effectiveKeyword(): String {
            val kw = etKeyword.text.toString().trim()
            if (kw.isNotEmpty()) return kw
            val n = etAgentName.text.toString().trim().ifBlank { "柚子" }
            return n + n
        }

        // 拼音实时预览（跟随生效唤醒词）
        fun refreshPreview() {
            val line = KeywordsGen.preview(this, effectiveKeyword())
            tvPreview.text = if (line.isBlank()) {
                "⚠ 唤醒词包含无法识别的字符（仅支持常用汉字）"
            } else {
                "识别拼音：$line"
            }
        }
        val previewWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = refreshPreview()
        }
        etKeyword.addTextChangedListener(previewWatcher)
        etAgentName.addTextChangedListener(previewWatcher)
        refreshPreview()

        // ---- 待机监听 / 灵敏度 / 开机自启 ----
        findViewById<MaterialSwitch>(R.id.swWake).apply {
            isChecked = Config.wakeEnabled
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_WAKE_ENABLED, c) }
        }
        findViewById<EditText>(R.id.etThreshold).apply {
            setText(if (Config.wakeThreshold != 0) Config.wakeThreshold.toString() else "1200")
        }
        findViewById<EditText>(R.id.etKwsThreshold).apply {
            setText(Config.s(Config.K_WAKE_KWS_THRESHOLD, "0.4"))
        }
        findViewById<MaterialSwitch>(R.id.swBoot).apply {
            isChecked = Config.bootAutoStart
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_BOOT_AUTO, c) }
        }

        // ---- 唤醒应答：间隔 + 语音勾选 ----
        findViewById<EditText>(R.id.etReplyDelay).setText(Config.wakeReplyDelayMs().toString())
        val sel = Config.wakePhrases().toSet()
        listOf(
            R.id.cbPhrase0 to 0, R.id.cbPhrase1 to 1, R.id.cbPhrase2 to 2,
            R.id.cbPhrase3 to 3, R.id.cbPhrase4 to 4, R.id.cbPhrase5 to 5
        ).forEach { (id, n) ->
            findViewById<CheckBox>(id).isChecked = n in sel
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
    }

    private fun save() {
        Config.putS(Config.K_WAKE_MODE, wakeModeValues[spWakeMode.selectedItemPosition])
        Config.putS(Config.K_AGENT_NAME, etAgentName.text.toString().trim())
        Config.putS(Config.K_WAKE_KEYWORD, etKeyword.text.toString().trim())

        // 能量触发模式：RMS 阈值
        findViewById<EditText>(R.id.etThreshold).text.toString().toIntOrNull()?.let {
            Config.putI(Config.K_WAKE_THRESHOLD, if (it <= 0) 1200 else it)
        }

        // KWS 模式：命中阈值（0.1~0.9，非法输入回退 0.4）
        val kws = findViewById<EditText>(R.id.etKwsThreshold).text.toString().toFloatOrNull()
        Config.putS(
            Config.K_WAKE_KWS_THRESHOLD,
            if (kws == null) "0.4" else String.format("%.2f", kws.coerceIn(0.1f, 0.9f))
        )

        // 唤醒应答间隔（100~3000，非法回退 500）
        val delayMs = findViewById<EditText>(R.id.etReplyDelay).text.toString().toIntOrNull()
        Config.putI(Config.K_WAKE_REPLY_DELAY, (delayMs ?: 500).coerceIn(100, 3000))

        // 启用的应答语音（至少勾选一条，否则不保存退出）
        val checked = listOf(
            R.id.cbPhrase0 to 0, R.id.cbPhrase1 to 1, R.id.cbPhrase2 to 2,
            R.id.cbPhrase3 to 3, R.id.cbPhrase4 to 4, R.id.cbPhrase5 to 5
        ).filter { findViewById<CheckBox>(it.first).isChecked }.map { it.second }
        if (checked.isEmpty()) {
            Toast.makeText(this, "至少启用一条唤醒应答语音", Toast.LENGTH_SHORT).show()
            return
        }
        Config.putS(Config.K_WAKE_PHRASES, checked.joinToString(","))

        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        // 唤醒引擎在服务启动时创建，保存后重启服务立即生效
        if (restartServiceIfRunning()) {
            Toast.makeText(this, "服务已重启，唤醒设置已生效", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
