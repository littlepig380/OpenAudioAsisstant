package com.openaudio.assistant.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 全局配置（SharedPreferences 扁平键值存储）。
 *
 * 键名约定："section.item"，如 "asr.provider"、"llm.base_url"。
 * 三段引擎（ASR / LLM / TTS）各自独立配置，支持不同云厂商混搭。
 */
object Config {

    // ---- Provider 常量 ----
    const val ASR_DEEPSEEK = "deepseek"
    const val ASR_VOLCANO = "volcano"
    const val ASR_OPENAI = "openai"
    const val TTS_DEEPSEEK = "deepseek"
    const val TTS_VOLCANO = "volcano"
    const val TTS_SYSTEM = "system"

    // LLM 引擎（协议）
    const val LLM_OPENAI = "openai"   // OpenAI 兼容 /chat/completions
    const val LLM_ARK = "ark"         // 火山方舟 Responses API（联网内容插件内置）

    // ---- 键名 ----
    const val K_ASR_PROVIDER = "asr.provider"
    const val K_ASR_DS_BASE = "asr.deepseek.base_url"
    const val K_ASR_DS_KEY = "asr.deepseek.api_key"
    const val K_ASR_VOL_APPID = "asr.volcano.app_id"
    const val K_ASR_VOL_TOKEN = "asr.volcano.access_token"
    const val K_ASR_OA_BASE = "asr.openai.base_url"
    const val K_ASR_OA_KEY = "asr.openai.api_key"
    const val K_ASR_OA_MODEL = "asr.openai.model"

    const val K_LLM_BASE = "llm.base_url"
    const val K_LLM_KEY = "llm.api_key"
    const val K_LLM_MODEL = "llm.model"
    const val K_LLM_PROVIDER = "llm.provider"           // openai / ark
    const val K_LLM_ARK_SEARCH = "llm.ark.web_search"   // 方舟模式：是否挂联网内容插件工具
    private const val K_LLM_PROFILES = "llm.profiles.v1"
    private const val K_LLM_ACTIVE_PROFILE = "llm.profile.active"

    data class LlmProfile(val id: String, val name: String, val provider: String,
                          val baseUrl: String, val key: String, val model: String,
                          val arkSearch: Boolean, val reasoningEffort: String = "") : java.io.Serializable

    private fun parseLlmProfiles(values: Map<String, *>): List<LlmProfile> {
        val raw = values[K_LLM_PROFILES] as? String
        if (raw == null) return listOf(LlmProfile("legacy", "当前配置",
            values[K_LLM_PROVIDER] as? String ?: LLM_OPENAI,
            values[K_LLM_BASE] as? String ?: "https://api.deepseek.com/v1",
            values[K_LLM_KEY] as? String ?: "", values[K_LLM_MODEL] as? String ?: "deepseek-flash",
            values[K_LLM_ARK_SEARCH] as? Boolean ?: true))
        val array = org.json.JSONArray(raw)
        val result = (0 until array.length()).map { index ->
            val obj = array.getJSONObject(index)
            LlmProfile(obj.getString("id"), obj.getString("name"), obj.getString("provider"),
                obj.getString("baseUrl"), obj.getString("key"), obj.getString("model"), obj.optBoolean("arkSearch", true),
                obj.optString("reasoningEffort", ""))
        }
        require(result.isNotEmpty() && result.map { it.id }.distinct().size == result.size)
        return result
    }

    fun llmProfilesReadable(): Boolean = runCatching { parseLlmProfiles(prefs.all) }.isSuccess
    fun llmProfiles(): List<LlmProfile> = parseLlmProfiles(prefs.all)
    fun activeLlmProfileId(): String = s(K_LLM_ACTIVE_PROFILE, "legacy")

    fun activeLlmProfile(): LlmProfile {
        val values = prefs.all
        // 损坏时保留原配置数据，运行时使用最后一次同步的旧字段。
        val profiles = runCatching { parseLlmProfiles(values) }.getOrElse {
            parseLlmProfiles(values.filterKeys { it != K_LLM_PROFILES })
        }
        return profiles.firstOrNull { it.id == (values[K_LLM_ACTIVE_PROFILE] as? String ?: "legacy") } ?: profiles.first()
    }

    /** 一次写入全部配置和生效配置，避免对话读取到不同服务的 URL、Key、模型混合。 */
    fun saveLlmProfiles(profiles: List<LlmProfile>, activeId: String) {
        val edit = prefs.edit()
        writeLlmProfiles(edit, profiles, activeId)
        edit.apply()
    }

    private fun writeLlmProfiles(edit: SharedPreferences.Editor, profiles: List<LlmProfile>, activeId: String) {
        require(profiles.isNotEmpty())
        val active = profiles.first { it.id == activeId }
        val json = org.json.JSONArray()
        profiles.forEach { p -> json.put(org.json.JSONObject().apply {
            put("id", p.id); put("name", p.name); put("provider", p.provider)
            put("baseUrl", p.baseUrl); put("key", p.key); put("model", p.model); put("arkSearch", p.arkSearch)
            put("reasoningEffort", p.reasoningEffort)
        }) }
        edit.putString(K_LLM_PROFILES, json.toString()).putString(K_LLM_ACTIVE_PROFILE, active.id)
            .putString(K_LLM_PROVIDER, active.provider).putString(K_LLM_BASE, active.baseUrl)
            .putString(K_LLM_KEY, active.key).putString(K_LLM_MODEL, active.model)
            .putBoolean(K_LLM_ARK_SEARCH, active.arkSearch)
    }

    /** ASR、TTS 和搜索配置各自独立；字段键仍与原有调用方兼容。 */
    data class ServiceProfile(val id: String, val name: String, val provider: String,
                              val fields: Map<String, String>) : java.io.Serializable

    fun serviceKeys(section: String): Map<String, String> = when (section) {
        "asr" -> linkedMapOf(K_ASR_DS_BASE to "https://api.deepseek.com", K_ASR_DS_KEY to "",
            K_ASR_VOL_APPID to "volc.seedasr.sauc.duration", K_ASR_VOL_TOKEN to "",
            K_ASR_OA_BASE to "https://api.openai.com/v1", K_ASR_OA_KEY to "", K_ASR_OA_MODEL to "whisper-1")
        "tts" -> linkedMapOf(K_TTS_DS_BASE to "https://api.deepseek.com", K_TTS_DS_KEY to "",
            K_TTS_DS_VOICE to "stella", K_TTS_VOL_KEY to "", K_TTS_VOL_APPID to "", K_TTS_VOL_TOKEN to "",
            K_TTS_VOL_VOICE to "zh_female_tuanzi_uranus_bigtts")
        "search" -> linkedMapOf(K_SEARCH_BOCHA_KEY to "", K_SEARCH_TAVILY_KEY to "", K_SEARCH_BAIDU_KEY to "",
            K_SEARCH_BAIDU_MODEL to "deepseek-v4-flash", K_SEARCH_VOLCANO_KEY to "", K_SEARCH_VOLCANO_BOT to "",
            K_SEARCH_GOOGLE_KEY to "", K_SEARCH_GOOGLE_CX to "", K_SEARCH_BRAVE_KEY to "", K_SEARCH_DEEPSEEK_KEY to "")
        else -> error("未知服务类型")
    }

    private fun serviceProviderKey(section: String) = when (section) {
        "asr" -> K_ASR_PROVIDER
        "tts" -> K_TTS_PROVIDER
        "search" -> K_SEARCH_PROVIDER
        else -> error("未知服务类型")
    }

    fun serviceProfiles(section: String, providers: List<String>, names: List<String>): Pair<List<ServiceProfile>, String> {
        val values = prefs.all
        val raw = values["$section.profiles.v1"] as? String
        if (raw == null) {
            val fields = serviceKeys(section).mapValues { (key, default) -> values[key] as? String ?: default }
            val selected = values[serviceProviderKey(section)] as? String ?: when (section) {
                "asr" -> ASR_DEEPSEEK
                "tts" -> TTS_VOLCANO
                else -> "off"
            }
            val profiles = providers.mapIndexed { index, provider -> ServiceProfile("legacy-$provider", names[index], provider, fields) }
            return profiles to (profiles.firstOrNull { it.provider == selected } ?: profiles.first()).id
        }
        val array = org.json.JSONArray(raw)
        val profiles = (0 until array.length()).map { index ->
            val obj = array.getJSONObject(index)
            val jsonFields = obj.getJSONObject("fields")
            val fields = serviceKeys(section).mapValues { (key, default) -> jsonFields.optString(key, default) }
            ServiceProfile(obj.getString("id"), obj.getString("name"), obj.getString("provider"), fields)
        }.toMutableList()
        require(profiles.isNotEmpty() && profiles.map { it.id }.distinct().size == profiles.size &&
            profiles.all { it.provider in providers })
        // 旧版已保存的搜索列表不会自动包含后来新增的供应商，只迁移一次。
        // 保存后记录迁移状态，避免用户主动删除后又自动出现。
        if (section == "search" && values["search.deepseek.profile_migrated"] != true &&
            profiles.none { it.provider == "deepseek" }) {
            val position = providers.indexOf("deepseek")
            if (position >= 0) {
                val id = java.util.UUID.randomUUID().toString()
                profiles.add(ServiceProfile(id, names[position], "deepseek", serviceKeys(section)))
            }
        }
        val active = values["$section.profile.active"] as? String
        return profiles to (profiles.firstOrNull { it.id == active } ?: profiles.first()).id
    }

    fun saveServiceProfiles(section: String, profiles: List<ServiceProfile>, activeId: String) {
        val edit = prefs.edit()
        writeServiceProfiles(edit, section, profiles, activeId)
        edit.apply()
    }

    private fun writeServiceProfiles(edit: SharedPreferences.Editor, section: String, profiles: List<ServiceProfile>, activeId: String) {
        require(profiles.isNotEmpty())
        val active = profiles.first { it.id == activeId }
        val array = org.json.JSONArray()
        profiles.forEach { p ->
            val fields = org.json.JSONObject()
            p.fields.forEach { (key, value) -> fields.put(key, value) }
            array.put(org.json.JSONObject().put("id", p.id).put("name", p.name)
                .put("provider", p.provider).put("fields", fields))
        }
        edit.putString("$section.profiles.v1", array.toString())
            .putString("$section.profile.active", active.id).putString(serviceProviderKey(section), active.provider)
        if (section == "search") edit.putBoolean("search.deepseek.profile_migrated", true)
        serviceKeys(section).forEach { (key, default) -> edit.putString(key, active.fields[key] ?: default) }
    }

    data class ServiceProfiles(val profiles: List<ServiceProfile>, val activeId: String)
    data class QuickSettings(val enabled: Boolean, val weatherProvider: String, val weatherKey: String,
                             val weatherHost: String, val weatherCity: String)
    data class CloudProfiles(val llm: List<LlmProfile>, val llmActiveId: String,
                             val asr: ServiceProfiles, val tts: ServiceProfiles, val search: ServiceProfiles,
                             val quick: QuickSettings? = null)

    fun quickSettings(): QuickSettings = QuickSettings(quickEnabled(),
        s(K_WEATHER_PROVIDER, "openmeteo").ifBlank { "openmeteo" }, s(K_QUICK_WEATHER_KEY),
        s(K_QUICK_WEATHER_HOST), s(K_QUICK_WEATHER_CITY))

    /** 所有云端配置一次写入，避免导入时只恢复部分模块。 */
    fun saveCloudProfiles(cloud: CloudProfiles): Boolean {
        val edit = prefs.edit()
        writeLlmProfiles(edit, cloud.llm, cloud.llmActiveId)
        writeServiceProfiles(edit, "asr", cloud.asr.profiles, cloud.asr.activeId)
        writeServiceProfiles(edit, "tts", cloud.tts.profiles, cloud.tts.activeId)
        writeServiceProfiles(edit, "search", cloud.search.profiles, cloud.search.activeId)
        cloud.quick?.let { quick ->
            edit.putBoolean(K_QUICK_ENABLED, quick.enabled).putString(K_WEATHER_PROVIDER, quick.weatherProvider)
                .putString(K_QUICK_WEATHER_KEY, quick.weatherKey).putString(K_QUICK_WEATHER_HOST, quick.weatherHost)
                .putString(K_QUICK_WEATHER_CITY, quick.weatherCity)
        }
        return edit.commit()
    }

    // ---------- 快速回答（高频时效问题本地/专用 API 直答） ----------
    const val K_QUICK_ENABLED = "quick.enabled"          // 快速回答总开关（默认开）
    const val K_QUICK_WEATHER_KEY = "quick.weather.key"   // 和风天气 API Key（免费；空=未配置，天气回退 LLM+搜索）
    const val K_QUICK_WEATHER_CITY = "quick.weather.city"  // 天气查询城市覆盖（空=跟随定位城市）
    const val K_QUICK_WEATHER_HOST = "quick.weather.host"  // 和风专属 API Host（免费版新 Key 必填；控制台「设置」查看）
    const val K_WEATHER_PROVIDER = "weather.provider"          // 天气数据源：openmeteo（默认，免 Key）/ qweather（和风）

    const val K_TTS_PROVIDER = "tts.provider"
    const val K_TTS_DS_BASE = "tts.deepseek.base_url"
    const val K_TTS_DS_KEY = "tts.deepseek.api_key"
    const val K_TTS_DS_VOICE = "tts.deepseek.voice_id"
    const val K_TTS_VOL_KEY = "tts.volcano.api_key"        // 新版控制台 API Key（X-Api-Key）
    const val K_TTS_VOL_APPID = "tts.volcano.app_id"      // 旧版控制台 App ID（兼容保留）
    const val K_TTS_VOL_TOKEN = "tts.volcano.access_token" // 旧版控制台 Access Token（兼容保留）
    const val K_TTS_VOL_VOICE = "tts.volcano.voice_type"   // 音色 ID（下拉选择）

    const val K_WAKE_ENABLED = "wake.enabled"
    const val K_WAKE_SCREEN_OFF = "wake.screen_off" // 与原有始终监听行为兼容，默认开启
    const val K_WAKE_BOOT = "wake.policy.boot"
    const val K_WAKE_APP_OPEN = "wake.policy.app_open"
    const val K_WAKE_THRESHOLD = "wake.threshold"
    const val K_WAKE_KWS_THRESHOLD = "wake.kws_threshold"   // KWS 命中阈值（0.1~0.9，越小越灵敏；默认 0.3）
    private const val K_WAKE_SENSITIVITY_MIGRATED = "wake.sensitivity.v2"
    const val K_WAKE_REPLY_DELAY = "wake.reply_delay_ms"     // 唤醒命中 → 语音应答间隔（ms，默认 500）
    const val K_WAKE_PHRASES = "wake.phrases"                // 启用的应答语音下标 CSV（默认全部）
    const val K_WAKE_CUSTOM_PHRASES = "wake.custom_phrases"   // 自定义应答语 JSON [{"t":..,"on":..}]
    const val K_WAKE_MODE = "wake.mode"              // kws = 唤醒词模式 / energy = 声音触发
    const val K_WAKE_CONFIRM = "wake.confirm"         // 唤醒命中后 ASR 内容二次确认（误唤醒防护，默认开）
    const val K_WAKE_KEYWORD = "wake.keyword"          // 中文唤醒词（汉字；留空则默认 Agent 名字重复两次）
    const val K_AGENT_NAME = "agent.name"              // Agent 名字（决定自称与默认唤醒词）

    // ---------- 声纹门禁（唤醒与待机） ----------
    const val K_VOICEPRINT_ENABLED = "voiceprint.enabled"      // true = 仅录入声纹者可唤醒
    const val K_VOICEPRINT_THRESHOLD = "voiceprint.threshold"   // 余弦相似度阈值（默认 0.55，越大越严）

    const val K_SEARCH_PROVIDER = "search.provider"    // off / baidu / baidu_agent / bocha / volcano / tavily / google / brave
    const val K_SEARCH_BOCHA_KEY = "search.bocha.key"
    const val K_SEARCH_TAVILY_KEY = "search.tavily.key"
    const val K_SEARCH_BAIDU_KEY = "search.baidu.key"          // 百度千帆 API Key（百度搜索/智能搜索生成共用）
    const val K_SEARCH_BAIDU_MODEL = "search.baidu.model"       // 智能搜索生成·总结模型（千帆已开通模型）
    const val K_SEARCH_VOLCANO_KEY = "search.volcano.key"       // 火山方舟 API Key
    const val K_SEARCH_VOLCANO_BOT = "search.volcano.bot_id"     // 方舟 Bot ID（开启联网搜索的智能体）
    const val K_SEARCH_GOOGLE_KEY = "search.google.key"         // Google API Key
    const val K_SEARCH_GOOGLE_CX = "search.google.cx"           // Google CSE 搜索引擎 ID
    const val K_SEARCH_BRAVE_KEY = "search.brave.key"           // Brave Search API Key
    const val K_SEARCH_DEEPSEEK_KEY = "search.deepseek.key"     // DeepSeek Search API Key

    const val K_BOOT_AUTO = "boot.auto_start"
    const val K_MEM_EXTRACT = "memory.auto_extract"

    // ---------- 外观与屏幕（通用设置·外观与个性化） ----------
    const val K_THEME_COLOR = "theme.color"        // 主题强调色 "#RRGGBB"；空 = 默认 #5B8CFF
    const val K_THEME_HISTORY = "theme.color_history" // 历史用色 CSV（最新在前，最多 8 条）
    const val K_SCREEN_MODE = "screen.mode"         // system=跟随系统（默认） portrait=锁定竖屏（仅本应用）
    const val K_ICON_INDEX = "icon.index"           // 预设图标序号 0..3（activity-alias 切换）
    const val K_LOCATION_CITY = "location.city"          // 城市名（GPS 或 IP 定位，缓存）
    const val K_LOCATION_TS = "location.ts"              // 城市缓存时间戳（TTL 24h）
    const val K_LOCATION_COORD_TS = "location.coord_ts"   // GPS 坐标时间戳（独立于城市缓存时间戳；30 分钟内视为新鲜）
    const val K_LOCATION_SRC = "location.src"            // 定位来源：gps / gps-coord / ip / manual
    const val K_LOCATION_REGION = "location.region"      // 省份（IP 定位时写入）
    const val K_LOCATION_LAT = "location.lat"            // GPS 纬度
    const val K_LOCATION_LON = "location.lon"            // GPS 经度
    const val K_LOCATION_MANUAL = "location.manual_city" // 城市手动覆盖（非空则优先级最高，跳过 IP/GPS 定位）
    const val K_ACTIVE_PROFILE = "profile.active_id"
    const val K_SERVICE_STARTED = "service.user_started"

    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("openaudio_config", Context.MODE_PRIVATE)
        // 旧版设置页保存过默认值 0.4；仅将该旧默认值迁移到新默认值，保留其他自定义值。
        if (!prefs.getBoolean(K_WAKE_SENSITIVITY_MIGRATED, false)) {
            val edit = prefs.edit().putBoolean(K_WAKE_SENSITIVITY_MIGRATED, true)
            if (prefs.getString(K_WAKE_KWS_THRESHOLD, null)?.toFloatOrNull() == 0.4f) {
                edit.putString(K_WAKE_KWS_THRESHOLD, "0.30")
            }
            edit.apply()
        }
        // 将旧版“总开关 + 息屏开关”迁移为“开机自启监听 + 软件打开时监听”。
        if (!prefs.contains(K_WAKE_BOOT) && !prefs.contains(K_WAKE_APP_OPEN)) {
            val oldEnabled = prefs.getBoolean(K_WAKE_ENABLED, true)
            val oldBoot = prefs.getBoolean(K_BOOT_AUTO, true)
            val oldScreenOff = prefs.getBoolean(K_WAKE_SCREEN_OFF, true)
            prefs.edit()
                .putBoolean(K_WAKE_BOOT, oldEnabled && oldBoot && oldScreenOff)
                .putBoolean(K_WAKE_APP_OPEN, oldEnabled)
                .apply()
        }
    }

    fun s(key: String, def: String = ""): String = prefs.getString(key, def) ?: def

    fun b(key: String, def: Boolean = false): Boolean = prefs.getBoolean(key, def)

    fun i(key: String, def: Int): Int = prefs.getInt(key, def)

    fun putS(key: String, v: String) = prefs.edit().putString(key, v).apply()

    fun putB(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()

    fun putI(key: String, v: Int) = prefs.edit().putInt(key, v).apply()

    /** 当前激活的说话人档案 ID */
    fun activeProfileId(def: Long = 1L): Long = prefs.getLong(K_ACTIVE_PROFILE, def)

    fun setActiveProfile(id: Long) = prefs.edit().putLong(K_ACTIVE_PROFILE, id).apply()

    // ---- 便捷读取 ----
    val asrProvider: String get() = s(K_ASR_PROVIDER, ASR_DEEPSEEK)
    val llmProvider: String get() = s(K_LLM_PROVIDER, LLM_OPENAI)
    val arkSearchEnabled: Boolean get() = b(K_LLM_ARK_SEARCH, true)
    val ttsProvider: String get() = s(K_TTS_PROVIDER, TTS_VOLCANO)   // 默认火山·豆包语音；未配 Key 时工厂自动回退系统 TTS
    val wakeEnabled: Boolean get() = b(K_WAKE_ENABLED, true)
    val wakeScreenOff: Boolean get() = b(K_WAKE_SCREEN_OFF, true)
    val wakeBootListening: Boolean get() = b(K_WAKE_BOOT, true)
    val wakeAppOpenListening: Boolean get() = b(K_WAKE_APP_OPEN, true)
    val wakeThreshold: Int get() = i(K_WAKE_THRESHOLD, 1200)
    val wakeMode: String get() = s(K_WAKE_MODE, "kws")

    /** KWS 命中阈值：越小越灵敏（0.1~0.9）。 */
    fun kwsThreshold(): Float {
        val v = s(K_WAKE_KWS_THRESHOLD, "0.3").toFloatOrNull()?.takeIf { it.isFinite() } ?: 0.3f
        return v.coerceIn(0.1f, 0.9f)
    }

    /** 唤醒命中 → 语音应答间隔（100~3000ms，默认 500） */
    fun wakeReplyDelayMs(): Long {
        val v = i(K_WAKE_REPLY_DELAY, 500)
        return v.toLong().coerceIn(100, 3000)
    }

    /** 误唤醒防护·内容确认：KWS 命中后再 ASR 转文字比对唤醒词（仅唤醒词模式；命中时实时读，免重启） */
    fun wakeConfirmEnabled(): Boolean = b(K_WAKE_CONFIRM, true)

    /** 快速回答总开关（时间/日期本地直答、天气专用 API）：命中时不走 LLM，响应毫秒级零 Token */
    fun quickEnabled(): Boolean = b(K_QUICK_ENABLED, true)

    /** 和风天气 Key（配置后天气问题走专用 API 免搜索；未配则回退 LLM） */
    fun quickWeatherKey(): String = s(K_QUICK_WEATHER_KEY).trim()

    /** 和风专属 API Host：免费版新 Key 必填（控制台设置页查看，形如 abcxyz.qapi.qweather.com）；
     *  留空回退通用域名（仅付费标准版 Key 可用；免费 Key 用通用域名会 403 Invalid Host） */
    fun quickWeatherHost(): String {
        val h = s(K_QUICK_WEATHER_HOST).trim()
            .removePrefix("https://").removePrefix("http://").trimEnd('/')
        return h.ifBlank { "devapi.qweather.com" }
    }

    /** 天气查询城市：覆盖值 > 定位城市；均空则天气不命中 */
    fun quickWeatherCity(): String =
        s(K_QUICK_WEATHER_CITY).trim().ifBlank { s(K_LOCATION_CITY).trim() }

    /**
     * 天气数据源是否为和风：
     *  - 显式选 qweather → 和风（需已配 Key，否则视为选了无效源回退 Open-Meteo）
     *  - 默认/其他任何值 → Open-Meteo（免 Key）
     */
    fun useQWeather(): Boolean =
        s(K_WEATHER_PROVIDER) == "qweather" && quickWeatherKey().isNotBlank()

    /** 启用的唤醒应答语音下标（CSV，默认全部）；解析异常/为空 → 全部 */
    fun wakePhrases(): List<Int> =
        s(K_WAKE_PHRASES, "0,1,2,3,4,5").split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .distinct()
            .ifEmpty { listOf(0, 1, 2, 3, 4, 5) }

    /** 自定义唤醒应答语列表（JSON 数组，每条含启用状态）；解析异常 → 空 */
    fun wakeCustomPhrases(): List<Pair<String, Boolean>> = try {
        val arr = org.json.JSONArray(s(K_WAKE_CUSTOM_PHRASES, "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optString("t").trim()
            if (t.isEmpty()) null else t to o.optBoolean("on", true)
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** 写入自定义应答语列表（含启用状态；设置页增删/勾选后调用） */
    fun putWakeCustomPhrases(list: List<Pair<String, Boolean>>) {
        val arr = org.json.JSONArray()
        list.forEach { (t, on) ->
            arr.put(org.json.JSONObject().put("t", t).put("on", on))
        }
        putS(K_WAKE_CUSTOM_PHRASES, arr.toString())
    }

    /** Agent 名字：默认「柚子」 */
    fun agentName(): String = s(K_AGENT_NAME, "柚子").ifBlank { "柚子" }

    /** 生效唤醒词：用户显式设置 > Agent 名字重复两次（如 桃子→桃子桃子） */
    fun wakeKeyword(): String {
        val custom = s(K_WAKE_KEYWORD)
        if (custom.isNotBlank()) return custom
        val n = agentName()
        return n + n
    }
    /** 声纹门禁开关（未录入时开了也不参与门禁：gateActive 三条件之一） */
    fun voiceprintEnabled(): Boolean = b(K_VOICEPRINT_ENABLED, false)

    /** 声纹比对阈值：余弦相似度 ≥ 此值才算本人；CAM++ 短句场景默认 0.55 */
    fun voiceprintThreshold(): Float =
        s(K_VOICEPRINT_THRESHOLD, "0.55").toFloatOrNull()?.coerceIn(0.1f, 0.95f) ?: 0.55f

    val bootAutoStart: Boolean get() = b(K_BOOT_AUTO, true)
    val autoExtract: Boolean get() = b(K_MEM_EXTRACT, false)

    /** 锁定竖屏（false=跟随系统自动旋转；仅影响本应用界面，不碰系统设置） */
    fun screenPortrait(): Boolean = s(K_SCREEN_MODE, "system") == "portrait"

    /** 当前预设图标序号（0..3；配置即真相，与 activity-alias 开关同步） */
    fun iconIndex(): Int = i(K_ICON_INDEX, 0)

    /** 历史用色（最新在前，最多 8 条，去重） */
    fun themeHistory(): List<String> =
        s(K_THEME_HISTORY).split(",").map { it.trim() }.filter { it.length == 7 && it.startsWith("#") }

    /** 把颜色加入历史（去重、置顶、截断 8 条） */
    fun pushThemeHistory(hex: String) {
        val cur = themeHistory().toMutableList()
        cur.remove(hex)
        cur.add(0, hex)
        putS(K_THEME_HISTORY, cur.take(8).joinToString(","))
    }

    /** LLM 三要素是否已配置（对话闭环的最低要求） */
    fun llmReady(): Boolean = (llmProvider == LLM_ARK || s(K_LLM_BASE).isNotBlank()) &&
        s(K_LLM_KEY).isNotBlank() && s(K_LLM_MODEL).isNotBlank()
}
