package com.example.elderlyassistant

import java.util.Calendar

/**
 * 节日问候：进入陪聊界面时，判断当日是否为老人相关节日，
 * 若是，则在开场问候后追加一句祝福语。
 *
 * 农历节日（春节/中秋/重阳）无法通过公历公式计算，采用查表（近 6 年），
 * 日期如有出入请对照当年日历修正；到期后往下补年份即可。
 */
object Festival {

    // 农历节日 → (年份 → (月, 日))
    private val lunarFestivals = mapOf(
        "春节" to mapOf(
            2025 to (1 to 29), 2026 to (2 to 17), 2027 to (2 to 6),
            2028 to (1 to 26), 2029 to (2 to 13), 2030 to (2 to 3)
        ),
        "中秋节" to mapOf(
            2025 to (10 to 6), 2026 to (9 to 25), 2027 to (9 to 15),
            2028 to (10 to 3), 2029 to (9 to 22), 2030 to (9 to 12)
        ),
        "重阳节" to mapOf(
            2025 to (10 to 29), 2026 to (10 to 18), 2027 to (10 to 8),
            2028 to (10 to 26), 2029 to (10 to 16), 2030 to (10 to 5)
        )
    )

    /** 今天的节日祝福语；不是节日返回 null */
    fun todayGreeting(): String? {
        val cal = Calendar.getInstance()
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)

        // 1) 公历固定节日
        if (month == 1 && day == 1) return "祝您新年快乐！"
        if (month == 10 && day == 1) return "祝您国庆节快乐！"

        // 2) 农历节日（查表）
        for ((name, table) in lunarFestivals) {
            val md = table[year] ?: continue
            if (md.first == month && md.second == day) return "祝您${name}快乐！"
        }

        // 3) 母亲节（5 月第 2 个周日）/ 父亲节（6 月第 3 个周日）
        if (month == 5 && isNthSunday(cal, 2)) return "祝您母亲节快乐！"
        if (month == 6 && isNthSunday(cal, 3)) return "祝您父亲节快乐！"

        return null
    }

    /** 今天是不是当月第 [nth] 个周日 */
    private fun isNthSunday(cal: Calendar, nth: Int): Boolean {
        if (cal.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) return false
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return day > (nth - 1) * 7 && day <= nth * 7
    }
}
