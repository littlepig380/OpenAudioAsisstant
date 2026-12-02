package com.openaudio.assistant.core

import org.json.JSONArray
import org.json.JSONObject

/** Portable cloud configuration. The JSON deliberately contains credentials. */
object CloudConfigBackup {
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val FORMAT = "openaudio-cloud-config"
    private const val VERSION = 2
    private val llmProviders = setOf(Config.LLM_OPENAI, Config.LLM_ARK)
    private val efforts = setOf("", "none", "minimal", "low", "medium", "high", "xhigh")
    private val providers = mapOf(
        "asr" to setOf(Config.ASR_DEEPSEEK, Config.ASR_VOLCANO, Config.ASR_OPENAI),
        "tts" to setOf(Config.TTS_SYSTEM, Config.TTS_DEEPSEEK, Config.TTS_VOLCANO),
        "search" to setOf("off", "baidu", "baidu_agent", "bocha", "volcano", "tavily", "google", "brave", "deepseek")
    )

    fun encode(cloud: Config.CloudProfiles): String {
        val llm = JSONArray()
        cloud.llm.forEach { p -> llm.put(JSONObject().put("id", p.id).put("name", p.name)
            .put("provider", p.provider).put("baseUrl", p.baseUrl).put("key", p.key)
            .put("model", p.model).put("arkSearch", p.arkSearch).put("reasoningEffort", p.reasoningEffort)) }
        fun services(group: Config.ServiceProfiles): JSONObject {
            val array = JSONArray()
            group.profiles.forEach { p ->
                val fields = JSONObject()
                p.fields.forEach { (key, value) -> fields.put(key, value) }
                array.put(JSONObject().put("id", p.id).put("name", p.name).put("provider", p.provider).put("fields", fields))
            }
            return JSONObject().put("activeId", group.activeId).put("profiles", array)
        }
        val quick = requireNotNull(cloud.quick) { "缺少快速回答配置" }
        return JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("llm", JSONObject().put("activeId", cloud.llmActiveId).put("profiles", llm))
            .put("asr", services(cloud.asr)).put("tts", services(cloud.tts))
            .put("search", services(cloud.search))
            .put("quick", JSONObject().put("enabled", quick.enabled).put("weatherProvider", quick.weatherProvider)
                .put("weatherKey", quick.weatherKey).put("weatherHost", quick.weatherHost).put("weatherCity", quick.weatherCity))
            .toString(2)
    }

    fun decode(text: String): Config.CloudProfiles {
        val root = JSONObject(text)
        val version = root.optInt("version", -1)
        require(root.optString("format") == FORMAT && version in 1..VERSION) { "文件格式或版本不受支持" }
        fun str(obj: JSONObject, key: String): String {
            val value = obj.get(key)
            require(value is String && value.length <= 16384) { "配置字段无效" }
            return value
        }
        fun validIds(ids: List<String>, active: String) {
            require(ids.isNotEmpty() && ids.size <= 100 && ids.all { it.isNotBlank() } &&
                ids.distinct().size == ids.size && active in ids) { "服务列表或当前服务无效" }
        }
        fun services(section: String): Config.ServiceProfiles {
            val group = root.getJSONObject(section)
            val active = str(group, "activeId")
            val array = group.getJSONArray("profiles")
            require(array.length() in 1..100) { "服务数量无效" }
            val profiles = (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                val provider = str(obj, "provider")
                require(provider in providers.getValue(section)) { "服务类型不受支持" }
                val fields = obj.getJSONObject("fields")
                val defaults = Config.serviceKeys(section)
                val keys = fields.keys()
                while (keys.hasNext()) require(keys.next() in defaults) { "配置字段不受支持" }
                Config.ServiceProfile(str(obj, "id"), str(obj, "name"), provider,
                    defaults.mapValues { (key, default) -> if (fields.has(key)) str(fields, key) else default })
            }
            validIds(profiles.map { it.id }, active)
            return Config.ServiceProfiles(profiles, active)
        }
        val llmGroup = root.getJSONObject("llm")
        val active = str(llmGroup, "activeId")
        val array = llmGroup.getJSONArray("profiles")
        require(array.length() in 1..100) { "服务数量无效" }
        val llm = (0 until array.length()).map { index ->
            val obj = array.getJSONObject(index)
            val provider = str(obj, "provider")
            val effort = if (obj.has("reasoningEffort")) str(obj, "reasoningEffort") else ""
            require(provider in llmProviders && effort in efforts && obj.get("arkSearch") is Boolean) { "大模型配置无效" }
            Config.LlmProfile(str(obj, "id"), str(obj, "name"), provider, str(obj, "baseUrl"),
                str(obj, "key"), str(obj, "model"), obj.getBoolean("arkSearch"), effort)
        }
        validIds(llm.map { it.id }, active)
        val quick = if (version >= 2) {
            val obj = root.getJSONObject("quick")
            require(obj.get("enabled") is Boolean) { "快速回答开关无效" }
            val provider = str(obj, "weatherProvider")
            require(provider == "openmeteo" || provider == "qweather") { "天气数据源不受支持" }
            Config.QuickSettings(obj.getBoolean("enabled"), provider, str(obj, "weatherKey"),
                str(obj, "weatherHost"), str(obj, "weatherCity"))
        } else null
        return Config.CloudProfiles(llm, active, services("asr"), services("tts"), services("search"), quick)
    }
}
