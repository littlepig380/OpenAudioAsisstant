package com.openaudio.assistant

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import android.widget.ArrayAdapter
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config

/**
 * 云端模型配置：ASR / LLM / TTS / 联网搜索 四段引擎选择与 Key。
 * 保存后无需重启服务——三段引擎每轮会话按当前配置创建，下一轮对话即生效。
 */
class CloudConfigActivity : BaseSettingsActivity() {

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

    private lateinit var spAsr: Spinner
    private lateinit var spLlm: Spinner
    private lateinit var spTts: Spinner
    private lateinit var spTtsVolVoice: Spinner
    private lateinit var spSearch: Spinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cloud_config)
        setupTopBar(getString(R.string.cloud_config_title))
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）

        // ---- ASR ----
        spAsr = findViewById(R.id.spAsr)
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
        spLlm = findViewById(R.id.spLlm)
        spLlm.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, llmOptions)
        spLlm.setSelection(llmValues.indexOf(Config.llmProvider).let { if (it < 0) 0 else it })
        findViewById<MaterialSwitch>(R.id.swArkSearch).apply {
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
        spTts = findViewById(R.id.spTts)
        spTts.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ttsOptions)
        spTts.setSelection(ttsValues.indexOf(Config.ttsProvider).let { if (it < 0) 0 else it })
        bindText(R.id.etTtsDsBaseUrl, Config.K_TTS_DS_BASE, "https://api.deepseek.com")
        bindText(R.id.etTtsDsKey, Config.K_TTS_DS_KEY)
        bindText(R.id.etTtsDsVoice, Config.K_TTS_DS_VOICE, "stella")
        bindText(R.id.etTtsVolKey, Config.K_TTS_VOL_KEY)
        spTtsVolVoice = findViewById(R.id.spTtsVolVoice)
        spTtsVolVoice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, volVoices.map { it.first })
        val curVoice = Config.s(Config.K_TTS_VOL_VOICE, "zh_female_tuanzi_uranus_bigtts")
        spTtsVolVoice.setSelection(volVoices.indexOfFirst { it.second == curVoice }.let { if (it < 0) 0 else it })

        // ---- 联网搜索 ----
        spSearch = findViewById(R.id.spSearch)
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

        // ---- Key 输入框「眼睛」：点右侧图标切换明文/密文，便于核对是否填对 ----
        listOf(
            R.id.etAsrDsKey, R.id.etAsrVolToken, R.id.etAsrOaKey,
            R.id.etLlmKey,
            R.id.etTtsDsKey, R.id.etTtsVolKey,
            R.id.etBochaKey, R.id.etTavilyKey, R.id.etBaiduKey,
            R.id.etVolcanoKey, R.id.etGoogleKey, R.id.etBraveKey
        ).forEach { bindEye(findViewById(it)) }

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
    }

    private fun save() {
        // 三段引擎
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

        // 搜索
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
        finish()   // 引擎按会话创建，下一轮对话自动生效，无需重启服务
    }

    override fun onResume() {
        super.onResume()
        // 屏幕方向/主题即时刷新（从通用设置改方向返回本页时生效）
        ThemeEngine.apply(this)
    }
}
