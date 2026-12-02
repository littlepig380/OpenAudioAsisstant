package com.openaudio.assistant

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.CloudConfigBackup
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

/**
 * 云端模型配置：ASR / LLM / TTS / 联网搜索 四段引擎选择与 Key。
 * 保存后无需重启服务；大模型配置用于下一次语音会话或文字请求。
 */
class CloudConfigActivity : BaseSettingsActivity() {

    private val exportCloud = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            try {
                val data = CloudConfigBackup.encode(currentCloudProfiles()).toByteArray(Charsets.UTF_8)
                require(data.size <= CloudConfigBackup.MAX_BYTES)
                Thread {
                    val result = runCatching {
                        val stream = contentResolver.openOutputStream(uri, "wt") ?: error("无法打开文件")
                        stream.use { it.write(data) }
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) Toast.makeText(this,
                            if (result.isSuccess) "配置已导出，请妥善保管文件" else "导出失败，请检查目标文件和存储空间",
                            Toast.LENGTH_LONG).show()
                    }
                }.start()
            } catch (_: Exception) {
                Toast.makeText(this, "导出失败，请检查目标文件和存储空间", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importCloud = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            Thread {
                val parsed = runCatching {
                    val stream = contentResolver.openInputStream(uri) ?: error("无法打开文件")
                    val data = stream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= CloudConfigBackup.MAX_BYTES) { "文件过大" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString()
                    CloudConfigBackup.decode(text)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    parsed.fold(onSuccess = { cloud -> confirmImport(cloud) }, onFailure = {
                        Toast.makeText(this, "导入失败：文件无效、不受支持或无法读取", Toast.LENGTH_LONG).show()
                    })
                }
            }.start()
        }
    }

    private val asrOptions = listOf("DeepSeek（推荐）", "火山引擎", "OpenAI 兼容（Whisper）")
    private val asrValues = listOf(Config.ASR_DEEPSEEK, Config.ASR_VOLCANO, Config.ASR_OPENAI)
    private val llmOptions = listOf(
        "OpenAI 兼容（DeepSeek / Kimi / GLM 等）",
        "火山方舟 Responses（豆包 seed，联网搜索内置）"
    )
    private val llmValues = listOf(Config.LLM_OPENAI, Config.LLM_ARK)
    private val reasoningValues = listOf("", "none", "minimal", "low", "medium", "high", "xhigh")
    private val reasoningOptions = listOf("默认（不指定）", "无（none）", "最少（minimal）", "低（low）", "中（medium）", "高（high）", "极高（xhigh）")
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
        "Brave Search（每月 $5 免费额度）",
        "DeepSeek Search API"
    )
    private val searchValues = listOf("off", "baidu", "baidu_agent", "bocha", "volcano", "tavily", "google", "brave", "deepseek")

    private lateinit var spAsr: Spinner
    private lateinit var spLlm: Spinner
    private lateinit var spLlmReasoning: Spinner
    private lateinit var btnLlmProfile: Button
    private lateinit var llmProfiles: MutableList<Config.LlmProfile>
    private var llmIndex = 0
    private var llmDataReadable = true
    private lateinit var spTts: Spinner
    private lateinit var spTtsVolVoice: Spinner
    private lateinit var spSearch: Spinner
    private lateinit var asrProfiles: ServiceEditor
    private lateinit var ttsProfiles: ServiceEditor
    private lateinit var searchProfiles: ServiceEditor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cloud_config)
        setupTopBar(getString(R.string.cloud_config_title))
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）

        findViewById<MaterialSwitch>(R.id.swQuick).isChecked = Config.quickEnabled()
        findViewById<Spinner>(R.id.spWeatherProvider).apply {
            adapter = ArrayAdapter(this@CloudConfigActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Open-Meteo（默认 · 免注册免 Key）", "和风天气（国内精度 · 需配 Key）"))
            setSelection(if (Config.s(Config.K_WEATHER_PROVIDER) == "qweather") 1 else 0)
        }
        bindText(R.id.etQuickWeatherKey, Config.K_QUICK_WEATHER_KEY)
        bindText(R.id.etQuickWeatherHost, Config.K_QUICK_WEATHER_HOST)
        bindText(R.id.etQuickWeatherCity, Config.K_QUICK_WEATHER_CITY)

        // ---- ASR ----
        spAsr = findViewById(R.id.spAsr)
        spAsr.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, asrOptions)
        asrProfiles = ServiceEditor("asr", asrValues, asrOptions, spAsr, R.id.btnAsrProfile,
            R.id.btnAsrAdd, R.id.btnAsrDelete, R.id.etAsrName, mapOf(
                Config.K_ASR_DS_BASE to R.id.etAsrDsBaseUrl, Config.K_ASR_DS_KEY to R.id.etAsrDsKey,
                Config.K_ASR_VOL_APPID to R.id.etAsrVolAppId, Config.K_ASR_VOL_TOKEN to R.id.etAsrVolToken,
                Config.K_ASR_OA_BASE to R.id.etAsrOaBaseUrl, Config.K_ASR_OA_KEY to R.id.etAsrOaKey,
                Config.K_ASR_OA_MODEL to R.id.etAsrOaModel), savedInstanceState) { provider ->
            visible(R.id.groupAsrDs, provider == Config.ASR_DEEPSEEK)
            visible(R.id.groupAsrVol, provider == Config.ASR_VOLCANO)
            visible(R.id.groupAsrOa, provider == Config.ASR_OPENAI)
        }
        // ---- LLM ----
        setupLlm(savedInstanceState)

        // 模型名选择：从服务拉取可用模型列表（LLM 按引擎分流）
        findViewById<Button>(R.id.btnLlmPick).setOnClickListener {
            val key = findViewById<EditText>(R.id.etLlmKey).text.toString().trim()
            val target = findViewById<EditText>(R.id.etLlmModel)
            val id = llmProfiles[llmIndex].id
            val provider = llmValues[spLlm.selectedItemPosition]
            val enteredUrl = findViewById<EditText>(R.id.etLlmBaseUrl).text.toString().trim()
            val enteredModel = target.text.toString()
            val url = if (provider == Config.LLM_ARK) "https://ark.cn-beijing.volces.com/api/v3" else enteredUrl
            pickModel(target, url, key, if (provider == Config.LLM_ARK) "LLM" else null) {
                llmProfiles[llmIndex].id == id && llmValues[spLlm.selectedItemPosition] == provider &&
                    findViewById<EditText>(R.id.etLlmBaseUrl).text.toString().trim() == enteredUrl &&
                    findViewById<EditText>(R.id.etLlmKey).text.toString().trim() == key &&
                    target.text.toString() == enteredModel
            }
        }
        findViewById<Button>(R.id.btnAsrOaPick).setOnClickListener {
            val id = asrProfiles.currentId()
            val url = findViewById<EditText>(R.id.etAsrOaBaseUrl).text.toString().trim()
            val key = findViewById<EditText>(R.id.etAsrOaKey).text.toString().trim()
            val model = findViewById<EditText>(R.id.etAsrOaModel)
            val original = model.text.toString()
            pickModel(model, url, key, null) {
                asrProfiles.currentId() == id && spAsr.selectedItemPosition == asrValues.indexOf(Config.ASR_OPENAI) &&
                    findViewById<EditText>(R.id.etAsrOaBaseUrl).text.toString().trim() == url &&
                    findViewById<EditText>(R.id.etAsrOaKey).text.toString().trim() == key && model.text.toString() == original
            }
        }

        // ---- TTS ----
        spTts = findViewById(R.id.spTts)
        spTts.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ttsOptions)
        spTtsVolVoice = findViewById(R.id.spTtsVolVoice)
        spTtsVolVoice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, volVoices.map { it.first })
        ttsProfiles = ServiceEditor("tts", ttsValues, ttsOptions, spTts, R.id.btnTtsProfile,
            R.id.btnTtsAdd, R.id.btnTtsDelete, R.id.etTtsName, mapOf(
                Config.K_TTS_DS_BASE to R.id.etTtsDsBaseUrl, Config.K_TTS_DS_KEY to R.id.etTtsDsKey,
                Config.K_TTS_DS_VOICE to R.id.etTtsDsVoice, Config.K_TTS_VOL_KEY to R.id.etTtsVolKey), savedInstanceState) { provider ->
            visible(R.id.groupTtsDs, provider == Config.TTS_DEEPSEEK)
            visible(R.id.groupTtsVol, provider == Config.TTS_VOLCANO)
        }

        // ---- 联网搜索 ----
        spSearch = findViewById(R.id.spSearch)
        spSearch.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, searchOptions)
        searchProfiles = ServiceEditor("search", searchValues, searchOptions, spSearch, R.id.btnSearchProfile,
            R.id.btnSearchAdd, R.id.btnSearchDelete, R.id.etSearchName, mapOf(
                Config.K_SEARCH_BOCHA_KEY to R.id.etBochaKey, Config.K_SEARCH_TAVILY_KEY to R.id.etTavilyKey,
                Config.K_SEARCH_BAIDU_KEY to R.id.etBaiduKey, Config.K_SEARCH_BAIDU_MODEL to R.id.etBaiduModel,
                Config.K_SEARCH_VOLCANO_KEY to R.id.etVolcanoKey, Config.K_SEARCH_VOLCANO_BOT to R.id.etVolcanoBot,
                Config.K_SEARCH_GOOGLE_KEY to R.id.etGoogleKey, Config.K_SEARCH_GOOGLE_CX to R.id.etGoogleCx,
                Config.K_SEARCH_BRAVE_KEY to R.id.etBraveKey, Config.K_SEARCH_DEEPSEEK_KEY to R.id.etSearchDeepSeekKey), savedInstanceState) { provider ->
            visible(R.id.groupSearchBocha, provider == "bocha")
            visible(R.id.groupSearchTavily, provider == "tavily")
            visible(R.id.groupSearchBaidu, provider == "baidu" || provider == "baidu_agent")
            visible(R.id.groupSearchBaiduModel, provider == "baidu_agent")
            visible(R.id.groupSearchVol, provider == "volcano")
            visible(R.id.groupSearchGoogle, provider == "google")
            visible(R.id.groupSearchBrave, provider == "brave")
            visible(R.id.groupSearchDeepSeek, provider == "deepseek")
        }

        // ---- Key 输入框「眼睛」：点右侧图标切换明文/密文，便于核对是否填对 ----
        listOf(
            R.id.etAsrDsKey, R.id.etAsrVolToken, R.id.etAsrOaKey,
            R.id.etLlmKey,
            R.id.etTtsDsKey, R.id.etTtsVolKey,
            R.id.etBochaKey, R.id.etTavilyKey, R.id.etBaiduKey,
            R.id.etVolcanoKey, R.id.etGoogleKey, R.id.etBraveKey, R.id.etSearchDeepSeekKey, R.id.etQuickWeatherKey
        ).forEach { bindEye(findViewById(it)) }

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
        findViewById<Button>(R.id.btnCloudExport).setOnClickListener {
            if (!llmDataReadable || !asrProfiles.readable || !ttsProfiles.readable || !searchProfiles.readable) {
                Toast.makeText(this, "配置无法读取，不能导出", Toast.LENGTH_LONG).show()
            } else exportCloud.launch("openaudio-cloud-config.json")
        }
        findViewById<Button>(R.id.btnCloudImport).setOnClickListener {
            importCloud.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
    }

    private fun currentCloudProfiles(): Config.CloudProfiles {
        captureLlmProfile()
        return Config.CloudProfiles(llmProfiles.toList(), llmProfiles[llmIndex].id,
            asrProfiles.snapshot(), ttsProfiles.snapshot(), searchProfiles.snapshot(), currentQuickSettings())
    }

    private fun currentQuickSettings(): Config.QuickSettings = Config.QuickSettings(
        findViewById<MaterialSwitch>(R.id.swQuick).isChecked,
        if (findViewById<Spinner>(R.id.spWeatherProvider).selectedItemPosition == 1) "qweather" else "openmeteo",
        findViewById<EditText>(R.id.etQuickWeatherKey).text.toString().trim(),
        findViewById<EditText>(R.id.etQuickWeatherHost).text.toString().trim(),
        findViewById<EditText>(R.id.etQuickWeatherCity).text.toString().trim())

    private fun confirmImport(cloud: Config.CloudProfiles) {
        AlertDialog.Builder(this).setTitle("导入云端配置")
            .setMessage("文件包含语音识别 ${cloud.asr.profiles.size}、大模型 ${cloud.llm.size}、语音合成 ${cloud.tts.profiles.size}、搜索 ${cloud.search.profiles.size} 个服务。" +
                if (cloud.quick != null) "导入将替换这些模块和快速回答的已保存配置及未保存的修改。" else
                    "这是旧版文件，不含快速回答；导入将替换上述模块，并保留本机已保存的快速回答配置，未保存的修改会丢失。")
            .setNegativeButton("取消", null).setPositiveButton("导入并替换") { _, _ ->
                try {
                    if (Config.saveCloudProfiles(cloud)) {
                        Toast.makeText(this, "云端配置已导入", Toast.LENGTH_LONG).show()
                        finish()
                    } else {
                        Toast.makeText(this, "配置写入磁盘失败，请检查存储空间后重试", Toast.LENGTH_LONG).show()
                    }
                } catch (_: Exception) {
                    Toast.makeText(this, "导入失败，请重试", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun visible(id: Int, show: Boolean) {
        findViewById<View>(id).visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun observeSelection(spinner: Spinner, changed: (Int) -> Unit) {
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = changed(position)
        }
    }

    private inner class ServiceEditor(
        private val section: String, private val values: List<String>, private val names: List<String>,
        private val spinner: Spinner, profileButtonId: Int, addId: Int, deleteId: Int,
        nameId: Int, private val inputs: Map<String, Int>, state: Bundle?,
        private val showProvider: (String) -> Unit
    ) {
        private val button = findViewById<Button>(profileButtonId)
        private val name = findViewById<EditText>(nameId)
        var readable = true
            private set
        private var profiles: MutableList<Config.ServiceProfile>
        private var index: Int

        init {
            (inputs.values + nameId + spinner.id).forEach { findViewById<View>(it).isSaveEnabled = false }
            if (section == "tts") spTtsVolVoice.isSaveEnabled = false
            val saved = runCatching { Config.serviceProfiles(section, values, names) }.getOrElse {
                readable = false
                listOf(Config.ServiceProfile("unreadable", "配置无法读取", values.first(), Config.serviceKeys(section))) to "unreadable"
            }
            @Suppress("DEPRECATION", "UNCHECKED_CAST")
            val drafts = state?.getSerializable("$section.drafts") as? ArrayList<Config.ServiceProfile>
            profiles = (drafts?.takeIf { it.isNotEmpty() } ?: saved.first).toMutableList()
            val selected = state?.getString("$section.selected") ?: saved.second
            index = profiles.indexOfFirst { it.id == selected }.coerceAtLeast(0)
            observeSelection(spinner) { position -> values.getOrNull(position)?.let(showProvider) }
            show()
            button.setOnClickListener {
                capture()
                AlertDialog.Builder(this@CloudConfigActivity).setTitle("选择服务配置")
                    .setSingleChoiceItems(profiles.map { it.name }.toTypedArray(), index) { dialog, position ->
                        if (position != index) { index = position; show() }
                        dialog.dismiss()
                    }.setNegativeButton("取消", null).show()
            }
            findViewById<Button>(addId).setOnClickListener {
                capture()
                profiles.add(Config.ServiceProfile(UUID.randomUUID().toString(), "新服务 ${profiles.size + 1}",
                    values.first(), Config.serviceKeys(section)))
                index = profiles.lastIndex
                show()
            }
            findViewById<Button>(deleteId).setOnClickListener {
                if (profiles.size == 1) Toast.makeText(this@CloudConfigActivity, "请至少保留一个服务配置", Toast.LENGTH_SHORT).show()
                else AlertDialog.Builder(this@CloudConfigActivity).setTitle("删除服务配置")
                    .setMessage("删除当前服务及其配置？点击页面右上角保存后生效。")
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                        profiles.removeAt(index)
                        index = index.coerceAtMost(profiles.lastIndex)
                        show()
                    }.show()
            }
            if (!readable) {
                findViewById<Button>(R.id.btnSave).isEnabled = false
                AlertDialog.Builder(this@CloudConfigActivity).setTitle("服务配置无法读取")
                    .setMessage("已保留原始配置，暂时无法保存设置。请先备份应用数据并排查配置损坏问题。")
                    .setPositiveButton("知道了", null).show()
            }
        }

        fun currentId(): String = profiles[index].id

        fun snapshot(): Config.ServiceProfiles {
            check(readable)
            capture()
            return Config.ServiceProfiles(profiles.toList(), currentId())
        }

        private fun capture() {
            val old = profiles[index]
            val fields = old.fields.toMutableMap()
            inputs.forEach { (key, id) -> fields[key] = findViewById<EditText>(id).text.toString().trim() }
            if (section == "tts") fields[Config.K_TTS_VOL_VOICE] = volVoices[spTtsVolVoice.selectedItemPosition.coerceAtLeast(0)].second
            profiles[index] = old.copy(name = name.text.toString().trim().ifEmpty { "服务 ${index + 1}" },
                provider = values.getOrElse(spinner.selectedItemPosition) { old.provider }, fields = fields)
            updateButton()
        }

        private fun show() {
            val profile = profiles[index]
            name.setText(profile.name)
            inputs.forEach { (key, id) -> findViewById<EditText>(id).setText(profile.fields[key].orEmpty()) }
            if (section == "tts") {
                val voice = profile.fields[Config.K_TTS_VOL_VOICE]
                spTtsVolVoice.setSelection(volVoices.indexOfFirst { it.second == voice }.coerceAtLeast(0))
            }
            spinner.setSelection(values.indexOf(profile.provider).coerceAtLeast(0))
            showProvider(profile.provider)
            updateButton()
        }

        private fun updateButton() { button.text = "${profiles[index].name}（${index + 1}/${profiles.size}） ▾" }
        fun saveDraft(out: Bundle) {
            capture()
            out.putSerializable("$section.drafts", ArrayList(profiles))
            out.putString("$section.selected", currentId())
        }
        fun save() {
            check(readable)
            capture()
            Config.saveServiceProfiles(section, profiles, currentId())
        }
    }

    private fun setupLlm(state: Bundle?) {
        spLlm = findViewById(R.id.spLlm)
        spLlmReasoning = findViewById(R.id.spLlmReasoning)
        btnLlmProfile = findViewById(R.id.btnLlmProfile)
        // 草稿统一由 Activity 保存，避免系统恢复单个控件时覆盖其他服务的草稿。
        listOf(R.id.spLlm, R.id.spLlmReasoning, R.id.etLlmName, R.id.etLlmBaseUrl,
            R.id.etLlmKey, R.id.etLlmModel, R.id.swArkSearch).forEach {
            findViewById<View>(it).isSaveEnabled = false
        }
        llmDataReadable = Config.llmProfilesReadable()
        @Suppress("DEPRECATION", "UNCHECKED_CAST")
        val restored = state?.getSerializable("llm.drafts") as? ArrayList<Config.LlmProfile>
        llmProfiles = (restored?.takeIf { it.isNotEmpty() } ?: if (llmDataReadable)
            Config.llmProfiles() else listOf(Config.activeLlmProfile())).toMutableList()
        val selectedId = state?.getString("llm.selected") ?: Config.activeLlmProfileId()
        llmIndex = llmProfiles.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        spLlm.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, llmOptions)
        spLlmReasoning.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, reasoningOptions)
        observeSelection(spLlm) { position ->
            visible(R.id.groupLlmArk, llmValues.getOrNull(position) == Config.LLM_ARK)
            visible(R.id.groupLlmOpenai, llmValues.getOrNull(position) == Config.LLM_OPENAI)
        }
        showLlmProfile()
        btnLlmProfile.setOnClickListener {
            captureLlmProfile()
            AlertDialog.Builder(this)
                .setTitle("选择大模型服务")
                .setSingleChoiceItems(llmProfiles.map { it.name }.toTypedArray(), llmIndex) { dialog, position ->
                    if (position != llmIndex) {
                        llmIndex = position
                        showLlmProfile()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        findViewById<Button>(R.id.btnLlmAdd).setOnClickListener {
            captureLlmProfile()
            llmProfiles.add(Config.LlmProfile(UUID.randomUUID().toString(), "新服务 ${llmProfiles.size + 1}",
                Config.LLM_OPENAI, "", "", "", true))
            llmIndex = llmProfiles.lastIndex
            showLlmProfile()
        }
        findViewById<Button>(R.id.btnLlmDelete).setOnClickListener {
            if (llmProfiles.size == 1) {
                Toast.makeText(this, "请至少保留一个服务配置", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this).setTitle("删除服务配置")
                    .setMessage("删除当前服务及其保存的 Key？点击页面右上角保存后生效。")
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                        llmProfiles.removeAt(llmIndex)
                        llmIndex = llmIndex.coerceAtMost(llmProfiles.lastIndex)
                        showLlmProfile()
                    }.show()
            }
        }
        if (!llmDataReadable) {
            findViewById<Button>(R.id.btnSave).isEnabled = false
            AlertDialog.Builder(this).setTitle("大模型配置无法读取")
                .setMessage("已保留原始配置，暂时无法保存设置。请先备份应用数据并排查配置损坏问题。")
                .setPositiveButton("知道了", null).show()
        }
    }

    private fun captureLlmProfile() {
        val previous = llmProfiles[llmIndex]
        fun input(id: Int) = findViewById<EditText>(id).text.toString().trim()
        llmProfiles[llmIndex] = previous.copy(name = input(R.id.etLlmName).ifEmpty { "服务 ${llmIndex + 1}" },
            provider = llmValues[spLlm.selectedItemPosition], baseUrl = input(R.id.etLlmBaseUrl),
            key = input(R.id.etLlmKey), model = input(R.id.etLlmModel),
            arkSearch = findViewById<MaterialSwitch>(R.id.swArkSearch).isChecked,
            reasoningEffort = reasoningValues.getOrElse(spLlmReasoning.selectedItemPosition) { "" })
        updateLlmProfileButton()
    }

    private fun showLlmProfile() {
        val profile = llmProfiles[llmIndex]
        findViewById<EditText>(R.id.etLlmName).setText(profile.name)
        findViewById<EditText>(R.id.etLlmBaseUrl).setText(profile.baseUrl)
        findViewById<EditText>(R.id.etLlmKey).setText(profile.key)
        findViewById<EditText>(R.id.etLlmModel).setText(profile.model)
        findViewById<MaterialSwitch>(R.id.swArkSearch).isChecked = profile.arkSearch
        spLlm.setSelection(llmValues.indexOf(profile.provider).coerceAtLeast(0))
        spLlmReasoning.setSelection(reasoningValues.indexOf(profile.reasoningEffort).coerceAtLeast(0))
        visible(R.id.groupLlmArk, profile.provider == Config.LLM_ARK)
        visible(R.id.groupLlmOpenai, profile.provider == Config.LLM_OPENAI)
        updateLlmProfileButton()
    }

    private fun updateLlmProfileButton() {
        btnLlmProfile.text = "${llmProfiles[llmIndex].name}（${llmIndex + 1}/${llmProfiles.size}） ▾"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::llmProfiles.isInitialized) {
            captureLlmProfile()
            outState.putSerializable("llm.drafts", ArrayList(llmProfiles))
            outState.putString("llm.selected", llmProfiles[llmIndex].id)
        }
        if (::asrProfiles.isInitialized) asrProfiles.saveDraft(outState)
        if (::ttsProfiles.isInitialized) ttsProfiles.saveDraft(outState)
        if (::searchProfiles.isInitialized) searchProfiles.saveDraft(outState)
        super.onSaveInstanceState(outState)
    }

    private fun save() {
        if (!llmDataReadable) return
        if (Config.saveCloudProfiles(currentCloudProfiles())) {
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
        } else Toast.makeText(this, "配置写入磁盘失败，请检查存储空间后重试", Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        // 屏幕方向/主题即时刷新（从通用设置改方向返回本页时生效）
        ThemeEngine.apply(this)
    }
}
