package com.openaudio.assistant

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.KeywordsGen
import com.openaudio.assistant.core.Recorder
import com.openaudio.assistant.core.Voiceprint
import com.openaudio.assistant.core.WakeVoice
import com.openaudio.assistant.core.recordUtterance
import com.openaudio.assistant.service.AssistantService

/**
 * 唤醒与待机：
 *  - 唤醒方式（KWS 唤醒词 / 能量触发）、Agent 名字、唤醒词（拼音实时预览）
 *  - KWS 命中阈值可调（0.1~0.9，越小越灵敏；默认 0.3）
 *  - 待机监听开关、开机自启
 *  - 声纹门禁（多档案）：添加（名字+三步引导录入）/删除，开启后仅已录入者可唤醒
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
            isChecked = Config.wakeAppOpenListening
            setOnCheckedChangeListener { button, c ->
                if (c && !com.openaudio.assistant.core.hasMicPermission(this@WakeStandbyActivity)) {
                    Toast.makeText(this@WakeStandbyActivity, "请先在系统设置中授予麦克风权限", Toast.LENGTH_LONG).show()
                    button.isChecked = false
                } else {
                    AssistantService.setWakePolicy(this@WakeStandbyActivity, Config.wakeBootListening, c)
                }
            }
        }
        findViewById<EditText>(R.id.etThreshold).apply {
            setText(if (Config.wakeThreshold != 0) Config.wakeThreshold.toString() else "1200")
        }
        findViewById<EditText>(R.id.etKwsThreshold).apply {
            setText(Config.s(Config.K_WAKE_KWS_THRESHOLD, "0.3"))
        }
        // 误唤醒防护·内容确认：即时生效（服务每次命中时实时读配置，无需重启）
        findViewById<MaterialSwitch>(R.id.swWakeConfirm).apply {
            isChecked = Config.wakeConfirmEnabled()
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_WAKE_CONFIRM, c) }
        }
        findViewById<MaterialSwitch>(R.id.swBoot).apply {
            isChecked = Config.wakeBootListening
            setOnCheckedChangeListener { button, c ->
                if (c && !com.openaudio.assistant.core.hasMicPermission(this@WakeStandbyActivity)) {
                    Toast.makeText(this@WakeStandbyActivity, "请先在系统设置中授予麦克风权限", Toast.LENGTH_LONG).show()
                    button.isChecked = false
                } else {
                    AssistantService.setWakePolicy(this@WakeStandbyActivity, c, Config.wakeAppOpenListening)
                }
            }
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

        // ---- 自定义应答语（增删/勾选即时生效，无需重启服务） ----
        setupCustomPhrases()

        // ---- 声纹门禁 ----
        setupVoiceprint()
    }

    // ---------------- 自定义应答语 ----------------

    private lateinit var lnCustomPhrases: LinearLayout

    private fun setupCustomPhrases() {
        lnCustomPhrases = findViewById(R.id.lnCustomPhrases)
        findViewById<Button>(R.id.btnAddPhrase).setOnClickListener { promptAddPhrase() }
        renderCustomPhrases()
    }

    /** 重渲染自定义应答语列表（每行：勾选 + 内容 + 删除） */
    private fun renderCustomPhrases() {
        lnCustomPhrases.removeAllViews()
        val items = Config.wakeCustomPhrases()
        if (items.isEmpty()) {
            lnCustomPhrases.addView(TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
                text = "暂无自定义应答语"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.text_secondary))
                setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, (8 * resources.displayMetrics.density).toInt())
            })
            return
        }
        items.forEachIndexed { idx, (text, on) ->
            lnCustomPhrases.addView(buildCustomPhraseRow(idx, text, on))
        }
    }

    /** 自定义应答语行。参数名避开 TextView 属性名（text 同名会在 apply 块内被 val 遮蔽解析成参数，编译错）。
     *  lambda 内调 Activity 方法须 this@WakeStandbyActivity 限定（apply 块接收者陷阱） */
    private fun buildCustomPhraseRow(idx: Int, label: String, on: Boolean): View {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL

            addView(CheckBox(this@WakeStandbyActivity).apply {
                isChecked = on
                setOnCheckedChangeListener { _, c ->
                    // 勾选即时写库（WakeVoice 每次唤醒实时读启用集，无需重启服务）
                    updateCustomPhrase(idx) { it.copy(second = c) }
                }
            })

            addView(TextView(this@WakeStandbyActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = label
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.text_primary))
            })

            addView(TextView(this@WakeStandbyActivity).apply {
                text = "删除"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.text_secondary))
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener {
                    val list = Config.wakeCustomPhrases().toMutableList()
                    if (idx in list.indices) {
                        list.removeAt(idx)
                        Config.putWakeCustomPhrases(list)
                    }
                    Toast.makeText(this@WakeStandbyActivity, "已删除「$label」", Toast.LENGTH_SHORT).show()
                    renderCustomPhrases()
                }
            })
        }
    }

    /** 按下标修改一条自定义应答语（勾选切换用） */
    private fun updateCustomPhrase(idx: Int, transform: (Pair<String, Boolean>) -> Pair<String, Boolean>) {
        val list = Config.wakeCustomPhrases().toMutableList()
        if (idx in list.indices) {
            list[idx] = transform(list[idx])
            Config.putWakeCustomPhrases(list)
        }
    }

    /** 添加弹窗：1~16 字、规范化清洗（全角/零宽字符/多余空白）、不与预设/已有重复；添加即启用。
     *  错误提示显示在弹窗内错误行上（Toast 会被对话框遮挡，用户看不到导致"添加没反应"的观感 bug） */
    private fun promptAddPhrase() {
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "如：早呀 / 来啦来啦"
            setSingleLine()
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
        }
        // 弹窗内错误行（默认隐藏；校验失败时显示原因，对话框不关、可改可重试）
        val errLine = TextView(this).apply {
            setTextColor(0xFFFF6B6B.toInt())
            textSize = 12f
            visibility = View.GONE
            setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), 0)
        }
        AlertDialog.Builder(this)
            .setTitle("添加自定义应答语")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (6 * dp).toInt())
                addView(input)
                addView(errLine)
            })
            .setPositiveButton("添加") { _, _ ->
                val t = normalizePhrase(input.text.toString())
                when {
                    t.isEmpty() || t.length > 16 ->
                        showPhraseErr(errLine, "请输入 1~16 个字（当前 ${t.length} 字）")
                    t in WakeVoice.PHRASES ->
                        showPhraseErr(errLine, "「$t」是预设应答语，用上方预设勾选即可启用")
                    Config.wakeCustomPhrases().any { it.first == t } ->
                        showPhraseErr(errLine, "「$t」已添加过")
                    else -> {
                        Config.putWakeCustomPhrases(Config.wakeCustomPhrases() + (t to true))
                        renderCustomPhrases()
                        Toast.makeText(this, "已添加「$t」，即时生效", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 弹窗内错误提示：显示并保持对话框继续可编辑（替代被遮挡的 Toast） */
    private fun showPhraseErr(errLine: TextView, msg: String) {
        errLine.text = "✗ $msg"
        errLine.visibility = View.VISIBLE
    }

    /** 应答语规范化：全角空格/零宽字符/控制符/空白全去掉（输入法联想或粘贴常带不可见杂质，
     *  导致与预设比对不等——表面看是"添加没反应"，实际是存进了一条带脏字符的文案） */
    private fun normalizePhrase(raw: String): String =
        raw.replace(Regex("[\\s\\u3000\\u200B\\u200C\\u200D\\uFEFF\\u00A0]"), "")
            .trim()

    // ---------------- 声纹门禁（多档案） ----------------

    @Volatile private var enrolling = false
    @Volatile private var enrollCancelled = false
    private var suppressSwitch = false          // 程序化置开关时抑制监听重入

    private lateinit var swVoiceprint: MaterialSwitch
    private lateinit var tvVoiceprintState: TextView
    private lateinit var lnVoiceprintList: LinearLayout

    private fun setupVoiceprint() {
        swVoiceprint = findViewById(R.id.swVoiceprint)
        tvVoiceprintState = findViewById(R.id.tvVoiceprintState)
        lnVoiceprintList = findViewById(R.id.lnVoiceprintList)

        swVoiceprint.setOnCheckedChangeListener { _, c ->
            if (suppressSwitch) return@setOnCheckedChangeListener
            if (c && Voiceprint.list(this).isEmpty()) {
                Toast.makeText(this, "请先添加至少一个声纹", Toast.LENGTH_SHORT).show()
                suppressSwitch = true
                swVoiceprint.isChecked = false
                suppressSwitch = false
                return@setOnCheckedChangeListener
            }
            Config.putB(Config.K_VOICEPRINT_ENABLED, c)
            renderVoiceprintList()
        }
        findViewById<Button>(R.id.btnVoiceprintAdd).setOnClickListener {
            if (!enrolling) promptProfileName()
        }
        renderVoiceprintList()
    }

    /** 重渲染档案列表与状态（只刷视图不重挂监听；增删/开关变化后调用） */
    private fun renderVoiceprintList() {
        val names = Voiceprint.list(this)
        lnVoiceprintList.removeAllViews()
        suppressSwitch = true
        swVoiceprint.isChecked = Config.voiceprintEnabled()
        suppressSwitch = false
        tvVoiceprintState.text = when {
            names.isEmpty() -> "还没有声纹档案——点下方「添加声纹」开始"
            Config.voiceprintEnabled() -> "门禁生效中：共 ${names.size} 个声纹，任一匹配即可唤醒"
            else -> "已录入 ${names.size} 个声纹（门禁未开启）"
        }
        names.forEach { name ->
            lnVoiceprintList.addView(buildProfileRow(name))
            lnVoiceprintList.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1
                )
                setBackgroundColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.divider))
            })
        }
    }

    /** 档案行：名字 + 删除按钮（删除最后一个档案时门禁自动关）。
     *  注意：lambda 内调 Activity 方法需显式 this@WakeStandbyActivity 限定——
     *  apply 块里未限定的 findViewById/方法名会解析到内部 TextView 接收者，曾致 NPE 崩溃 */
    private fun buildProfileRow(name: String): View {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (11 * dp).toInt(), 0, (11 * dp).toInt())

            addView(TextView(this@WakeStandbyActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = "👤 $name"
                textSize = 15f
                setTextColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.text_primary))
            })

            addView(TextView(this@WakeStandbyActivity).apply {
                text = "删除"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@WakeStandbyActivity, R.color.text_secondary))
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener {
                    Voiceprint.remove(this@WakeStandbyActivity, name)
                    if (Voiceprint.list(this@WakeStandbyActivity).isEmpty()) {
                        Config.putB(Config.K_VOICEPRINT_ENABLED, false)
                        Toast.makeText(this@WakeStandbyActivity, "声纹已全部删除，门禁自动关闭", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@WakeStandbyActivity, "「$name」已删除", Toast.LENGTH_SHORT).show()
                    }
                    restartServiceIfRunning()
                    renderVoiceprintList()
                }
            })
        }
    }

    /** 弹窗输入新声纹名字（1~12 位中文/字母/数字；重名则覆盖更新） */
    private fun promptProfileName() {
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "如：爸爸 / 妈妈 / 小明"
            setSingleLine()
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
        }
        val exist = Voiceprint.list(this)
        AlertDialog.Builder(this)
            .setTitle(if (exist.isEmpty()) "添加第一个声纹" else "添加声纹（现有 ${exist.size} 个）")
            .setView(input)
            .setPositiveButton("下一步") { _, _ ->
                val name = input.text.toString().trim()
                when {
                    !Voiceprint.validName(name) ->
                        Toast.makeText(this, "名字需 1~12 位中文/字母/数字", Toast.LENGTH_SHORT).show()
                    name in exist -> {
                        Toast.makeText(this, "「$name」已存在，将覆盖重新录入", Toast.LENGTH_SHORT).show()
                        startEnroll(name)
                    }
                    else -> startEnroll(name)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 录入向导（三步直观引导）：弹进度对话框 → 句开始「叮」提示 → 大字状态更新 → 完成 ✓。
     *  录入期间暂停驻守监听并让出麦克风（否则说唤醒词会触发服务唤醒+双录音冲突） */
    private fun startEnroll(name: String) {
        enrolling = true
        enrollCancelled = false
        val keyword = Config.wakeKeyword().ifBlank { "柚子同学" }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_voiceprint_enroll, null)
        val tvName = view.findViewById<TextView>(R.id.tvEnrollName)
        val tvStep = view.findViewById<TextView>(R.id.tvEnrollStep)
        val tvStatus = view.findViewById<TextView>(R.id.tvEnrollStatus)
        val tvHint = view.findViewById<TextView>(R.id.tvEnrollHint)
        val dots = listOf(
            view.findViewById<TextView>(R.id.tvDot1),
            view.findViewById<TextView>(R.id.tvDot2),
            view.findViewById<TextView>(R.id.tvDot3)
        )
        tvName.text = "「$name」"
        tvStep.text = "准备中…"
        tvStatus.text = ""
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        view.findViewById<Button>(R.id.btnEnrollCancel).setOnClickListener {
            enrollCancelled = true
            tvStatus.text = "正在取消…"
            tvHint.text = ""
        }
        dialog.show()

        // 主题色圆点（当前句）与已完成样式
        val accent = ThemeEngine.accent()
        fun renderDots(current: Int) {
            dots.forEachIndexed { i, dot ->
                val n = i + 1
                val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
                when {
                    n < current -> {                       // 已完成：主题色，打勾
                        bg.setColor(accent)
                        dot.text = "✓"
                        dot.setTextColor(Color.WHITE)
                    }
                    n == current -> {                      // 当前句：主题色，序号
                        bg.setColor(accent)
                        dot.text = n.toString()
                        dot.setTextColor(Color.WHITE)
                    }
                    else -> {                               // 未到：灰
                        bg.setColor(0x33FFFFFF)
                        dot.text = n.toString()
                        dot.setTextColor(0x88FFFFFF.toInt())
                    }
                }
                dot.background = bg
            }
        }

        Thread {
            pauseStandbyWake()
            try {
                tvStatus.post { tvStatus.text = "正在加载声纹模型…" }
                if (!Voiceprint.prepare(this)) {
                    tvStatus.post {
                        tvStatus.text = "模型加载失败"
                        tvStep.text = "请退出后重试"
                    }
                    Thread.sleep(1600)
                    return@Thread
                }
                val samples = ArrayList<ByteArray>()
                var failMsg: String? = null
                for (i in 1..3) {
                    if (enrollCancelled) { failMsg = "已取消录入"; break }
                    tvStep.post { tvStep.text = "第 $i / 3 句" }
                    dots.forEach { it.post { renderDots(i) } }
                    tvStatus.post { tvStatus.text = "请说「$keyword」" }
                    beepShort()
                    Thread.sleep(400)
                    val rec = Recorder()
                    if (!rec.start(this)) {
                        failMsg = "麦克风打开失败，请稍后重试"
                        break
                    }
                    tvStatus.post { tvStatus.text = "正在聆听…" }
                    val pcm = rec.recordUtterance(
                        maxLeadMs = 5000, tailSilenceMs = 800, maxMs = 6000,
                        isCancelled = { enrollCancelled }
                    )
                    rec.stop()
                    if (enrollCancelled) { failMsg = "已取消录入"; break }
                    if (pcm == null || pcm.size < 16000) {
                        failMsg = "第 $i 句没听清，请重试"
                        break
                    }
                    samples.add(pcm)
                    tvStatus.post { tvStatus.text = "已收到第 $i 句 ✓" }
                    Thread.sleep(700)
                }
                if (failMsg == null && samples.size == 3) {
                    tvStatus.post { tvStatus.text = "正在保存声纹…" }
                    val ok = Voiceprint.enroll(this, name, samples)
                    if (ok) {
                        tvStep.post { tvStep.text = "录入完成" }
                        tvStatus.post {
                            tvStatus.text = "「$name」录入完成 ✓"
                            tvHint.text = "声纹门禁已开启"
                        }
                        dots.forEach { it.post { renderDots(4) } }   // 全部打勾
                        runOnUiThread {
                            if (!Config.voiceprintEnabled()) {
                                Config.putB(Config.K_VOICEPRINT_ENABLED, true)
                            }
                        }
                        Thread.sleep(1400)
                    } else {
                        failMsg = "样本质量不足，请在安静处重试"
                    }
                }
                if (failMsg != null) {
                    tvStatus.post { tvStatus.text = failMsg }
                    tvHint.post { tvHint.text = "" }
                    Thread.sleep(1500)
                }
                dialog.dismiss()
                runOnUiThread {
                    renderVoiceprintList()          // 刷新列表与状态
                    if (restartServiceIfRunning()) {
                        Toast.makeText(this, "服务已重启，门禁已更新", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                resumeStandbyWake()
                enrolling = false
            }
        }.apply { isDaemon = true }.start()
    }

    /** 暂停驻守唤醒监听：通知服务让出麦克风，并等它真正释放（最多 3 秒） */
    private fun pauseStandbyWake() {
        if (!AssistantService.isRunning()) return
        startService(
            Intent(this, AssistantService::class.java).setAction(AssistantService.ACTION_PAUSE_WAKE)
        )
        val t0 = System.currentTimeMillis()
        while (!AssistantService.wakePaused && System.currentTimeMillis() - t0 < 3000) {
            try { Thread.sleep(50) } catch (e: InterruptedException) { return }
        }
    }

    /** 恢复驻守唤醒监听（幂等；服务未跑则跳过） */
    private fun resumeStandbyWake() {
        if (!AssistantService.isRunning()) return
        try {
            startService(
                Intent(this, AssistantService::class.java).setAction(AssistantService.ACTION_RESUME_WAKE)
            )
        } catch (e: Exception) {
        }
    }

    /** 短提示音：提示用户可以开始说唤醒词（与服务同款） */
    private fun beepShort() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            Thread {
                Thread.sleep(400)
                try { tone.release() } catch (e: Exception) {}
            }.apply { isDaemon = true }.start()
        } catch (e: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        // 屏幕方向/主题即时刷新（从通用设置改方向返回本页时生效）
        ThemeEngine.apply(this)
    }

    override fun onDestroy() {
        // 录入中退出页面：兜底恢复驻守监听（线程结束也会恢复，双保险）
        if (enrolling) resumeStandbyWake()
        super.onDestroy()
    }

    private fun save() {
        Config.putS(Config.K_WAKE_MODE, wakeModeValues[spWakeMode.selectedItemPosition])
        Config.putS(Config.K_AGENT_NAME, etAgentName.text.toString().trim())
        Config.putS(Config.K_WAKE_KEYWORD, etKeyword.text.toString().trim())

        // 能量触发模式：RMS 阈值
        findViewById<EditText>(R.id.etThreshold).text.toString().toIntOrNull()?.let {
            Config.putI(Config.K_WAKE_THRESHOLD, if (it <= 0) 1200 else it)
        }

        // KWS 模式：命中阈值（0.1~0.9，非法输入回退 0.3）
        val kws = findViewById<EditText>(R.id.etKwsThreshold).text.toString().toFloatOrNull()
        Config.putS(
            Config.K_WAKE_KWS_THRESHOLD,
            if (kws == null || !kws.isFinite()) "0.3" else String.format(java.util.Locale.US, "%.2f", kws.coerceIn(0.1f, 0.9f))
        )

        // 唤醒应答间隔（100~3000，非法回退 500）
        val delayMs = findViewById<EditText>(R.id.etReplyDelay).text.toString().toIntOrNull()
        Config.putI(Config.K_WAKE_REPLY_DELAY, (delayMs ?: 500).coerceIn(100, 3000))

        // 启用的应答语音（预设 + 自定义合计至少一条，否则不保存退出）
        val checked = listOf(
            R.id.cbPhrase0 to 0, R.id.cbPhrase1 to 1, R.id.cbPhrase2 to 2,
            R.id.cbPhrase3 to 3, R.id.cbPhrase4 to 4, R.id.cbPhrase5 to 5
        ).filter { findViewById<CheckBox>(it.first).isChecked }.map { it.second }
        val customOn = Config.wakeCustomPhrases().count { it.second }
        if (checked.isEmpty() && customOn == 0) {
            Toast.makeText(this, "至少启用一条唤醒应答语音（预设或自定义）", Toast.LENGTH_SHORT).show()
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
