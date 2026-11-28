package com.openaudio.assistant.core

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 时钟页天气数据（复用和风免费 Key 与 QWeather 底座）：
 *  - 取 3 天预报 + 城市；本地文件缓存 30 分钟（时钟页常亮夜挂，30 分钟平衡新鲜度与额度）
 *  - Key 未配/失败返回 null（时钟页优雅隐藏天气卡，不影响其他功能）
 *  - 供 ClockActivity 轮询调用：线程安全，命中缓存零网络
 */
object ClockWeather {

    private const val TAG = "ClockWeather"
    private const val CACHE_FILE = "clock_weather.json"
    private const val TTL_MS = 30 * 60 * 1000L

    data class Day(
        val dateLabel: String,      // "今天" / "明天" / "后天"
        val weekLabel: String,      // "周六"
        val iconCode: String,       // 和风天气代码（WeatherIconView 映射用）
        val textDay: String,        // 白天天气文字
        val tempMin: String,
        val tempMax: String
    )

    data class Info(
        val city: String,
        val days: List<Day>,
        val fetchedAt: Long
    )

    /** 取天气（缓存优先，过期后台刷新由调用方触发）；失败/null=不显示 */
    fun get(context: Context): Info? {
        val ctx = context.applicationContext
        // 缓存未过期直接用
        readCache(ctx)?.let { if (System.currentTimeMillis() - it.fetchedAt < TTL_MS) return it }
        // 无缓存或过期：尝试同步取一次（快速失败，时钟页不被网络卡住）
        return try {
            kotlinx.coroutines.runBlocking { fetch(ctx) }
        } catch (e: Exception) {
            Log.w(TAG, "天气获取失败（用旧缓存或隐藏）: ${e.message?.take(60)}")
            readCache(ctx)   // 拉新失败但有旧缓存（超期也用，总比空白好）
        }
    }

    /** 是否需要刷新（无缓存或已过期）——调用方决定是否起后台线程 */
    fun needRefresh(context: Context): Boolean {
        val c = readCache(context.applicationContext) ?: return true
        return System.currentTimeMillis() - c.fetchedAt >= TTL_MS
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
        if (!QWeather.ready()) throw IllegalStateException("未配置和风 Key")
        val city = Config.quickWeatherCity()
        if (city.isBlank()) throw IllegalStateException("未知城市")
        val locId = QWeather.geoLookup(city)
        val json = QWeather.get("v7/weather/3d?location=$locId")
        val daily = json.optJSONArray("daily") ?: throw IllegalStateException("预报为空")
        val days = ArrayList<Day>(daily.length())
        val today = java.util.Calendar.getInstance()
        for (i in 0 until minOf(3, daily.length())) {
            val d = daily.getJSONObject(i)
            val fxDate = d.optString("fxDate")   // 2026-11-28
            val cal = (today.clone() as java.util.Calendar)
            // 和风 fxDate 与本地日历对齐：直接解析预报日期推算 label
            val parts = fxDate.split("-")
            if (parts.size == 3) {
                cal.set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt())
            }
            val diff = ((cal.timeInMillis - todayClean(today)) / 86400000L).toInt()
            val label = when (diff) {
                0 -> "今天"; 1 -> "明天"; 2 -> "后天"; else -> fxDate.substring(5).replace("-", "/")
            }
            val week = java.text.SimpleDateFormat("EEE", java.util.Locale.CHINA).format(cal.time)
            days.add(
                Day(
                    dateLabel = label,
                    weekLabel = week,
                    iconCode = d.optString("iconDay", "99"),
                    textDay = d.optString("textDay"),
                    tempMin = d.optString("tempMin"),
                    tempMax = d.optString("tempMax")
                )
            )
        }
        val info = Info(city.removeSuffix("市"), days, System.currentTimeMillis())
        writeCache(ctx, info)
        Log.d(TAG, "天气已刷新：$city ${days.size}天")
        return info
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
                put("ts", info.fetchedAt)
                put("days", org.json.JSONArray().apply {
                    info.days.forEach { d ->
                        put(JSONObject().apply {
                            put("l", d.dateLabel); put("w", d.weekLabel)
                            put("ic", d.iconCode); put("t", d.textDay)
                            put("mn", d.tempMin); put("mx", d.tempMax)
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
                        d.optString("t"), d.optString("mn"), d.optString("mx"))
                )
            }
            Info(json.optString("city"), days, json.optLong("ts", 0L))
        } catch (e: Exception) {
            null
        }
    }
}
