package com.example.elderlyassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「教老人学会」的学习进度（渐进式脚手架）。
 *
 * 每个任务（打开朋友圈 / 给联系人打视频…）有一个等级：
 *   L1 全引导：箭头 + 语音
 *   L2 半引导：只语音，超时才画箭头
 *   L3 放手：  只提示，超时才画箭头
 * 逐级提升：每一级需连续 3 次「未使用提示即完成」方可升级；
 * 中途需要画箭头 → 退回 L1；老人主动说「我还是不会」→ 重置回 L1（并记一次 reset）。
 * 进度同时上传云端，子女端能看到「从需要帮到独立完成」和「退回了几次」。
 */
object LearningProgress {

    private const val PREFS = "learning_progress"
    private const val KEY = "map"

    /** 升级所需的连续成功次数 */
    const val SUCCESS_PER_LEVEL = 3

    data class Prog(
        val name: String = "",
        val level: Int = 1,
        val streak: Int = 0,     // 当前等级已连续成功次数
        val success: Int = 0,
        val fail: Int = 0,
        val resets: Int = 0,     // 老人说「我还是不会」退回最初始的次数
        val lastAt: Long = 0L
    )

    fun levelFor(context: Context, key: String): Int =
        if (key.isBlank()) 1 else (load(context)[key]?.level ?: 1)

    fun levelName(level: Int): String = when (level) {
        3 -> "独立完成"
        2 -> "半引导"
        else -> "全引导"
    }

    /**
     * 一次任务完整走完。
     * advanced=true：全程没用到「画箭头兜底」→ streak+1，连续 3 次才升一级（最高 L3）；
     * advanced=false：中途需要过提示 → 退回 L1。
     */
    @Synchronized
    fun recordComplete(context: Context, key: String, name: String, advanced: Boolean) {
        if (key.isBlank()) return
        val map = load(context)
        val p = map[key] ?: Prog(name = name)
        var level = p.level
        var streak = 0
        if (advanced) {
            streak = p.streak + 1
            if (streak >= SUCCESS_PER_LEVEL && level < 3) {
                level += 1
                streak = 0
            }
        } else {
            level = 1
            streak = 0
        }
        map[key] = p.copy(
            name = name.ifBlank { p.name },
            level = level,
            streak = streak,
            success = p.success + 1,
            lastAt = System.currentTimeMillis()
        )
        save(context, map)
        syncUp(context)
    }

    /** 老人未找到按钮、需要画箭头提示 */
    @Synchronized
    fun recordFallback(context: Context, key: String, name: String) {
        if (key.isBlank()) return
        val map = load(context)
        val p = map[key] ?: Prog(name = name)
        map[key] = p.copy(
            name = name.ifBlank { p.name },
            level = 1,
            streak = 0,
            fail = p.fail + 1,
            lastAt = System.currentTimeMillis()
        )
        save(context, map)
        syncUp(context)
    }

    /** 老人主动表示「我还是不会」→ 重置至初始 L1 */
    @Synchronized
    fun resetToStart(context: Context, key: String, name: String) {
        if (key.isBlank()) return
        val map = load(context)
        val p = map[key] ?: Prog(name = name)
        map[key] = p.copy(
            name = name.ifBlank { p.name },
            level = 1,
            streak = 0,
            resets = p.resets + 1,
            lastAt = System.currentTimeMillis()
        )
        save(context, map)
        syncUp(context)
    }

    /** 全部进度（供设置页/调试展示） */
    fun all(context: Context): List<Pair<String, Prog>> =
        load(context).entries.sortedByDescending { it.value.lastAt }.map { it.key to it.value }

    private fun syncUp(context: Context) {
        try { Backend.pushProgress(context) } catch (_: Exception) {}
    }

    private fun load(context: Context): MutableMap<String, Prog> {
        val out = LinkedHashMap<String, Prog>()
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return out
        try {
            val o = JSONObject(raw)
            for (k in o.keys()) {
                val v = o.optJSONObject(k) ?: continue
                out[k] = Prog(
                    name = v.optString("n", ""),
                    level = v.optInt("l", 1),
                    streak = v.optInt("st", 0),
                    success = v.optInt("s", 0),
                    fail = v.optInt("f", 0),
                    resets = v.optInt("r", 0),
                    lastAt = v.optLong("t", 0L)
                )
            }
        } catch (_: Exception) {}
        return out
    }

    private fun save(context: Context, map: Map<String, Prog>) {
        val o = JSONObject()
        for ((k, p) in map) {
            o.put(k, JSONObject().put("n", p.name).put("l", p.level).put("st", p.streak)
                .put("s", p.success).put("f", p.fail).put("r", p.resets).put("t", p.lastAt))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
    }

    /** 给后端的上报格式：数组 */
    fun toJsonArray(context: Context): JSONArray {
        val arr = JSONArray()
        for ((k, p) in load(context)) {
            arr.put(JSONObject()
                .put("task_key", k)
                .put("task_name", p.name)
                .put("level", p.level)
                .put("streak", p.streak)
                .put("success", p.success)
                .put("fail", p.fail)
                .put("resets", p.resets)
                .put("updated_at", p.lastAt))
        }
        return arr
    }
}
