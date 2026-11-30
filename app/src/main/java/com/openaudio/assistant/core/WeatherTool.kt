package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import org.json.JSONObject

/**
 * 天气工具（双源：默认 Open-Meteo 免 Key；通用设置可选和风）：
 *  - 大模型在意图判断需要天气时输出 get_weather 工具调用（参数：城市/日期），
 *    App 本地执行配置的天气源，把结果回填给模型整合成口语化回答
 *  - 工具描述明确「天气类问题用本工具、不要联网搜索」→ 天气问题不再消耗搜索额度
 *  - 未配 Key 且默认 Open-Meteo 失败时回退联网搜索（Llm 层 FAIL 协议）
 *  - 实现统一 LlmTool 接口，经 ToolRegistry 注册分发
 */
object WeatherTool : LlmTool {

    private const val TAG = "WeatherTool"

    override val name = "get_weather"

    private const val DESC =
        "查询天气（当前实况与未来3天预报，含气温、体感、雨雪）。" +
                "天气、气温、冷热、下雨下雪、穿衣建议等问题必须优先调用本工具，不要使用联网搜索。"

    // 默认 Open-Meteo 免 Key，永远可用（quickEnabled 总开关关掉才不注册）
    override fun available(): Boolean = Config.quickEnabled() || QWeather.ready()

    override fun chatCompletionsDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", name)
            put("description", DESC)
            put("parameters", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("city", JSONObject().apply {
                        put("type", "string")
                        put("description", "城市名（如「广州」）。用户未指定城市时不传，默认用户当前所在城市")
                    })
                    put("day", JSONObject().apply {
                        put("type", "integer")
                        put("description", "查询哪天：0=今天(默认) 1=明天 2=后天")
                    })
                })
            })
        })
    }

    override fun responsesDef(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("name", name)
        put("description", DESC)
        put("parameters", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                put("city", JSONObject().apply {
                    put("type", "string")
                    put("description", "城市名（如「广州」）。用户未指定城市时不传，默认用户当前所在城市")
                })
                put("day", JSONObject().apply {
                    put("type", "integer")
                    put("description", "查询哪天：0=今天(默认) 1=明天 2=后天")
                })
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        if (!Config.quickEnabled() && !QWeather.ready()) return "FAIL:快速回答已关闭且未配和风 Key"
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        val day = args.optInt("day", 0).coerceIn(0, 2)
        return try {
            val r = byName(city, day)
            Log.d(TAG, "天气工具成功：$city day=$day → ${r.take(60)}")
            r
        } catch (e: Exception) {
            Log.w(TAG, "天气工具失败: ${e.message?.take(80)}")
            "FAIL:天气查询失败（${e.message?.take(60)}）"
        }
    }

    /** 底层：双源路由（和风优先级由 Config.useQWeather 决定，选了 Open-Meteo 或和风未配 Key 走 Open-Meteo） */
    private suspend fun byName(city: String, day: Int): String {
        if (Config.useQWeather()) {
            return try {
                qweatherByName(city, day)
            } catch (e: Exception) {
                // 和风失败（额度/Host/网络）：自动降级 Open-Meteo，用户无感
                Log.w(TAG, "和风失败，降级 Open-Meteo: ${e.message?.take(60)}")
                OpenMeteo.weatherText(city, day)
            }
        }
        return OpenMeteo.weatherText(city, day)
    }

    /** 和风路径（day=0 今天实况+简报 / 1 明天 / 2 后天预报） */
    private suspend fun qweatherByName(city: String, day: Int): String {
        val locId = QWeather.geoLookup(city)

        if (day == 0) {
            val n = QWeather.get("v7/weather/now?location=$locId").getJSONObject("now")
            val desc = n.optString("text")
            val temp = n.optString("temp")
            val feel = n.optString("feelsLike")
            val trend = try {
                val f = forecast(locId, 0)
                if (f.isNotBlank()) "，$f" else ""
            } catch (e: Exception) { "" }
            return "${city}当前${desc}，气温${temp}度，体感${feel}度${trend}"
        } else {
            val label = if (day == 1) "明天" else "后天"
            val f = forecast(locId, day)
            if (f.isBlank()) throw Exception("预报为空")
            return "$city$label$f"
        }
    }

    /** 和风 3 天预报简报（dayIndex 0=今天 1=明天 2=后天）；返回如「多云，15到22度，记得带伞」 */
    private suspend fun forecast(locId: String, dayIndex: Int): String {
        val resp = QWeather.get("v7/weather/3d?location=$locId")
        val dailyArr = resp.optJSONArray("daily") ?: return ""
        if (dayIndex >= dailyArr.length()) return ""
        val d0 = dailyArr.getJSONObject(dayIndex)
        val name = when (dayIndex) { 1 -> "明天"; 2 -> "后天"; else -> "今天" }
        val desc = if (d0.optString("textDay") == d0.optString("textNight")) {
            d0.optString("textDay")
        } else {
            d0.optString("textDay") + "转" + d0.optString("textNight")
        }
        val temp = "${d0.optString("tempMin")}到${d0.optString("tempMax")}度"
        val wet = if (Regex("[雨雪]").containsMatchIn(desc)) "，可能有雨雪记得带伞" else ""
        return "$name$desc，$temp$wet"
    }
}
