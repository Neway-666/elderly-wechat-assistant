package com.example.elderlyassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地「自学习」知识库（单例）。
 * 当静态知识库（WechatPaths）和大模型都第一次处理某句话、且流程真正跑通后，
 * 把「原话 → 步骤」记到这里；再次输入相同语句时直接命中本地知识库，无需联网。
 * 采用「归一化后精确匹配」，保证不会误命中相近但不同的需求。
 */
object LearnedPaths {

    private const val PREFS = "learned_paths"

    private data class Entry(val phrase: String, val steps: List<LlmClient.Step>)

    /** 归一化：去空格 + 去句末语气词，让「给儿子发视频」和「给儿子发视频啊」能命中同一条 */
    private fun normalize(s: String): String {
        var t = s.replace(" ", "").replace("　", "").trim()
        while (t.isNotEmpty() && t.last() in "啊吧吗呢哦呀哈啦") t = t.dropLast(1)
        return t
    }

    /** 记住一条路径（同句覆盖；steps 为空忽略） */
    fun save(context: Context, phrase: String, steps: List<LlmClient.Step>) {
        if (steps.isEmpty()) return
        val key = normalize(phrase)
        val entries = all(context).filter { normalize(it.phrase) != key }.toMutableList()
        entries.add(Entry(key, steps))
        write(context, entries)
    }

    /** 本地命中：归一化后与原话精确相等才返回步骤，否则 null */
    fun resolve(context: Context, sentence: String): List<LlmClient.Step>? {
        val key = normalize(sentence)
        return all(context).firstOrNull { normalize(it.phrase) == key }?.steps
    }

    /** 用云端拉下的学习库整体覆盖本地（和关系映射一样，云端权威） */
    fun saveAll(context: Context, list: List<Pair<String, List<LlmClient.Step>>>) {
        write(context, list.map { Entry(normalize(it.first), it.second) }.filter { it.steps.isNotEmpty() })
    }

    private fun all(context: Context): List<Entry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("entries", null)
            ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val sa = o.getJSONArray("steps")
                val steps = mutableListOf<LlmClient.Step>()
                for (j in 0 until sa.length()) {
                    val so = sa.getJSONObject(j)
                    steps.add(LlmClient.Step(so.optString("action", "click"), so.optString("target", "")))
                }
                list.add(Entry(o.getString("phrase"), steps))
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, entries: List<Entry>) {
        val arr = JSONArray()
        for (e in entries) {
            val sa = JSONArray()
            for (s in e.steps) sa.put(JSONObject().put("action", s.action).put("target", s.target))
            arr.put(JSONObject().put("phrase", e.phrase).put("steps", sa))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("entries", arr.toString()).apply()
    }
}
