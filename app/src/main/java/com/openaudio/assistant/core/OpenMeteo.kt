package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.Http
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Open-Meteo 共享底座（免 Key、无限量非商用）：
 *  - 天气：api.open-meteo.com/v1/forecast（实况+多日+逐时+分钟级15min）
 *  - 空气：air-quality-api.open-meteo.com/v1/air-quality（CAMS：PM2.5/PM10/US AQI）
 *  - 地理编码：geocoding-api.open-meteo.com/v1/search（中文城市名→坐标，首选中国结果）
 *  - WMO weather code 官方语义：0晴 1~3云量分级 45/48雾 51~57毛毛雨 61~67雨
 *    71~77雪 80~82阵雨 85/86阵雪 95雷暴 96/99雷暴伴雹
 *
 * 与 QWeather 的关系（天气双源架构）：
 *  - 默认源：本源（零配置可用）
 *  - 用户在通用设置显式选「和风」且已配 Key → 用和风（国内精度更高、含预警/分钟级等衍生能力）
 */
object OpenMeteo {

    private const val TAG = "OpenMeteo"

    /** 免 Key 永远就绪（网络失败由调用方兜底） */
    fun ready(): Boolean = Config.quickEnabled()

    /** 中国常用城市坐标兜底（地理编码失败/离线时用；与 QWeather.cityIds 同城不同 key 体系） */
    private val cityCoords = mapOf(
        "北京" to (39.9042 to 116.4074), "上海" to (31.2304 to 121.4737),
        "广州" to (23.1291 to 113.2644), "深圳" to (22.5431 to 114.0579),
        "杭州" to (30.2741 to 120.1551), "南京" to (32.0603 to 118.7969),
        "成都" to (30.5728 to 104.0668), "重庆" to (29.5630 to 106.5516),
        "武汉" to (30.5928 to 114.3055), "西安" to (34.3416 to 108.9398),
        "苏州" to (31.2989 to 120.5853), "天津" to (39.3434 to 117.3616),
        "长沙" to (28.2282 to 112.9388), "郑州" to (34.7466 to 113.6254),
        "青岛" to (36.0671 to 120.3826), "大连" to (38.9140 to 121.6147),
        "厦门" to (24.4798 to 118.0894), "福州" to (26.0745 to 119.2965),
        "昆明" to (24.8801 to 102.8329), "贵阳" to (26.6477 to 106.6302),
        "南宁" to (22.8170 to 108.3665), "海口" to (20.0442 to 110.1999),
        "三亚" to (18.2528 to 109.5119), "哈尔滨" to (45.8038 to 126.5350),
        "沈阳" to (41.8057 to 123.4315), "长春" to (43.8171 to 125.3235),
        "石家庄" to (38.0428 to 114.5149), "太原" to (37.8706 to 112.5489),
        "济南" to (36.6512 to 117.1201), "合肥" to (31.8206 to 117.2272),
        "南昌" to (28.6820 to 115.8579), "无锡" to (31.4912 to 120.3119),
        "宁波" to (29.8683 to 121.5440), "温州" to (27.9938 to 120.6994),
        "佛山" to (23.0218 to 113.1219), "东莞" to (23.0207 to 113.7518),
        "珠海" to (22.2707 to 113.5767), "惠州" to (23.1115 to 114.4161),
        "中山" to (22.5159 to 113.3926), "汕头" to (23.3540 to 116.6820),
        "香港" to (22.3193 to 114.1694), "澳门" to (22.1987 to 113.5439)
    )

    /** WMO weather code → 中文天气文字（与和风 textDay 语义对齐，供图标与播报统一） */
    fun wmoText(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "晴间少云"
        2 -> "多云"
        3 -> "阴"
        45 -> "雾"
        48 -> "雾凇"
        51 -> "毛毛雨"
        53 -> "毛毛雨"
        55 -> "浓毛毛雨"
        56 -> "冻毛毛雨"
        57 -> "浓冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66 -> "冻雨"
        67 -> "强冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "雪粒"
        80 -> "小阵雨"
        81 -> "阵雨"
        82 -> "强阵雨"
        85 -> "小阵雪"
        86 -> "阵雪"
        95 -> "雷阵雨"
        96 -> "雷阵雨伴冰雹"
        99 -> "强雷暴伴冰雹"
        else -> "多云"
    }

    /** WMO code → WeatherIconView.Kind 所需的和风 icon 代码（复用既有 12 形态映射） */
    fun wmoToIconCode(code: Int): String = when (code) {
        0, 1 -> "0"          // 晴
        2 -> "4"             // SUN_CLOUD
        3 -> "8"             // CLOUD
        45, 48 -> "500"      // 雾
        51, 53, 55, 56, 57 -> "13"   // 小雨
        61 -> "13"; 63 -> "14"; 65 -> "17"; 66, 67 -> "404" // 雨 / 冻雨
        71, 77 -> "51"; 73 -> "53"; 75 -> "54"       // 小/中/大雪
        80 -> "12"; 81 -> "12"; 82 -> "15"           // 阵雨
        85 -> "51"; 86 -> "54" // 阵雪
        95, 96, 99 -> "30"   // 雷暴
        else -> "4"
    }

    /**
     * 城市名 → (lat, lon)：
     *  内置表优先（零网络）→ Open-Meteo 地理编码（中文 language=zh，首选中国 admin 区）
     */
    suspend fun geocode(city: String): Pair<Double, Double> {
        val c = city.removeSuffix("市").removeSuffix("区").trim()
        cityCoords[c]?.let { return it }
        cityCoords[city.trim()]?.let { return it }
        return try {
            val url = "https://geocoding-api.open-meteo.com/v1/search?name=" +
                    java.net.URLEncoder.encode(c, "UTF-8") +
                    "&count=10&language=zh&format=json"
            val arr = JSONObject(Http.get(url, emptyMap())).optJSONArray("results")
                ?: throw Exception("未找到城市 $city")
            // 中国城市重名概率高（如 worldwide 的 Alexandria）：优先 country_code==CN 的第一条
            var picked: JSONObject? = null
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optString("country_code") == "CN") { picked = r; break }
                if (picked == null) picked = r
            }
            picked ?: throw Exception("未找到城市 $city")
            picked.optDouble("latitude") to picked.optDouble("longitude")
        } catch (e: Exception) {
            Log.w(TAG, "地理编码失败: ${e.message?.take(60)}")
            throw e
        }
    }

    /**
     * 实况 + 多日预报一次请求（forecast 端点 current + daily 合并，省一次往返）。
     * day: 0=今天实况 / 1=明天 / 2=后天。
     * 返回口语化中文（工具回给 LLM 整合；ClockWeather 走结构化拿法不经过这里）。
     */
    suspend fun weatherText(city: String, day: Int): String {
        val (lat, lon) = geocode(city)
        val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&forecast_days=4&timezone=Asia%2FShanghai"
        val j = JSONObject(Http.get(url, emptyMap()))
        if (day == 0) {
            val cur = j.getJSONObject("current")
            val text = wmoText(cur.optInt("weather_code"))
            val temp = trimNum(cur.optDouble("temperature_2m"))
            val feel = trimNum(cur.optDouble("apparent_temperature"))
            val hum = trimNum(cur.optDouble("relative_humidity_2m"))
            val trend = try { "，" + dailyBrief(j, 0) } catch (e: Exception) { "" }
            return "${city}当前$text，气温${temp}度，体感${feel}度，湿度${hum}%$trend"
        }
        val label = if (day == 1) "明天" else "后天"
        return "$city$label" + dailyBrief(j, day)
    }

    /** 某日预报简报：如「多云，15到25度，降水概率30%，建议带伞」 */
    private fun dailyBrief(j: JSONObject, dayIndex: Int): String {
        val daily = j.getJSONObject("daily")
        val code = daily.getJSONArray("weather_code").optInt(dayIndex)
        val tMax = trimNum(daily.getJSONArray("temperature_2m_max").optDouble(dayIndex))
        val tMin = trimNum(daily.getJSONArray("temperature_2m_min").optDouble(dayIndex))
        val text = wmoText(code)
        val pop = daily.optJSONArray("precipitation_probability_max")?.optInt(dayIndex) ?: -1
        val popText = if (pop >= 0) "，降水概率${pop}%" else ""
        val rain = if (Regex("[雨雪]").containsMatchIn(text)) "，可能有雨雪记得带伞" else ""
        val name = if (dayIndex == 0) "今天" else ""
        return "$name$text，${tMin}到${tMax}度$popText$rain"
    }

    /** 空气质量：CAMS PM2.5/PM10/US AQI（中国区 US AQI 主要由 PM2.5 折算） */
    suspend fun airText(city: String): String {
        val (lat, lon) = geocode(city)
        val url = "https://air-quality-api.open-meteo.com/v1/air-quality" +
                "?latitude=$lat&longitude=$lon&current=pm10,pm2_5,us_aqi&timezone=Asia%2FShanghai"
        val cur = JSONObject(Http.get(url, emptyMap())).getJSONObject("current")
        val pm25 = trimNum(cur.optDouble("pm2_5"))
        val pm10 = trimNum(cur.optDouble("pm10"))
        val usAqi = cur.optDouble("us_aqi")
        val aqi = if (!usAqi.isFinite() || usAqi < 0) "--" else usAqi.roundToInt().toString()
        val (level, advice) = aqiLevel(usAqi)
        return "${city}空气质量：US AQI $aqi（$level），PM2.5 ${pm25}，PM10 ${pm10}${advice}"
    }

    /** US AQI 分级与一条健康建议 */
    private fun aqiLevel(v: Double): Pair<String, String> = when {
        !v.isFinite() || v < 0 -> "未知" to ""
        v <= 50 -> "优" to "，空气很好，适合开窗与户外活动"
        v <= 100 -> "良" to "，一般人群可正常活动"
        v <= 150 -> "对敏感人群不健康" to "，敏感人群减少户外剧烈运动"
        v <= 200 -> "不健康" to "，建议减少户外活动"
        v <= 300 -> "非常不健康" to "，尽量留在室内并关窗"
        else -> "危险" to "，避免外出，室内开净化器"
    }

    /** 日出日落（forecast 端点 daily=sunrise,sunset） */
    suspend fun sunText(city: String, dayOffset: Int): String {
        val (lat, lon) = geocode(city)
        val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lat&longitude=$lon&daily=sunrise,sunset" +
                "&forecast_days=3&timezone=Asia%2FShanghai"
        val daily = JSONObject(Http.get(url, emptyMap())).getJSONObject("daily")
        val sunrise = daily.getJSONArray("sunrise").optString(dayOffset).takeLast(5)
        val sunset = daily.getJSONArray("sunset").optString(dayOffset).takeLast(5)
        if (sunrise.isBlank() || sunset.isBlank()) throw Exception("日出日落数据为空")
        val label = when (dayOffset) { 1 -> "明天"; 2 -> "后天"; else -> "今天" }
        return "${city}${label}日出 ${sunrise}，日落 ${sunset}（天黑大约在日落半小时后）"
    }

    /** 双精度转短字符串（18.0→"18"，17.5→"17.5"）；ClockWeather 组装同用 */
    fun trimNumPublic(v: Double): String =
        if (v.isNaN()) "--"
        else if (v == v.toLong().toDouble()) v.toLong().toString()
        else String.format(Locale.US, "%.1f", v)

    private fun trimNum(v: Double): String = trimNumPublic(v)
}
