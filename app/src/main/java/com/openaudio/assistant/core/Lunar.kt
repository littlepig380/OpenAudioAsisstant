package com.openaudio.assistant.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 公历 → 农历转换（有效范围 1900-01-31 ~ 2100-12-31）。
 *
 * 数据表移植自开源库 calendar.js（github.com/jjonline/calendar.js，GPL-3.0）
 * 的 src/constant/Lunar.js（2026-11 抓取版本，含 2057 年 0x06aa0 修正），
 * 算法与该库 solar2lunar 函数逐行对应，未做任何自造数据。
 *
 * 表项位含义（16 进制布局）：
 *  - bits 0-3  ：闰月月份（0 = 当年无闰月）
 *  - bit 4-15 ：正月至腊月大小月标志（1 = 30 天，0 = 29 天；bit4=正月…bit15=腊月）
 *  - bit 16   ：闰月大小（1 = 30 天，0 = 29 天）
 */
object Lunar {

    /** 农历数据表：下标 = 年份 - 1900（1900..2100 共 201 项） */
    private val LUNAR_INFO = intArrayOf(
        // 1900-1909
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2,
        // 1910-1919
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
        // 1920-1929
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
        // 1930-1939
        0x06566, 0x0d4a0, 0x0ea50, 0x16a95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
        // 1940-1949
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
        // 1950-1959
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0,
        // 1960-1969
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
        // 1970-1979
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6,
        // 1980-1989
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
        // 1990-1999
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0,
        // 2000-2009
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
        // 2010-2019
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
        // 2020-2029
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
        // 2030-2039
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
        // 2040-2049
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
        // 2050-2059
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06aa0, 0x1a6c4, 0x0aae0,
        // 2060-2069
        0x092e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
        // 2070-2079
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
        // 2080-2089
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
        // 2090-2099
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252,
        // 2100
        0x0d520
    )

    private val MONTHS = arrayOf(
        "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "冬月", "腊月"
    )

    private val DAYS = arrayOf(
        "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    )

    private val GAN = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")
    private val ZHI = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
    private val ANIMALS = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")

    data class LunarDate(val year: Int, val month: Int, val day: Int, val isLeapMonth: Boolean)

    private fun info(y: Int): Int = LUNAR_INFO[y - 1900]

    /** 农历 y 年闰哪个月（0 = 无闰月） */
    fun leapMonth(y: Int): Int = info(y) and 0xF

    /** 农历 y 年闰月天数（无闰月返回 0） */
    fun leapDays(y: Int): Int =
        if (leapMonth(y) != 0) { if (info(y) and 0x10000 != 0) 30 else 29 } else 0

    /** 农历 y 年 m 月天数（m ∈ 1..12，不含闰月） */
    fun monthDays(y: Int, m: Int): Int = if (info(y) and (0x10000 shr m) != 0) 30 else 29

    /** 农历 y 年总天数（12 个月 + 可能的闰月） */
    fun yearDays(y: Int): Int {
        var sum = 348
        var bit = 0x8000
        while (bit > 0x8) {          // bit15..bit4：正月至腊月大小月
            if (info(y) and bit != 0) sum++
            bit = bit shr 1
        }
        return sum + leapDays(y)
    }

    /**
     * 公历 → 农历。算法与 calendar.js solar2lunar 逐行对应：
     * 天数差 → 逐农历年扣减定年 → 当年逐月扣减定月（含闰月）→ 余数定日。
     * 范围外返回 null。
     */
    fun solarToLunar(sy: Int, sm: Int, sd: Int): LunarDate? {
        val base: LocalDate
        val target: LocalDate
        try {
            base = LocalDate.of(1900, 1, 31)
            target = LocalDate.of(sy, sm, sd)
        } catch (e: Exception) {
            return null
        }
        if (target.isBefore(base) || target.year > 2100) return null
        var off = ChronoUnit.DAYS.between(base, target).toInt()

        // ---- 定年（calendar.js：循环后对负余数回退一步，year = 循环变量本身） ----
        var y = 1900
        var temp = 0
        while (y < 2101 && off > 0) {
            temp = yearDays(y)
            off -= temp
            y++
        }
        if (off < 0) {
            off += temp
            y--
        }
        if (off < 0 || y > 2100) return null   // 防御：目标超出数据表覆盖
        val lunarYear = y
        val leap = leapMonth(lunarYear)

        // ---- 定月（当年逐月扣减；闰月按 calendar.js 顺序插在 leap+1 位） ----
        var m = 1
        var isLeap = false
        while (m < 13 && off > 0) {
            if (leap > 0 && m == leap + 1 && !isLeap) {
                m--
                isLeap = true
                temp = leapDays(lunarYear)
            } else {
                temp = monthDays(lunarYear, m)
            }
            if (isLeap && m == leap + 1) isLeap = false
            off -= temp
            m++
        }
        if (off == 0 && leap > 0 && m == leap + 1) {
            if (isLeap) isLeap = false
            else {
                isLeap = true
                m--
            }
        }
        if (off < 0) {
            off += temp
            m--
        }
        return LunarDate(lunarYear, m, off + 1, isLeap)
    }

    /** 干支纪年（按农历年；公元 4 年为甲子年 → (年-4) 取模） */
    fun ganzhiYear(lunarYear: Int): String =
        GAN[(lunarYear - 4) % 10] + ZHI[(lunarYear - 4) % 12]

    /** 生肖（按农历年） */
    fun zodiac(lunarYear: Int): String = ANIMALS[(lunarYear - 4) % 12]

    /** 农历月名（含闰月前缀），如 "十月"、"闰六月" */
    fun monthName(m: Int, isLeap: Boolean): String =
        (if (isLeap) "闰" else "") + MONTHS[m.coerceIn(1, 12) - 1]

    /** 农历日名，如 "初一"、"十七"、"三十" */
    fun dayName(d: Int): String = DAYS[d.coerceIn(1, 30) - 1]

    /** 一行式描述："农历十月十七 · 丙午马年"；范围外返回 null */
    fun describe(sy: Int, sm: Int, sd: Int): String? {
        val l = solarToLunar(sy, sm, sd) ?: return null
        return "农历${monthName(l.month, l.isLeapMonth)}${dayName(l.day)} · " +
                "${ganzhiYear(l.year)}${zodiac(l.year)}年"
    }
}
