package com.openaudio.assistant.core

import android.content.Context
import com.openaudio.assistant.core.AppLog as Log
import com.openaudio.assistant.providers.Http
import org.json.JSONObject
import java.io.File

/**
 * 时钟页天气数据（双源：默认 Open-Meteo 免 Key；通用设置可选和风）：
 *  - 取实况、湿度及最多 7 天预报；本地文件缓存 30 分钟
 *  - 两源均失败返回 null（时钟页优雅处理，不影响其他功能）
 *  - 供 ClockActivity 轮询调用：线程安全，命中缓存零网络
 */
object ClockWeather {

    private const val TAG = "ClockWeather"
    private const val CACHE_FILE = "clock_weather.json"
    private const val AIR_CACHE_FILE = "clock_air.json"
    private const val TTL_MS = 30 * 60 * 1000L

    data class Day(
        val dateLabel: String,      // "今天" / "明天" / "后天"
        val weekLabel: String,      // "周六"
        val iconCode: String,       // 天气图标代码（和风 icon 体系；Open-Meteo WMO 已映射）
        val textDay: String,        // 白天天气文字
        val tempMin: String,
        val tempMax: String,
        val pop: String = ""        // 降水概率（Open-Meteo 源有：如「30」；和风源空）
    )

    data class Info(
        val city: String,
        val nowText: String = "",   // 当前实况短文字（如「多云 18°」）
        val nowIcon: String = "",   // 实况图标代码
        val days: List<Day>,
        val fetchedAt: Long,
        val humidity: String = "",
        val cacheVersion: Int = 3,
        val source: String = "",
        val air: Air? = null
    )

    data class Air(val index: Int, val category: String, val standard: String)

    private fun selectedSource() = if (Config.useQWeather()) "qweather" else "openmeteo"
    private fun sameLocalDay(timestamp: Long): Boolean {
        val cached = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
        val current = java.util.Calendar.getInstance()
        return cached.get(java.util.Calendar.YEAR) == current.get(java.util.Calendar.YEAR) &&
            cached.get(java.util.Calendar.DAY_OF_YEAR) == current.get(java.util.Calendar.DAY_OF_YEAR)
    }
    private fun airCacheFile(ctx: Context) = File(ctx.filesDir, AIR_CACHE_FILE)

    private fun cachedAir(ctx: Context, city: String, source: String): Air? = try {
        val json = JSONObject(airCacheFile(ctx).readText())
        val age = System.currentTimeMillis() - json.optLong("ts", 0L)
        if (json.optString("city") != city || json.optString("source") != source || age !in 0 until TTL_MS) null
        else Air(json.getInt("index"), json.getString("category"), json.getString("standard"))
    } catch (_: Exception) { null }

    fun needAirRefresh(context: Context): Boolean {
        val city = Config.quickWeatherCity().removeSuffix("市")
        return city.isNotBlank() && cachedAir(context.applicationContext, city, selectedSource()) == null
    }

    /** 空气质量单独刷新，失败不影响天气；仅使用相同城市与来源的有效缓存。 */
    fun refreshAir(context: Context): Boolean {
        val ctx = context.applicationContext
        val city = Config.quickWeatherCity().removeSuffix("市")
        val source = selectedSource()
        if (city.isBlank()) return false
        return try {
            val air = kotlinx.coroutines.runBlocking {
                if (source == "qweather") {
                    try {
                        val id = QWeather.geoLookup(city)
                        val now = QWeather.get("v7/air/now?location=$id").getJSONObject("now")
                        val index = now.optInt("aqi", -1)
                        require(index >= 0)
                        val category = now.optString("category").ifBlank { now.optString("qlty") }
                            .ifBlank { chinaAirLevel(index) }
                        Air(index, category, "AQI")
                    } catch (e: Exception) {
                        Log.w(TAG, "和风空气质量获取失败，尝试 Open-Meteo: ${e.message?.take(60)}")
                        fetchOpenMeteoAir(city)
                    }
                } else fetchOpenMeteoAir(city)
            }
            if (Config.quickWeatherCity().removeSuffix("市") != city || selectedSource() != source) return false
            airCacheFile(ctx).writeText(JSONObject().put("city", city).put("source", source)
                .put("index", air.index).put("category", air.category).put("standard", air.standard)
                .put("ts", System.currentTimeMillis()).toString())
            true
        } catch (e: Exception) {
            Log.w(TAG, "空气质量获取失败: ${e.message?.take(60)}")
            false
        }
    }

    private fun chinaAirLevel(index: Int): String = when {
        index <= 50 -> "优"; index <= 100 -> "良"; index <= 150 -> "轻度污染"
        index <= 200 -> "中度污染"; index <= 300 -> "重度污染"; else -> "严重污染"
    }

    private suspend fun fetchOpenMeteoAir(city: String): Air {
        val (lat, lon) = OpenMeteo.geocode(city)
        val url = "https://air-quality-api.open-meteo.com/v1/air-quality" +
            "?latitude=$lat&longitude=$lon&current=us_aqi&timezone=auto"
        val value = JSONObject(Http.get(url, emptyMap())).getJSONObject("current").optDouble("us_aqi")
        require(value.isFinite() && value >= 0)
        val index = kotlin.math.round(value).toInt()
        val level = when {
            index <= 50 -> "优"
            index <= 100 -> "良"
            index <= 150 -> "敏感人群不健康"
            index <= 200 -> "不健康"
            index <= 300 -> "非常不健康"
            else -> "危险"
        }
        return Air(index, level, "US AQI")
    }

    /** 仅读取缓存；网络刷新由调用方在后台执行。 */
    fun get(context: Context): Info? {
        val ctx = context.applicationContext
        val info = readCache(ctx) ?: return null
        val city = Config.quickWeatherCity().removeSuffix("市")
        val source = selectedSource()
        if (info.city != city || (info.source != source && !(info.source.isBlank() && source == "qweather")) ||
            !sameLocalDay(info.fetchedAt)) return null
        return info.copy(air = cachedAir(ctx, city, source))
    }

    /** 是否需要刷新（无缓存或已过期）——调用方决定是否起后台线程 */
    fun needRefresh(context: Context): Boolean {
        val c = readCache(context.applicationContext) ?: return true
        val city = Config.quickWeatherCity().removeSuffix("市")
        val source = if (Config.useQWeather()) "qweather" else "openmeteo"
        return c.cacheVersion < 3 || c.city != city || c.source != source || !sameLocalDay(c.fetchedAt) ||
            c.fetchedAt > System.currentTimeMillis() ||
            System.currentTimeMillis() - c.fetchedAt >= TTL_MS
    }

    /** 后台刷新入口（线程里调）：拉新并写缓存；失败静默保留旧值 */
    fun refresh(context: Context): Info? {
        val ctx = context.applicationContext
        return try {
            kotlinx.coroutines.runBlocking { fetch(ctx) }
        } catch (e: Exception) {
            Log.w(TAG, "后台刷新失败: ${e.message?.take(60)}")
            null
        }
    }

    private suspend fun fetch(ctx: Context): Info {
        val city = Config.quickWeatherCity()
        if (city.isBlank()) throw IllegalStateException("未知城市")
        val source = selectedSource()
        val info = (if (source == "qweather") {
            try { fetchQWeather(city) } catch (e: Exception) {
                Log.w(TAG, "和风失败，降级 Open-Meteo: ${e.message?.take(60)}")
                fetchOpenMeteo(city)
            }
        } else {
            fetchOpenMeteo(city)
        }).copy(source = source)
        check(Config.quickWeatherCity() == city && selectedSource() == source) { "天气设置已更改" }
        writeCache(ctx, info)
        Log.d(TAG, "天气已刷新：$city ${info.days.size}天 ${info.nowText}")
        return info
    }

    /** Open-Meteo 路径：实况 + 7 天预报一次请求（免 Key） */
    private suspend fun fetchOpenMeteo(city: String): Info {
        val (lat, lon) = OpenMeteo.geocode(city)
        val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&forecast_days=7&timezone=Asia%2FShanghai"
        val j = JSONObject(Http.get(url, emptyMap()))
        val cur = j.getJSONObject("current")
        val curCode = cur.optInt("weather_code")
        val curTemp = OpenMeteo.wmoText(curCode) + " " +
                OpenMeteo.trimNumPublic(cur.optDouble("temperature_2m"))
        return build(
            city, humidity = if (cur.isNull("relative_humidity_2m")) "" else cur.optString("relative_humidity_2m"),
            nowText = curTemp, nowIcon = when {
                cur.optInt("is_day", 1) == 0 && curCode in 0..1 -> "150"
                cur.optInt("is_day", 1) == 0 && curCode == 2 -> "151"
                else -> OpenMeteo.wmoToIconCode(curCode)
            },
            dates = dailyDates(j), codes = dailyCodes(j), texts = null, pop = dailyPop(j),
            tmin = dailyArr(j, "temperature_2m_min"), tmax = dailyArr(j, "temperature_2m_max")
        )
    }

    // Open-Meteo 响应辅助（daily 均为数组）
    private fun dailyDates(j: JSONObject): List<String> {
        val a = j.getJSONObject("daily").getJSONArray("time")
        return (0 until a.length()).map { a.optString(it) }
    }

    private fun dailyCodes(j: JSONObject): List<Int> {
        val a = j.getJSONObject("daily").getJSONArray("weather_code")
        return (0 until a.length()).map { a.optInt(it) }
    }

    private fun dailyPop(j: JSONObject): List<String> {
        val d = j.getJSONObject("daily")
        val a = d.optJSONArray("precipitation_probability_max") ?: return emptyList()
        return (0 until a.length()).map { if (a.isNull(it)) "" else a.optInt(it).toString() }
    }

    private fun dailyArr(j: JSONObject, field: String): List<String> {
        val a = j.getJSONObject("daily").getJSONArray(field)
        return (0 until a.length()).map { OpenMeteo.trimNumPublic(a.optDouble(it)) }
    }

    /** 和风路径：优先 7 天预报，账号不支持时回退 3 天。 */
    private suspend fun fetchQWeather(city: String): Info {
        if (!QWeather.ready()) throw IllegalStateException("未配置和风 Key")
        val locId = QWeather.geoLookup(city)
        var humidity = ""
        val now = try {
            val n = QWeather.get("v7/weather/now?location=$locId").getJSONObject("now")
            humidity = n.optString("humidity")
            (n.optString("text") + " " + n.optString("temp")) to n.optString("icon", "99")
        } catch (e: Exception) { "" to "99" }
        val json = try { QWeather.get("v7/weather/7d?location=$locId") }
                   catch (e: Exception) { QWeather.get("v7/weather/3d?location=$locId") }
        val daily = json.optJSONArray("daily") ?: throw IllegalStateException("预报为空")
        val dates = ArrayList<String>(); val codes = ArrayList<String>()
        val texts = ArrayList<String>(); val mins = ArrayList<String>(); val maxs = ArrayList<String>()
        for (i in 0 until minOf(7, daily.length())) {
            val d = daily.getJSONObject(i)
            dates.add(d.optString("fxDate"))
            codes.add(d.optString("iconDay", "99"))
            texts.add(d.optString("textDay"))
            mins.add(d.optString("tempMin")); maxs.add(d.optString("tempMax"))
        }
        return build(
            city, humidity = humidity,
            nowText = now.first, nowIcon = now.second,
            dates = dates, codes = null, texts = texts, pop = emptyList(),
            tmin = mins, tmax = maxs,
            codeStrings = codes
        )
    }

    /** 两源统一组装：codes(Int,WMO) 或 codeStrings(和风icon) 二选一 */
    private fun build(city: String, nowText: String, nowIcon: String, humidity: String,
                      dates: List<String>, codes: List<Int>?, texts: List<String>?,
                      pop: List<String>, tmin: List<String>, tmax: List<String>,
                      codeStrings: List<String>? = null): Info {
        val days = ArrayList<Day>(7)
        val today = java.util.Calendar.getInstance()
        for (i in 0 until minOf(7, dates.size)) {
            val fxDate = dates[i]
            val cal = (today.clone() as java.util.Calendar)
            val parts = fxDate.split("-")
            if (parts.size == 3) {
                cal.set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt())
            }
            val diff = ((cal.timeInMillis - todayClean(today)) / 86400000L).toInt()
            val label = when (diff) {
                0 -> "今天"; 1 -> "明天"; 2 -> "后天"; else -> fxDate.substring(5).replace("-", "/")
            }
            val week = java.text.SimpleDateFormat("EEE", java.util.Locale.CHINA).format(cal.time)
            val icon = codeStrings?.getOrNull(i) ?: (codes?.getOrNull(i)?.let { OpenMeteo.wmoToIconCode(it) } ?: "99")
            val text = texts?.getOrNull(i) ?: (codes?.getOrNull(i)?.let { OpenMeteo.wmoText(it) } ?: "")
            days.add(Day(label, week, icon, text, tmin.getOrElse(i) { "" }, tmax.getOrElse(i) { "" }, pop.getOrElse(i) { "" }))
        }
        return Info(city.removeSuffix("市"), nowText, nowIcon, days, System.currentTimeMillis(), humidity)
    }

    private fun todayClean(cal: java.util.Calendar): Long {
        val c = java.util.Calendar.getInstance()
        c.set(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH), 0, 0, 0)
        c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, CACHE_FILE)

    private fun writeCache(ctx: Context, info: Info) {
        try {
            val json = JSONObject().apply {
                put("city", info.city)
                put("now", info.nowText)
                put("nowIc", info.nowIcon)
                put("humidity", info.humidity)
                put("version", info.cacheVersion)
                put("source", info.source)
                put("ts", info.fetchedAt)
                put("days", org.json.JSONArray().apply {
                    info.days.forEach { d ->
                        put(JSONObject().apply {
                            put("l", d.dateLabel); put("w", d.weekLabel)
                            put("ic", d.iconCode); put("t", d.textDay)
                            put("mn", d.tempMin); put("mx", d.tempMax)
                            put("p", d.pop)
                        })
                    }
                })
            }
            cacheFile(ctx).writeText(json.toString())
        } catch (e: Exception) {
            Log.w(TAG, "缓存写入失败: ${e.message}")
        }
    }

    private fun readCache(ctx: Context): Info? {
        return try {
            val f = cacheFile(ctx)
            if (!f.exists()) return null
            val json = JSONObject(f.readText())
            val arr = json.optJSONArray("days") ?: return null
            val days = ArrayList<Day>(arr.length())
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                days.add(
                    Day(d.optString("l"), d.optString("w"), d.optString("ic"),
                        d.optString("t"), d.optString("mn"), d.optString("mx"), d.optString("p"))
                )
            }
            Info(json.optString("city"), json.optString("now"), json.optString("nowIc"),
                days, json.optLong("ts", 0L), json.optString("humidity"), json.optInt("version", 0), json.optString("source"))
        } catch (e: Exception) {
            null
        }
    }
}
