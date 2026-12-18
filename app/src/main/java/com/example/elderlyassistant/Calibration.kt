package com.example.elderlyassistant

import android.content.Context
import android.graphics.Point

/**
 * 微信底部四个按钮的「校准坐标」存储（SharedPreferences）。
 * 首次使用时由老人依次点击四个按钮，记录真实点击坐标，之后引导都用它，不再依赖屏幕比例估算。
 */
object Calibration {

    /** 微信底部四个入口，按顺序校准 */
    val TABS = listOf("微信", "通讯录", "发现", "我")

    /** 除底部入口外，可单独校准的图标：通讯录顶部搜索框、右上角加号（纯图标 OCR 无法识别，靠坐标） */
    val ICONS = listOf("搜索", "加号")

    /** 完整校准清单（与 GuideManager.calibItems 一致）：缺任何一项都不算校准完成 */
    val ALL_ITEMS = TABS + listOf("搜索", "加号", "相机", "聊天更多", "聊天加号", "聊天头像")

    private const val PREFS = "tab_calibration"
    private const val KEY_X = "x_"
    private const val KEY_Y = "y_"

    fun saveTab(context: Context, tab: String, x: Int, y: Int) {
        prefs(context).edit()
            .putInt(KEY_X + tab, x)
            .putInt(KEY_Y + tab, y)
            .apply()
    }

    /** 取某个按钮的校准坐标；未校准过返回 null */
    fun getTab(context: Context, tab: String): Point? {
        val p = prefs(context)
        if (!p.contains(KEY_X + tab)) return null
        return Point(p.getInt(KEY_X + tab, 0), p.getInt(KEY_Y + tab, 0))
    }

    /** 完整校准清单是否全部完成（中途退出会显示未完成，引导回主页的首次使用卡） */
    fun isCalibrated(context: Context): Boolean =
        ALL_ITEMS.all { prefs(context).contains(KEY_X + it) }

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    /**
     * 校准自检（不依赖屏幕内容）：检查缺项、越界、位置明显不对、模板缺失、不同项坐标重叠。
     * 返回问题列表；空列表表示静态检查通过。
     */
    fun selfCheck(context: Context, screenW: Int, screenH: Int): List<String> {
        val out = mutableListOf<String>()
        val missing = ALL_ITEMS.filter { getTab(context, it) == null }
        if (missing.isNotEmpty()) {
            out.add("未校准：${missing.joinToString("、")}")
            return out
        }
        for (name in ALL_ITEMS) {
            val p = getTab(context, name) ?: continue
            if (p.x < 0 || p.y < 0 || p.x > screenW || p.y > screenH) {
                out.add("「$name」坐标超出屏幕（${p.x},${p.y}）")
            }
        }
        for (tab in TABS) {
            val p = getTab(context, tab) ?: continue
            if (p.y < screenH * 0.7f) out.add("「$tab」不在屏幕底部，可能校准时点错了")
        }
        for (i in 1 until TABS.size) {
            val a = getTab(context, TABS[i - 1]); val b = getTab(context, TABS[i])
            if (a != null && b != null && b.x <= a.x) out.add("底部按钮顺序不对（微信→通讯录→发现→我 应从左到右）")
        }
        for (name in listOf("搜索", "加号", "聊天更多")) {
            val p = getTab(context, name) ?: continue
            if (p.y > screenH * 0.35f) out.add("「$name」应在屏幕上方，坐标看起来不对")
        }
        val missingT = listOf("相机", "聊天更多", "聊天加号").filter { !IconTemplates.has(context, it) }
        if (missingT.isNotEmpty()) out.add("图标模板缺失：${missingT.joinToString("、")}（请重新校准这几项）")
        fun overlap(group: List<String>, label: String) {
            for (i in group.indices) for (j in i + 1 until group.size) {
                val a = getTab(context, group[i]) ?: continue
                val b = getTab(context, group[j]) ?: continue
                if (Math.abs(a.x - b.x) < 24 && Math.abs(a.y - b.y) < 24) {
                    out.add("「${group[i]}」和「${group[j]}」坐标几乎重合（$label）")
                }
            }
        }
        overlap(TABS, "底部按钮")
        overlap(listOf("搜索", "加号"), "顶部")
        overlap(listOf("聊天更多", "聊天加号"), "聊天页")
        return out
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
