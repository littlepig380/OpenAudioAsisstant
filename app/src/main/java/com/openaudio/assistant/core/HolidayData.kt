package com.openaudio.assistant.core

import java.time.LocalDate

/** 中国大陆国务院办公厅已公布的放假与调休安排；未列出的年份不推测。 */
object HolidayData {
    private val days: Map<LocalDate, Holiday> = buildMap {
        fun off(name: String, start: String, end: String = start) {
            var date = LocalDate.parse(start)
            val last = LocalDate.parse(end)
            while (!date.isAfter(last)) {
                put(date, Holiday(name, isRest = true, isWorkday = false))
                date = date.plusDays(1)
            }
        }
        fun work(name: String, vararg dates: String) {
            dates.forEach { put(LocalDate.parse(it), Holiday(name, isRest = false, isWorkday = true)) }
        }

        // https://www.gov.cn/zhengce/zhengceku/202411/content_6986383.htm
        off("元旦", "2025-01-01")
        off("春节", "2025-01-28", "2025-02-04")
        off("清明", "2025-04-04", "2025-04-06")
        off("劳动节", "2025-05-01", "2025-05-05")
        off("端午", "2025-05-31", "2025-06-02")
        off("国庆中秋", "2025-10-01", "2025-10-08")
        work("春节", "2025-01-26", "2025-02-08")
        work("劳动节", "2025-04-27")
        work("国庆中秋", "2025-09-28", "2025-10-11")

        // https://www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm
        off("元旦", "2026-01-01", "2026-01-03")
        off("春节", "2026-02-15", "2026-02-23")
        off("清明", "2026-04-04", "2026-04-06")
        off("劳动节", "2026-05-01", "2026-05-05")
        off("端午", "2026-06-19", "2026-06-21")
        off("中秋", "2026-09-25", "2026-09-27")
        off("国庆", "2026-10-01", "2026-10-07")
        work("元旦", "2026-01-04")
        work("春节", "2026-02-14", "2026-02-28")
        work("劳动节", "2026-05-09")
        work("国庆", "2026-09-20", "2026-10-10")

        // https://www.gov.cn/zhengce/zhengceku/202611/content_7085102.htm
        off("元旦", "2027-01-01", "2027-01-03")
        off("春节", "2027-02-05", "2027-02-13")
        off("清明", "2027-04-03", "2027-04-05")
        off("劳动节", "2027-05-01", "2027-05-05")
        off("端午", "2027-06-09")
        off("中秋", "2027-09-15")
        off("国庆", "2027-10-01", "2027-10-07")
        work("春节", "2027-01-31", "2027-02-14")
        work("劳动节", "2027-05-08")
        work("国庆", "2027-09-26", "2027-10-09")
    }

    fun of(y: Int, m: Int, d: Int): Holiday? =
        try { days[LocalDate.of(y, m, d)] } catch (_: Exception) { null }

    /** 仅连续多日的已公布休假显示“休”，避免把普通周末或未公布的日期当作假期。 */
    fun isMultiDayRest(y: Int, m: Int, d: Int): Boolean {
        val date = try { LocalDate.of(y, m, d) } catch (_: Exception) { return false }
        return days[date]?.isRest == true &&
            (days[date.minusDays(1)]?.isRest == true || days[date.plusDays(1)]?.isRest == true)
    }
}
