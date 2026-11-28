package com.openaudio.assistant.core

import java.time.DayOfWeek
import java.time.LocalDate

/** 节日本身的日期，与调休期间的每个休息日分开计算。 */
object CalendarFestivals {
    private val solar = mapOf(
        "1-1" to "元旦", "2-14" to "情人节", "3-8" to "妇女节",
        "3-12" to "植树节", "5-1" to "劳动节", "5-4" to "青年节",
        "6-1" to "儿童节", "7-1" to "建党节", "8-1" to "建军节",
        "9-10" to "教师节", "10-1" to "国庆节", "12-24" to "平安夜", "12-25" to "圣诞节"
    )
    private val lunar = mapOf(
        "1-1" to "春节", "1-15" to "元宵节", "2-2" to "龙抬头",
        "5-5" to "端午节", "7-7" to "七夕", "7-15" to "中元节",
        "8-15" to "中秋节", "9-9" to "重阳节", "12-8" to "腊八节", "12-23" to "小年"
    )

    fun name(y: Int, m: Int, d: Int, lunarDate: Lunar.LunarDate? = Lunar.solarToLunar(y, m, d)): String? {
        val date = try { LocalDate.of(y, m, d) } catch (_: Exception) { return null }
        // 农历节日只用于平月；除夕以次日是否为正月初一判断大小月。
        if (lunarDate != null && !lunarDate.isLeapMonth) {
            val next = if (lunarDate.month == 12 && lunarDate.day >= 29)
                date.plusDays(1).let { Lunar.solarToLunar(it.year, it.monthValue, it.dayOfMonth) } else null
            if (next != null && next.month == 1 && next.day == 1 && !next.isLeapMonth) return "除夕"
            lunar["${lunarDate.month}-${lunarDate.day}"]?.let { return it }
        }
        solar["$m-$d"]?.let { return it }
        // 20、21 世纪的清明日期近似公式及已知修正。
        if (m == 4 && y in 1901..2099) {
            val yy = y % 100
            val c = if (y < 2000) 5.59 else 4.81
            val qingming = (yy * 0.2422 + c).toInt() - ((yy - 1) / 4) +
                if (y == 1911 || y == 2084) 1 else 0
            if (d == qingming) return "清明节"
        }
        if (date.dayOfWeek == DayOfWeek.SUNDAY && d in 8..14 && m == 5) return "母亲节"
        if (date.dayOfWeek == DayOfWeek.SUNDAY && d in 15..21 && m == 6) return "父亲节"
        return null
    }
}
