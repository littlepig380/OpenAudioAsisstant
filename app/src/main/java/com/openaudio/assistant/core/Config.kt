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

    const val K_TTS_PROVIDER = "tts.provider"
    const val K_TTS_DS_BASE = "tts.deepseek.base_url"
    const val K_TTS_DS_KEY = "tts.deepseek.api_key"
    const val K_TTS_DS_VOICE = "tts.deepseek.voice_id"
    const val K_TTS_VOL_KEY = "tts.volcano.api_key"        // 新版控制台 API Key（X-Api-Key）
    const val K_TTS_VOL_APPID = "tts.volcano.app_id"      // 旧版控制台 App ID（兼容保留）
    const val K_TTS_VOL_TOKEN = "tts.volcano.access_token" // 旧版控制台 Access Token（兼容保留）
    const val K_TTS_VOL_VOICE = "tts.volcano.voice_type"   // 音色 ID（下拉选择）

    const val K_WAKE_ENABLED = "wake.enabled"
    const val K_WAKE_THRESHOLD = "wake.threshold"
    const val K_WAKE_KWS_THRESHOLD = "wake.kws_threshold"   // KWS 命中阈值（0.1~0.9，越小越灵敏；默认 0.4）
    const val K_WAKE_MODE = "wake.mode"              // kws = 唤醒词模式 / energy = 声音触发
    const val K_WAKE_KEYWORD = "wake.keyword"          // 中文唤醒词（汉字；留空则默认 Agent 名字重复两次）
    const val K_AGENT_NAME = "agent.name"              // Agent 名字（决定自称与默认唤醒词）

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

    const val K_BOOT_AUTO = "boot.auto_start"
    const val K_MEM_EXTRACT = "memory.auto_extract"
    const val K_LOCATION_CITY = "location.city"          // 城市名（GPS 或 IP 定位，缓存）
    const val K_LOCATION_TS = "location.ts"              // 定位时间戳（TTL 24h）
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
    val wakeThreshold: Int get() = i(K_WAKE_THRESHOLD, 1200)
    val wakeMode: String get() = s(K_WAKE_MODE, "kws")

    /** KWS 命中阈值：越小越灵敏（0.1~0.9）。默认 0.4 当前调优平衡点；配置异常时回退默认 */
    fun kwsThreshold(): Float {
        val v = s(K_WAKE_KWS_THRESHOLD, "0.4").toFloatOrNull() ?: 0.4f
        return v.coerceIn(0.1f, 0.9f)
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
    val bootAutoStart: Boolean get() = b(K_BOOT_AUTO, true)
    val autoExtract: Boolean get() = b(K_MEM_EXTRACT, false)

    /** LLM 三要素是否已配置（对话闭环的最低要求） */
    fun llmReady(): Boolean =
        s(K_LLM_BASE).isNotBlank() && s(K_LLM_KEY).isNotBlank() && s(K_LLM_MODEL).isNotBlank()
}
