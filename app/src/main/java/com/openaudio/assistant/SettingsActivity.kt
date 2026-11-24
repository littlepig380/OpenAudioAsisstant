package com.openaudio.assistant

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.KeywordsGen
import com.openaudio.assistant.providers.Http
import com.openaudio.assistant.service.AssistantService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * 引擎与功能设置：
 *  - 三段（ASR/LLM/TTS）独立选择云厂商
 *  - 中文唤醒词（KWS，可任意设置，带拼音预览）
 *  - 联网搜索（博查 / Tavily）
 */
class SettingsActivity : AppCompatActivity() {

    private val asrOptions = listOf("DeepSeek（推荐）", "火山引擎", "OpenAI 兼容（Whisper）")
    private val asrValues = listOf(Config.ASR_DEEPSEEK, Config.ASR_VOLCANO, Config.ASR_OPENAI)
    private val llmOptions = listOf(
        "OpenAI 兼容（DeepSeek / Kimi / GLM 等）",
        "火山方舟 Responses（豆包 seed，联网搜索内置）"
    )
    private val llmValues = listOf(Config.LLM_OPENAI, Config.LLM_ARK)
    private val ttsOptions = listOf("系统 TTS（免费离线）", "DeepSeek", "火山引擎·豆包语音（默认推荐）")
    private val ttsValues = listOf(Config.TTS_SYSTEM, Config.TTS_DEEPSEEK, Config.TTS_VOLCANO)

    /** 火山豆包语音·可选音色（显示名 → voice_type；2.0 用 uranus，灿灿 1.0 用 mars） */
    private val volVoices = listOf(
        "团子·女·豆包同款（2.0）" to "zh_female_tuanzi_uranus_bigtts",
        "小何·女·支持多方言（2.0）" to "zh_female_xiaohe_uranus_bigtts",
        "Vivi·女·多语种方言（2.0）" to "zh_female_vv_uranus_bigtts",
        "知性灿灿·女（2.0）" to "zh_female_cancan_uranus_bigtts",
        "清新女声·女（2.0）" to "zh_female_qingxinnvsheng_uranus_bigtts",
        "甜美小源·女（2.0）" to "zh_female_tianmeixiaoyuan_uranus_bigtts",
        "爽快思思·女（2.0）" to "zh_female_shuangkuaisisi_uranus_bigtts",
        "邻家女孩·女（2.0）" to "zh_female_linjianvhai_uranus_bigtts",
        "温柔妈妈·女（2.0）" to "zh_female_wenroumama_uranus_bigtts",
        "高冷御姐·女（2.0）" to "zh_female_gaolengyujie_uranus_bigtts",
        "云舟·男（2.0）" to "zh_male_m191_uranus_bigtts",
        "小天·男（2.0）" to "zh_male_taocheng_uranus_bigtts",
        "儒雅青年·男（2.0）" to "zh_male_ruyaqingnian_uranus_bigtts",
        "活力小哥·男（2.0）" to "zh_male_huolixiaoge_uranus_bigtts",
        "阳光青年·男（2.0）" to "zh_male_yangguangqingnian_uranus_bigtts",
        "灿灿·女·经典（1.0）" to "zh_female_cancan_mars_bigtts"
    )
    private val wakeModeOptions = listOf("唤醒词模式（说出唤醒词才醒，推荐）", "声音触发模式（任何持续声音唤醒）")
    private val wakeModeValues = listOf("kws", "energy")
    private val searchOptions = listOf(
        "关闭",
        "百度千帆·百度搜索（1500 次/月免费，原始结果）",
        "百度千帆·智能搜索生成（100 次/天免费，搜索+AI总结）",
        "博查 Web Search（国内直连，注册送 1000 次）",
        "火山引擎·联网搜索（方舟 Bot，需 Bot ID）",
        "Tavily（国际，1000 次/月免费）",
        "Google CSE（100 次/天免费，2027-01 停服）",
        "Brave Search（每月 $5 免费额度）"
    )
    private val searchValues = listOf("off", "baidu", "baidu_agent", "bocha", "volcano", "tavily", "google", "brave")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        title = getString(R.string.settings_title)

        // ---- ASR ----
        val spAsr = findViewById<Spinner>(R.id.spAsr)
        spAsr.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, asrOptions)
        spAsr.setSelection(asrValues.indexOf(Config.asrProvider).let { if (it < 0) 0 else it })
        bindText(R.id.etAsrDsBaseUrl, Config.K_ASR_DS_BASE, "https://api.deepseek.com")
        bindText(R.id.etAsrDsKey, Config.K_ASR_DS_KEY)
        bindText(R.id.etAsrVolAppId, Config.K_ASR_VOL_APPID, "volc.seedasr.sauc.duration")
        bindText(R.id.etAsrVolToken, Config.K_ASR_VOL_TOKEN)
        bindText(R.id.etAsrOaBaseUrl, Config.K_ASR_OA_BASE, "https://api.openai.com/v1")
        bindText(R.id.etAsrOaKey, Config.K_ASR_OA_KEY)
        bindText(R.id.etAsrOaModel, Config.K_ASR_OA_MODEL, "whisper-1")

        // ---- LLM ----
        val spLlm = findViewById<Spinner>(R.id.spLlm)
        spLlm.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, llmOptions)
        spLlm.setSelection(llmValues.indexOf(Config.llmProvider).let { if (it < 0) 0 else it })
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swArkSearch).apply {
            isChecked = Config.arkSearchEnabled
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_LLM_ARK_SEARCH, c) }
        }
        bindText(R.id.etLlmBaseUrl, Config.K_LLM_BASE, "https://api.deepseek.com/v1")
        bindText(R.id.etLlmKey, Config.K_LLM_KEY)
        bindText(R.id.etLlmModel, Config.K_LLM_MODEL, "deepseek-flash")

        // 模型名选择：从服务拉取可用模型列表（LLM 按引擎分流）
        findViewById<Button>(R.id.btnLlmPick).setOnClickListener {
            val key = findViewById<EditText>(R.id.etLlmKey).text.toString().trim()
            val target = findViewById<EditText>(R.id.etLlmModel)
            if (llmValues[spLlm.selectedItemPosition] == Config.LLM_ARK) {
                pickModel(target, "https://ark.cn-beijing.volces.com/api/v3", key, "LLM")
            } else {
                pickModel(target, findViewById<EditText>(R.id.etLlmBaseUrl).text.toString().trim(), key, null)
            }
        }
        findViewById<Button>(R.id.btnAsrOaPick).setOnClickListener {
            pickModel(
                findViewById(R.id.etAsrOaModel),
                findViewById<EditText>(R.id.etAsrOaBaseUrl).text.toString().trim(),
                findViewById<EditText>(R.id.etAsrOaKey).text.toString().trim(),
                null
            )
        }

        // ---- TTS ----
        val spTts = findViewById<Spinner>(R.id.spTts)
        spTts.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ttsOptions)
        spTts.setSelection(ttsValues.indexOf(Config.ttsProvider).let { if (it < 0) 0 else it })
        bindText(R.id.etTtsDsBaseUrl, Config.K_TTS_DS_BASE, "https://api.deepseek.com")
        bindText(R.id.etTtsDsKey, Config.K_TTS_DS_KEY)
        bindText(R.id.etTtsDsVoice, Config.K_TTS_DS_VOICE, "stella")
        bindText(R.id.etTtsVolKey, Config.K_TTS_VOL_KEY)
        val spTtsVolVoice = findViewById<Spinner>(R.id.spTtsVolVoice)
        spTtsVolVoice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, volVoices.map { it.first })
        val curVoice = Config.s(Config.K_TTS_VOL_VOICE, "zh_female_tuanzi_uranus_bigtts")
        spTtsVolVoice.setSelection(volVoices.indexOfFirst { it.second == curVoice }.let { if (it < 0) 0 else it })

        // ---- 唤醒 ----
        val spWakeMode = findViewById<Spinner>(R.id.spWakeMode)
        spWakeMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, wakeModeOptions)
        spWakeMode.setSelection(wakeModeValues.indexOf(Config.wakeMode).let { if (it < 0) 0 else it })

        val etKeyword = findViewById<EditText>(R.id.etKeyword)
        etKeyword.setText(Config.s(Config.K_WAKE_KEYWORD))
        val etAgentName = findViewById<EditText>(R.id.etAgentName)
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

        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swWake).apply {
            isChecked = Config.wakeEnabled
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_WAKE_ENABLED, c) }
        }
        findViewById<EditText>(R.id.etThreshold).apply {
            setText(if (Config.wakeThreshold != 0) Config.wakeThreshold.toString() else "1200")
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swBoot).apply {
            isChecked = Config.bootAutoStart
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_BOOT_AUTO, c) }
        }
        bindText(R.id.etManualCity, Config.K_LOCATION_MANUAL)

        // ---- 联网搜索 ----
        val spSearch = findViewById<Spinner>(R.id.spSearch)
        spSearch.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, searchOptions)
        spSearch.setSelection(searchValues.indexOf(Config.s(Config.K_SEARCH_PROVIDER, "off")).let { if (it < 0) 0 else it })
        bindText(R.id.etBochaKey, Config.K_SEARCH_BOCHA_KEY)
        bindText(R.id.etTavilyKey, Config.K_SEARCH_TAVILY_KEY)
        bindText(R.id.etBaiduKey, Config.K_SEARCH_BAIDU_KEY)
        bindText(R.id.etBaiduModel, Config.K_SEARCH_BAIDU_MODEL, "deepseek-v4-flash")
        bindText(R.id.etVolcanoKey, Config.K_SEARCH_VOLCANO_KEY)
        bindText(R.id.etVolcanoBot, Config.K_SEARCH_VOLCANO_BOT)
        bindText(R.id.etGoogleKey, Config.K_SEARCH_GOOGLE_KEY)
        bindText(R.id.etGoogleCx, Config.K_SEARCH_GOOGLE_CX)
        bindText(R.id.etBraveKey, Config.K_SEARCH_BRAVE_KEY)

        // ---- 记忆 ----
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swAutoExtract).apply {
            isChecked = Config.autoExtract
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_MEM_EXTRACT, c) }
        }

        // ---- 保存 ----
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            Config.putS(Config.K_ASR_PROVIDER, asrValues[spAsr.selectedItemPosition])
            Config.putS(Config.K_LLM_PROVIDER, llmValues[spLlm.selectedItemPosition])
            Config.putS(Config.K_TTS_PROVIDER, ttsValues[spTts.selectedItemPosition])
            saveText(R.id.etAsrDsBaseUrl, Config.K_ASR_DS_BASE)
            saveText(R.id.etAsrDsKey, Config.K_ASR_DS_KEY)
            saveText(R.id.etAsrVolAppId, Config.K_ASR_VOL_APPID)
            saveText(R.id.etAsrVolToken, Config.K_ASR_VOL_TOKEN)
            saveText(R.id.etAsrOaBaseUrl, Config.K_ASR_OA_BASE)
            saveText(R.id.etAsrOaKey, Config.K_ASR_OA_KEY)
            saveText(R.id.etAsrOaModel, Config.K_ASR_OA_MODEL)
            saveText(R.id.etLlmBaseUrl, Config.K_LLM_BASE)
            saveText(R.id.etLlmKey, Config.K_LLM_KEY)
            saveText(R.id.etLlmModel, Config.K_LLM_MODEL)
            saveText(R.id.etTtsDsBaseUrl, Config.K_TTS_DS_BASE)
            saveText(R.id.etTtsDsKey, Config.K_TTS_DS_KEY)
            saveText(R.id.etTtsDsVoice, Config.K_TTS_DS_VOICE)
            saveText(R.id.etTtsVolKey, Config.K_TTS_VOL_KEY)
            Config.putS(Config.K_TTS_VOL_VOICE, volVoices[spTtsVolVoice.selectedItemPosition].second)

            // 唤醒与搜索
            Config.putS(Config.K_WAKE_MODE, wakeModeValues[spWakeMode.selectedItemPosition])
            Config.putS(Config.K_AGENT_NAME, etAgentName.text.toString().trim())
            Config.putS(Config.K_WAKE_KEYWORD, etKeyword.text.toString().trim())
            findViewById<EditText>(R.id.etThreshold).text.toString().toIntOrNull()?.let {
                Config.putI(Config.K_WAKE_THRESHOLD, if (it <= 0) 1200 else it)
            }

            // 定位城市覆盖：非空则写透到定位缓存（region 清空，避免与旧缓存省份矛盾）；
            // 清空则清掉缓存城市，服务重启预取时立即用新数据源（pconline 国内库）重新定位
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
            Config.putS(Config.K_SEARCH_PROVIDER, searchValues[spSearch.selectedItemPosition])
            saveText(R.id.etBochaKey, Config.K_SEARCH_BOCHA_KEY)
            saveText(R.id.etTavilyKey, Config.K_SEARCH_TAVILY_KEY)
            saveText(R.id.etBaiduKey, Config.K_SEARCH_BAIDU_KEY)
            saveText(R.id.etBaiduModel, Config.K_SEARCH_BAIDU_MODEL)
            saveText(R.id.etVolcanoKey, Config.K_SEARCH_VOLCANO_KEY)
            saveText(R.id.etVolcanoBot, Config.K_SEARCH_VOLCANO_BOT)
            saveText(R.id.etGoogleKey, Config.K_SEARCH_GOOGLE_KEY)
            saveText(R.id.etGoogleCx, Config.K_SEARCH_GOOGLE_CX)
            saveText(R.id.etBraveKey, Config.K_SEARCH_BRAVE_KEY)

            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()

            // 服务在跑则重启，使唤醒词等立即生效
            if (AssistantService.isRunning()) {
                startService(
                    Intent(this, AssistantService::class.java)
                        .setAction(AssistantService.ACTION_RESTART)
                )
                Toast.makeText(this, "服务已重启，新唤醒词已生效", Toast.LENGTH_SHORT).show()
            }
            finish()
        }
    }

    private fun bindText(id: Int, key: String, def: String = "") {
        val et = findViewById<EditText>(id)
        et.setText(Config.s(key, def))
    }

    private fun saveText(id: Int, key: String) {
        val et = findViewById<EditText>(id)
        Config.putS(key, et.text.toString().trim())
    }

    /** 从 OpenAI 兼容 /models 端点拉取模型 id 列表；domainFilter 非空时只保留该 domain（方舟用） */
    private fun fetchModelIds(baseUrl: String, key: String, domainFilter: String?): List<String> = runBlocking {
        val url = baseUrl.trim().trimEnd('/') + "/models"
        val headers = if (key.isNotBlank()) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val text = Http.get(url, headers)
        val arr = JSONObject(text).optJSONArray("data")
            ?: throw com.openaudio.assistant.providers.HttpException(0, "响应无 data 字段：${text.take(120)}")
        val ids = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            if (domainFilter != null && m.optString("domain") != domainFilter) continue
            m.optString("id").takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        ids
    }

    /** 用当前输入框里的 Base URL + Key 拉模型列表，弹窗选择后回填目标输入框 */
    private fun pickModel(target: EditText, baseUrl: String, key: String, domainFilter: String?) {
        if (baseUrl.isBlank()) {
            Toast.makeText(this, "请先填写 Base URL", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在获取模型列表…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val models = fetchModelIds(baseUrl, key, domainFilter)
                runOnUiThread {
                    if (models.isEmpty()) {
                        Toast.makeText(this, "未获取到模型，请检查 Base URL / API Key", Toast.LENGTH_LONG).show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("选择模型（${models.size} 个可用）")
                            .setItems(models.toTypedArray()) { _, which ->
                                target.setText(models[which])
                            }
                            .show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "加载失败：${e.message?.take(150)}", Toast.LENGTH_LONG).show()
                }
            }
        }.apply { isDaemon = true }.start()
    }
}
