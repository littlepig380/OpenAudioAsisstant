package com.openaudio.assistant.core

import com.openaudio.assistant.core.AppLog as Log
import java.util.Calendar
import java.util.GregorianCalendar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 快速回答路由（确定性 100% 的问题本地直答）：
 *  - 时间/日期/星期/节假日：本地时钟与日历直读，毫秒级零 Token零搜索
 *    （LLM 无时钟感知，不注入时间会幻觉编造；这类问题也不消耗搜索额度）
 *  - 天气已改由 LLM 工具路由（WeatherTool.get_weather function calling），
 *    不再用关键词直答：意图覆盖更准（无「天气」字眼的问法也能路由），
 *    由大模型拿到结构化天气数据后口语化整合输出
 *  - 不命中返回 null，对话链路照常走 LLM+搜索
 *  - 闹钟/日程类保持 LLM 处理（需自然语言解析与记忆上下文）
 */
object QuickAnswer {

    private const val TAG = "QuickAnswer"

    /** 时段称呼（口语播报用） */
    private fun periodName(hour: Int): String = when (hour) {
        in 0..4 -> "凌晨"
        in 5..8 -> "早上"
        in 9..11 -> "上午"
        12 -> "中午"
        in 13..17 -> "下午"
        in 18..22 -> "晚上"
        else -> "深夜"
    }

    /** 唤醒词可能与问题粘连（ASR 单句输出，如「柚子同学现在几点了」），先剥掉唤醒词前缀 */
    private fun stripWakeWord(q: String): String {
        val kw = Config.wakeKeyword()
        var t = q.trim()
        if (kw.isNotBlank() && t.startsWith(kw)) {
            t = t.removePrefix(kw).trim()
        }
        return t
    }

    /** 解析「今天/明天/后天/昨天/大后天/前天/周X」等相对日期；null=未命中或超 ±7 天 */
    private fun parseDay(q: String, now: Calendar): Calendar? {
        val hasDateWord = q.contains("今天") || q.contains("现在") || q.contains("当下") ||
                q.contains("明天") || q.contains("次日") || q.contains("后天") ||
                q.contains("昨天") || q.contains("前天") || q.contains("大后天") ||
                q.contains("本周") || q.contains("下周") || q.contains("这周") ||
                q.contains("周末")
        val weekday = Regex("(周|星期|礼拜)([一二三四五六日天])").find(q)
            ?.let { m ->
                "一二三四五六日天".indexOf(m.groupValues[2]).let { if (it == 6) 0 else it + 1 }
            }

        if (!hasDateWord && weekday == null) return null
        val c = (now.clone() as Calendar)
        when {
            q.contains("大后天") -> c.add(Calendar.DAY_OF_MONTH, 3)
            q.contains("后天") -> c.add(Calendar.DAY_OF_MONTH, 2)
            q.contains("明天") || q.contains("次日") -> c.add(Calendar.DAY_OF_MONTH, 1)
            q.contains("昨天") -> c.add(Calendar.DAY_OF_MONTH, -1)
            q.contains("前天") -> c.add(Calendar.DAY_OF_MONTH, -2)
        }
        if (weekday != null) {
            // 本周内的目标周X（顺推到最近的该星期几）
            var delta = (weekday - c.get(Calendar.DAY_OF_WEEK) + 7) % 7
            if (q.contains("下周")) delta += 7
            if (q.contains("周末") && weekday !in 6..7) return null
            c.add(Calendar.DAY_OF_MONTH, delta)
        }
        // 超出 ±7 天的问句不是简单日期问题（可能是「下周三要干嘛」之类的安排类）
        val diff = daysDiff(now, c)
        return if (kotlin.math.abs(diff) <= 7) c else null
    }

    private fun daysDiff(a: Calendar, b: Calendar): Int {
        val da = GregorianCalendar(a.get(Calendar.YEAR), a.get(Calendar.MONTH), a.get(Calendar.DAY_OF_MONTH))
        val db = GregorianCalendar(b.get(Calendar.YEAR), b.get(Calendar.MONTH), b.get(Calendar.DAY_OF_MONTH))
        return ((db.timeInMillis - da.timeInMillis) / 86400000L).toInt()
    }

    /** 尝试快速直答；null=不命中（调用方照常走 LLM） */
    suspend fun answer(q: String): String? {
        if (!Config.quickEnabled()) return null
        val text = stripWakeWord(q)
        if (text.length > 30) return null              // 长句大概率开放性问题，不做本地臆测
        val now = Calendar.getInstance()

        // ---- 时间（现在几点） ----
        if (Regex("(几点|时间|时候)").containsMatchIn(text) &&
            !text.contains("日期") && !text.contains("几号") && !text.contains("星期")) {
            val t = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
            val h = now.get(Calendar.HOUR_OF_DAY)
            Log.d(TAG, "quick: 时间本地直答")
            return "现在是${periodName(h)}$t。"
        }

        // （天气不在此直答：已改由 LLM 工具路由 WeatherTool.get_weather）

        // ---- 日期/星期/节假日 ----
        val day = parseDay(text, now) ?: return null
        val df = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
        val dateStr = SimpleDateFormat("M月d日", Locale.CHINA).format(day.time)
        val weekStr = SimpleDateFormat("EEEE", Locale.CHINA).format(day.time)
        val diff = daysDiff(now, day)
        val relative = when (diff) {
            0 -> "今天"
            1 -> "明天"
            2 -> "后天"
            -1 -> "昨天"
            -2 -> "前天"
            else -> dateStr
        }
        val isTimeDate = text.contains("几号") || text.contains("几号") || text.contains("日期") ||
                text.contains("星期") || text.contains("周几") || text.contains("礼拜") ||
                text.contains("什么日子") || text.contains("几月") ||
                Regex("(是不是|算不算|要|得|需不需要)+(.*)*(节假日|休息|上班|上学|工作日)").containsMatchIn(text)
        if (!isTimeDate) return null

        // 节假日与补班（周末/法定节假日/调休）
        val holiday = HolidayLookup.of(day)
        val schedule = when {
            holiday?.isRest == true -> "是${holiday.name}假期，不用上班"
            holiday?.isWorkday == true -> "是${holiday.name}调休补班日，要上班"
            else -> when (day.get(Calendar.DAY_OF_WEEK)) {
                Calendar.SUNDAY, Calendar.SATURDAY -> "是周末，不用上班"
                else -> null
            }
        }

        val sb = StringBuilder("${relative}是${dateStr}，${weekStr}")
        if (Regex("(几点|时间)").containsMatchIn(text) && !text.contains("天气")) {
            sb.append("。现在时间是")
                .append(SimpleDateFormat("HH:mm", Locale.CHINA).format(Date()))
        }
        if (schedule != null && Regex("(上班|休息|节假日|假期|工作日|上学|放假)").containsMatchIn(text)) {
            sb.append("，").append(schedule)
        }
        Log.d(TAG, "quick: 日期本地直答 $relative $dateStr $weekStr holiday=${holiday?.name}")
        return sb.toString() + "。"
    }
}

/**
 * 节假日查询（本地历法表，2025~2027 含国务院调休安排）。
 * 数据在 HolidayData.kt；查询逻辑薄封装。
 */
object HolidayLookup {
    fun of(day: Calendar): Holiday? = HolidayData.of(
        day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1, day.get(Calendar.DAY_OF_MONTH)
    )
}

data class Holiday(
    val name: String,
    val isRest: Boolean,     // true=休（法定假日/周末调休）
    val isWorkday: Boolean   // true=班（调休补班）
)
