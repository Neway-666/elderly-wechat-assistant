package com.example.elderlyassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 前后测问卷（实验数据）：
 *   - 操作信心 5 题（1~5 分，满分 25）
 *   - 一般自我效能感量表 GSES 10 题（1~4 分，满分 40）
 * 老人使用前做一次（pre）、使用后做一次（post），结果本地保存并上传云端，
 * 子女端「问卷」面板和每周总结里可看对比。
 */
object Survey {

    data class Option(val text: String, val score: Int)
    data class Question(val text: String, val options: List<Option>)

    val CONFIDENCE_MAX = 25
    val GSES_MAX = 40

    private val CONFIDENCE_OPTIONS = listOf(
        Option("完全不同意", 1), Option("不太同意", 2), Option("一般", 3),
        Option("比较同意", 4), Option("非常同意", 5)
    )
    private val GSES_OPTIONS = listOf(
        Option("完全不正确", 1), Option("有点正确", 2), Option("多数正确", 3), Option("完全正确", 4)
    )

    val CONFIDENCE: List<Question> = listOf(
        "我相信自己能学会用微信的新功能",
        "遇到不会的微信操作，我愿意自己试着点一点",
        "我能自己找到微信里需要的功能（比如钱包、设置）",
        "和子女视频、发消息，我能自己完成",
        "即使点错了，我也不怕，可以退回来再来"
    ).map { Question(it, CONFIDENCE_OPTIONS) }

    val GSES: List<Question> = listOf(
        "如果我尽力去做的话，我总是能够解决问题的",
        "即使别人反对我，我仍有办法取得我所要的",
        "对我来说，坚持理想和达成目标是轻而易举的",
        "我自信能有效地应付任何突如其来的事情",
        "以我的才智，我定能应付意料之外的情况",
        "如果我付出必要的努力，我一定能解决大多数的难题",
        "我能冷静地面对困难，因为我信赖自己处理问题的能力",
        "面对一个难题时，我通常能找到几个解决方法",
        "有麻烦的时候，我通常能想到一些应付的方法",
        "无论什么事在我身上发生，我都能够应付自如"
    ).map { Question(it, GSES_OPTIONS) }

    val ALL: List<Question> = CONFIDENCE + GSES

    data class Result(
        val stage: String,          // "pre" / "post"
        val confidenceTotal: Int,
        val gsesTotal: Int,
        val answers: List<Int>,     // 15 个分数：前 5 个操作信心，后 10 个 GSES
        val time: Long
    )

    private const val PREFS = "survey_prefs"

    fun stageName(stage: String): String = if (stage == "post") "使用后问卷（后测）" else "使用前问卷（前测）"

    fun saveLocal(context: Context, r: Result) {
        val o = JSONObject()
            .put("c", r.confidenceTotal)
            .put("g", r.gsesTotal)
            .put("t", r.time)
        val arr = JSONArray()
        for (a in r.answers) arr.put(a)
        o.put("a", arr)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(r.stage, o.toString()).apply()
    }

    fun getLocal(context: Context, stage: String): Result? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(stage, null) ?: return null
        return try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("a") ?: JSONArray()
            val answers = (0 until arr.length()).map { arr.optInt(it, 0) }
            Result(stage, o.optInt("c", 0), o.optInt("g", 0), answers, o.optLong("t", 0L))
        } catch (e: Exception) {
            null
        }
    }

    /** 设置页里展示本地问卷状态 */
    fun localSummary(context: Context): String {
        val pre = getLocal(context, "pre")
        val post = getLocal(context, "post")
        fun one(name: String, r: Result?): String =
            if (r == null) "$name：未填写" else "$name：操作信心 ${r.confidenceTotal}/$CONFIDENCE_MAX · 自我效能 ${r.gsesTotal}/$GSES_MAX"
        return one("前测", pre) + "\n" + one("后测", post)
    }
}
