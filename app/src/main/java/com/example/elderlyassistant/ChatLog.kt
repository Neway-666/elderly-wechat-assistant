package com.example.elderlyassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 聊天记录：用户与 AI 的每一条消息（语音播报的文字也同步进这里），持久化到 SharedPreferences。
 * 聊天窗监听变化自动刷新。
 */
object ChatLog {

    data class Msg(val role: String, val text: String, val source: String = "guide")   // role: "user"/"assistant"；source: "guide"助手操作 / "chat"陪聊

    private const val PREFS = "chat_log"
    private const val KEY = "messages"

    private val messages = mutableListOf<Msg>()
    private val listeners = mutableSetOf<(List<Msg>) -> Unit>()
    private var appContext: Context? = null

    /** 每新增一条消息时回调（由 Backend 注册，用于云上传） */
    var onAdded: ((Msg) -> Unit)? = null

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        load()
    }

    @Synchronized
    fun add(role: String, text: String, source: String = "guide") {
        if (text.isBlank()) return
        val m = Msg(role, text, source)
        messages.add(m)
        persist()
        notifyListeners()
        onAdded?.invoke(m)
    }

    fun addUser(text: String, source: String = "guide") = add("user", text, source)

    fun addAssistant(text: String, source: String = "guide") = add("assistant", text, source)

    @Synchronized
    fun list(): List<Msg> = messages.toList()

    @Synchronized
    fun clear() {
        messages.clear()
        persist()
        notifyListeners()
    }

    /** 只清空「助手操作」对话（source != chat），保留陪聊记录 */
    @Synchronized
    fun clearGuide() {
        messages.removeAll { it.source != "chat" }
        persist()
        notifyListeners()
    }

    /** 用服务器记录整体替换本地（云同步恢复用，不触发上传） */
    @Synchronized
    fun replaceAll(list: List<Msg>) {
        messages.clear()
        messages.addAll(list)
        persist()
        notifyListeners()
    }

    /** 只写本地、不上传（问候语等 UI 提示用），不触发 onAdded */
    @Synchronized
    fun addLocal(role: String, text: String) {
        if (text.isBlank()) return
        messages.add(Msg(role, text))
        persist()
        notifyListeners()
    }

    @Synchronized
    fun addListener(l: (List<Msg>) -> Unit) {
        listeners.add(l)
    }

    @Synchronized
    fun removeListener(l: (List<Msg>) -> Unit) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        val snapshot = messages.toList()
        for (l in listeners) l(snapshot)
    }

    private fun persist() {
        val ctx = appContext ?: return
        val arr = JSONArray()
        for (m in messages) {
            arr.put(JSONObject().put("r", m.role).put("t", m.text).put("s", m.source))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    private fun load() {
        val ctx = appContext ?: return
        messages.clear()
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                messages.add(Msg(o.optString("r", "assistant"), o.optString("t", ""), o.optString("s", "guide")))
            }
        } catch (e: Exception) {
            // 解析失败就丢弃，不阻塞
        }
    }
}
