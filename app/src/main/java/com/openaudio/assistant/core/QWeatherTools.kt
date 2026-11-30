package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.Http
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 和风天气共享底座：Key 判定、城市→LocationId、带鉴权 GET（天气系工具共用一个免费 Key）。
 *  鉴权自适应：新版控制台 Key 用 X-Api-Key 头（专属 API Host）；旧版参数式 Key 用 ?key=
 *  参数（专属 re.qweatherapi.com 域名）。两者都试，成功即缓存该 Key 的鉴权方式
 *  （实测免费旧版 Key：X-Api-Key 头会 401，参数式 200——鉴权体系差异是"填了 Key 没天气"主因之一） */
object QWeather {

    fun ready(): Boolean = Config.quickEnabled() && Config.quickWeatherKey().isNotBlank()
    fun key(): String = Config.quickWeatherKey()

    /** 鉴权方式缓存：true=参数式（旧版 Key）；false=请求头（新版 Key）；null=未探测 */
    private var paramAuth: Boolean? = null

    /** 常用城市 → LocationId 内置映射（GeoAPI 对旧版参数 Key 不可用 404，离线映射兜底首查） */
    private val cityIds = mapOf(
        "北京" to "101010100", "上海" to "101020100", "广州" to "101280101", "深圳" to "101280601",
        "杭州" to "101210101", "南京" to "101190101", "成都" to "101270101", "重庆" to "101040100",
        "武汉" to "101200101", "西安" to "101110101", "苏州" to "101190401", "天津" to "101030100",
        "长沙" to "101250101", "郑州" to "101180101", "青岛" to "101120201", "大连" to "101070201",
        "厦门" to "101230201", "福州" to "101230101", "昆明" to "101290101", "贵阳" to "101260101",
        "南宁" to "101300101", "海口" to "101310101", "三亚" to "101310201", "汕头" to "101280501",
        "佛山" to "101280800", "东莞" to "101281601", "珠海" to "101280701", "中山" to "101281701",
        "惠州" to "101280301", "江门" to "101281101", "肇庆" to "101280901", "湛江" to "101281501",
        "茂名" to "101282001", "揭阳" to "101281901", "梅州" to "101280401", "清远" to "101281301",
        "韶关" to "101280201", "河源" to "101281201", "阳江" to "101280801", "汕尾" to "101282001",
        "长沙" to "101250101", "合肥" to "101220101", "南昌" to "101240101", "济南" to "101120101",
        "沈阳" to "101070101", "哈尔滨" to "101050101", "长春" to "101060101", "石家庄" to "101090101",
        "太原" to "101100101", "呼和浩特" to "101080101", "兰州" to "101160101", "银川" to "101170101",
        "西宁" to "101150101", "乌鲁木齐" to "101130101", "拉萨" to "101140101", "南京" to "101190101",
        "无锡" to "101190201", "宁波" to "101210401", "温州" to "101210701", "常州" to "101191101",
        "南通" to "101190601", "扬州" to "101190601", "徐州" to "101190301", "烟台" to "101120501",
        "潍坊" to "101120601", "临沂" to "101120901", "淄博" to "101120301", "洛阳" to "101180901",
        "襄阳" to "101200201", "宜昌" to "101200901", "岳阳" to "101251001", "株洲" to "101250301",
        "衡阳" to "101250401", "柳州" to "101300301", "桂林" to "101300501", "北海" to "101301301",
        "香港" to "101320101", "澳门" to "101330101"
    )

    /** 城市名 → LocationId：内置表优先 → 带市/区后缀再查 → GeoAPI 网络兜底（新 Key 可用；
     *  旧版参数 Key 的 GeoAPI 404，直接抛错由工具层回退处理——常用城市已内置无需网络） */
    suspend fun geoLookup(city: String): String {
        val c = city.removeSuffix("市").removeSuffix("区").trim()
        cityIds[c]?.let { return it }
        cityIds[city.trim()]?.let { return it }
        val geo = Http.get(
            "https://${Config.quickWeatherHost()}/v2/city/lookup?location=${java.net.URLEncoder.encode(city, "UTF-8")}&number=1" + authQuery(),
            authHeaders()
        )
        val id = JSONObject(geo).optJSONArray("location")?.optJSONObject(0)?.optString("id") ?: ""
        if (id.isBlank()) throw Exception("未找到城市 $city")
        return id
    }

    /** 带 Host 的鉴权 GET（鉴权方式自适应：先请求头式，401/403 时换参数式重试并缓存）；
     *  code≠200 抛异常 */
    suspend fun get(path: String): JSONObject {
        val url = "https://${Config.quickWeatherHost()}/$path"
        val first = try {
            JSONObject(Http.get(url + authQuery(), authHeaders()))
        } catch (e: com.openaudio.assistant.providers.HttpException) {
            if (e.code != 401 && e.code != 403) throw e
            // 鉴权方式不对：切换后重试一次
            paramAuth = !(paramAuth ?: false)
            try {
                JSONObject(Http.get(url + authQuery(), authHeaders()))
            } catch (e2: com.openaudio.assistant.providers.HttpException) {
                // 再换回去试一次（兜底另一种可能）
                paramAuth = !(paramAuth ?: false)
                JSONObject(Http.get(url + authQuery(), authHeaders()))
            }
        }
        val code = first.optString("code")
        if (code.isNotBlank() && code != "200") {
            throw Exception("和风接口返回 code=$code（可能超出免费额度或该服务未订阅）")
        }
        return first
    }

    /** 参数式鉴权追加（旧版 Key）：?key=xxx */
    private fun authQuery(): String =
        if (paramAuth == true) "&key=${key()}" else ""

    /** 请求头鉴权（新版 Key）：X-Api-Key。参数式时不带头（部分域名带旧 Key 头会 401） */
    private fun authHeaders(): Map<String, String> =
        if (paramAuth == true) emptyMap() else mapOf("X-Api-Key" to key())

    /** 入参 city 留空 → 用户定位城市；两者皆空返回 null（工具回话让模型向用户确认） */
    fun resolveCity(args: JSONObject): String? {
        val c = args.optString("city").trim()
        if (c.isNotBlank()) return c
        return Config.quickWeatherCity().ifBlank { null }
    }
}

/** 空气质量工具（和风 air/now，与天气共用 Key）：AQI 等级、PM2.5、PM10 */
object AirQualityTool : LlmTool {

    override val name = "get_air_quality"

    private const val DESC =
        "查询空气质量（AQI 等级、PM2.5、PM10）。空气质量、雾霾、空气好不好、" +
                "适合开窗通风/戴口罩等问题优先调用本工具，不要使用联网搜索。"

    // 双源：默认 Open-Meteo（免 Key）；选和风且配了 Key 走和风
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
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        // 默认 Open-Meteo（CAMS，免 Key）；选和风且配了 Key 走和风（国标 AQI）
        if (!Config.useQWeather()) {
            return try {
                OpenMeteo.airText(city)
            } catch (e: Exception) {
                "FAIL:空气质量查询失败（${e.message?.take(60)}）"
            }
        }
        return try {
            val locId = QWeather.geoLookup(city)
            val n = QWeather.get("v7/air/now?location=$locId").getJSONObject("now")
            val aqi = n.optString("aqi")
            val cat = n.optString("category").ifBlank { n.optString("qlty") }   // 兼容旧字段名
            val pm25 = n.optString("pm2p5")
            val pm10 = n.optString("pm10")
            Log.d("AirQualityTool", "ok: $city AQI=$aqi")
            "${city}空气质量：AQI ${aqi}（${cat}），PM2.5 ${pm25}，PM10 ${pm10}"
        } catch (e: Exception) {
            "FAIL:空气质量查询失败（${e.message?.take(60)}）"
        }
    }
}

/** 生活指数工具（和风 indices/1d：穿衣/运动/洗车/紫外线等，与天气共用 Key） */
object LifeIndexTool : LlmTool {

    override val name = "get_life_index"

    private const val DESC =
        "查询今日生活指数与建议（穿衣、运动、洗车、紫外线、舒适度、感冒等）。" +
                "用户问「今天穿什么」「适合跑步/洗车吗」「紫外线强不强」等生活建议时优先调用本工具。"

    private const val TYPES_DESC =
        "指数类型编号（可传多个）：3=穿衣 1=运动 2=洗车 5=紫外线 8=舒适度 9=感冒。" +
                "不传默认查穿衣、运动、洗车、紫外线、舒适度、感冒"

    private val DEFAULT = listOf(3, 1, 2, 5, 8, 9)

    override fun available(): Boolean = QWeather.ready()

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
                    put("types", JSONObject().apply {
                        put("type", "array")
                        put("items", JSONObject().put("type", "integer"))
                        put("description", TYPES_DESC)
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
                put("types", JSONObject().apply {
                    put("type", "array")
                    put("items", JSONObject().put("type", "integer"))
                    put("description", TYPES_DESC)
                })
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        val types = try {
            val arr = args.optJSONArray("types")
            if (arr == null || arr.length() == 0) DEFAULT
            else (0 until arr.length()).mapNotNull { arr.optInt(it) }
                .filter { it in 1..16 }.ifEmpty { DEFAULT }
        } catch (e: Exception) { DEFAULT }
        return try {
            val locId = QWeather.geoLookup(city)
            val daily = QWeather.get("v7/indices/1d?location=$locId&type=${types.joinToString(",")}")
                .optJSONArray("daily") ?: JSONArray()
            if (daily.length() == 0) throw Exception("指数为空")
            val sb = StringBuilder("${city}今日生活指数：")
            for (i in 0 until daily.length()) {
                val d = daily.optJSONObject(i) ?: continue
                sb.append("\n· ${d.optString("name")}：${d.optString("category")}——${d.optString("text")}")
            }
            Log.d("LifeIndexTool", "ok: $city ${daily.length()}项")
            sb.toString()
        } catch (e: Exception) {
            "FAIL:生活指数查询失败——${e.message?.take(60)}"
        }
    }
}

    /** 日出日落工具（双源：Open-Meteo daily sunrise/sunset；和风 astronomy/solar） */
object SunTimeTool : LlmTool {

    override val name = "get_sun_time"

    private const val DESC =
        "查询日出日落时间。「几点日出/日落/天黑」「白天有多长」等问题优先调用本工具。"

    // 双源：默认 Open-Meteo（免 Key）；选和风且配了 Key 走和风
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
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        val day = args.optInt("day", 0).coerceIn(0, 2)
        // 双源：默认 Open-Meteo；和风路径在前，选了且配 Key 才走
        if (Config.useQWeather()) {
            return try {
                qweatherSun(city, day)
            } catch (e: Exception) {
                "FAIL:日出日落查询失败（${e.message?.take(60)}）"
            }
        }
        return try {
            OpenMeteo.sunText(city, day)
        } catch (e: Exception) {
            "FAIL:日出日落查询失败（${e.message?.take(60)}）"
        }
    }

    /** 和风日出日落路径 */
    private suspend fun qweatherSun(city: String, day: Int): String {
        val locId = QWeather.geoLookup(city)
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_MONTH, day)
        val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(cal.timeInMillis))
        val json = QWeather.get("v7/astronomy/solar?location=$locId&date=$date")
        val sunrise = json.optString("sunrise")
        val sunset = json.optString("sunset")
        if (sunrise.isBlank() || sunset.isBlank()) throw Exception("日出日落数据为空")
        val label = when (day) { 1 -> "明天"; 2 -> "后天"; else -> "今天" }
        Log.d("SunTimeTool", "ok: $city $label $sunrise/$sunset")
        return "${city}${label}日出 ${sunrise}，日落 ${sunset}（天黑大约在日落半小时后）"
    }
}

/** 天气预警工具（和风 warning/now，与天气共用 Key）：暴雨/台风/高温等官方预警 */
object WarningTool : LlmTool {

    override val name = "get_weather_warning"

    private const val DESC =
        "查询当前生效的天气预警（暴雨、台风、高温、寒潮、大风等，来自气象部门）。" +
                "「有没有暴雨/台风预警」「要不要收衣服」「明天有预警吗」等问题优先调用本工具。"

    override fun available(): Boolean = QWeather.ready()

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
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        return try {
            val locId = QWeather.geoLookup(city)
            val arr = QWeather.get("v7/warning/now?location=$locId").optJSONArray("warning") ?: JSONArray()
            if (arr.length() == 0) {
                Log.d("WarningTool", "ok: $city 无预警")
                "${city}当前无生效中的天气预警"
            } else {
                val sb = StringBuilder("${city}当前生效${arr.length()}条天气预警：")
                for (i in 0 until arr.length()) {
                    val w = arr.optJSONObject(i) ?: continue
                    sb.append("\n· ${w.optString("typeName")}（${w.optString("level")}）")
                        .append("：${w.optJSONObject("text")?.optString("text") ?: w.optString("title")}")
                }
                Log.d("WarningTool", "ok: $city ${arr.length()}条")
                sb.toString()
            }
        } catch (e: Exception) {
            "FAIL:天气预警查询失败（${e.message?.take(60)}）"
        }
    }
}

/** 分钟级降水工具（和风 minutely/5m，与天气共用 Key）：未来 2 小时临近降雨预报 */
object MinutelyRainTool : LlmTool {

    override val name = "get_minutely_rain"

    private const val DESC =
        "查询未来2小时分钟级降水（现在外面下雨吗、雨什么时候停/开始）。" +
                "「外面下雨了吗」「雨还要下多久」「一会儿出门要不要带伞」等问题优先调用本工具。"

    override fun available(): Boolean = QWeather.ready()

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
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        return try {
            val locId = QWeather.geoLookup(city)
            val json = QWeather.get("v8/minutely/5m?location=$locId")
            val summary = json.optString("summary")
            if (summary.isBlank()) throw Exception("降水数据为空")
            Log.d("MinutelyRainTool", "ok: $city ${summary.take(30)}")
            "${city}：${summary}（未来两小时分钟级降水预报）"
        } catch (e: Exception) {
            "FAIL:分钟级降水查询失败（${e.message?.take(60)}）"
        }
    }
}

/** 逐小时天气工具（和风 weather/24h，与天气共用 Key）：未来 24 小时每小时气温/天气 */
object HourlyTool : LlmTool {

    override val name = "get_hourly_weather"

    private const val DESC =
        "查询未来24小时逐小时天气预报（每小时气温、天气现象）。" +
                "「下午几点最热」「晚上几点降温」「几点开始下雨」等问题优先调用本工具。"

    override fun available(): Boolean = QWeather.ready()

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
            })
        })
    }

    override suspend fun execute(argsJson: String): String {
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        return try {
            val locId = QWeather.geoLookup(city)
            val arr = QWeather.get("v7/weather/24h?location=$locId").optJSONArray("hourly") ?: JSONArray()
            if (arr.length() == 0) throw Exception("逐时数据为空")
            // 输出逐时摘要（每 3 小时一采样 + 极值标注，交给模型提炼）
            val sb = StringBuilder("${city}未来24小时逐时预报（节选）：")
            var maxT = -99
            var minT = 99
            var maxHour = ""
            var minHour = ""
            for (i in 0 until arr.length()) {
                val h = arr.optJSONObject(i) ?: continue
                val fx = h.optString("fxTime").take(16)     // 2026-11-28T15:00+08
                val hh = if (fx.length >= 13) fx.substring(11, 13) else "?"
                val temp = h.optString("temp").toIntOrNull() ?: continue
                if (temp > maxT) { maxT = temp; maxHour = "$hh:00" }
                if (temp < minT) { minT = temp; minHour = "$hh:00" }
                if (i % 3 == 0) {
                    sb.append("\n· ${hh}时 ${h.optString("text")} ${temp}度")
                }
            }
            sb.append("\n最高 ${maxT}度（$maxHour），最低 ${minT}度（$minHour）")
            Log.d("HourlyTool", "ok: $city ${arr.length()}h")
            sb.toString()
        } catch (e: Exception) {
            "FAIL:逐小时天气查询失败（${e.message?.take(60)}）"
        }
    }
}

/** 月相工具（和风 astronomy/moon，与天气共用 Key）：月出月落、月相名称、亮面比例 */
object MoonTool : LlmTool {

    override val name = "get_moon_phase"

    private const val DESC =
        "查询月相与月亮信息（月出月落时间、月相名称、亮面比例）。" +
                "「今晚月亮圆吗」「几点月出」「今天是满月吗」等问题优先调用本工具。"

    override fun available(): Boolean = QWeather.ready()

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
        val args = try { JSONObject(argsJson.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
        val city = QWeather.resolveCity(args)
            ?: return "未知用户所在城市且未指定 city 参数，请先向用户确认城市"
        val day = args.optInt("day", 0).coerceIn(0, 2)
        return try {
            val locId = QWeather.geoLookup(city)
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_MONTH, day)
            val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(cal.timeInMillis))
            val json = QWeather.get("v7/astronomy/moon?location=$locId&date=$date")
            val phase = json.optString("moonPhase")
            val ratio = json.optString("illumination")
            val rise = json.optString("moonrise")
            val set = json.optString("moonset")
            val label = when (day) { 1 -> "明天"; 2 -> "后天"; else -> "今晚" }
            Log.d("MoonTool", "ok: $city $phase $ratio")
            "${city}${label}月相：$phase（亮面约${ratio}%），月出 ${rise}，月落 ${set}"
        } catch (e: Exception) {
            "FAIL:月相查询失败（${e.message?.take(60)}）"
        }
    }
}
