package com.example.elderlyassistant

import android.content.Context
import org.json.JSONObject

/**
 * 统一日志（单例）：内存缓冲 + 本地队列文件 + 批量上报服务器。
 *
 * 上报策略：普通日志攒够 [FLUSH_AT] 条再传；error / crash 立即传。
 * 崩溃日志即使来不及上传，也会先写入本地队列文件，下次启动补传，保证不丢。
 * 服务器接口见 server/server.js 的 POST /api/logs，可视化页面见 public/logs.html。
 */
object AppLog {

    private const val FILE = "logs_queue.txt"
    private const val MAX_LOCAL = 200   // 本地队列最多保留条数（防文件无限增长）
    private const val FLUSH_AT = 20     // 普通日志攒多少条自动上传一次

    data class Entry(val level: String, val tag: String, val message: String, val time: Long)

    private val pending = mutableListOf<Entry>()
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        loadPending()
    }

    fun info(tag: String, msg: String) = add("info", tag, msg)
    fun warn(tag: String, msg: String) = add("warn", tag, msg)
    fun error(tag: String, msg: String) = add("error", tag, msg)
    fun crash(tag: String, msg: String) = add("crash", tag, msg)

    private fun add(level: String, tag: String, msg: String) {
        val ctx = appContext ?: return
        val e = Entry(level, tag, msg, System.currentTimeMillis())
        var shouldFlush = false
        synchronized(pending) {
            pending.add(e)
            appendFile(ctx, e)
            shouldFlush = level == "error" || level == "crash" || pending.size >= FLUSH_AT
        }
        if (shouldFlush) flush()
    }

    /** 把待上传日志批量发到服务器；成功后清掉已传的，并重写本地队列 */
    fun flush() {
        val ctx = appContext ?: return
        val batch: List<Entry> = synchronized(pending) {
            if (pending.isEmpty()) emptyList() else pending.toList()
        }
        if (batch.isEmpty()) return
        Backend.pushLogs(batch) { ok ->
            if (ok) {
                synchronized(pending) {
                    pending.removeAll(batch.toSet())
                }
                rewriteFile(ctx)
            }
        }
    }

    // ===== 本地队列文件：跨启动持久化，崩溃后补传 =====

    private fun loadPending() {
        val ctx = appContext ?: return
        try {
            val f = java.io.File(ctx.filesDir, FILE)
            if (!f.exists()) return
            val loaded = f.readLines().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                try {
                    val o = JSONObject(line)
                    Entry(o.optString("level", "info"), o.optString("tag", ""),
                        o.optString("message", ""), o.optLong("time", 0))
                } catch (_: Exception) { null }
            }
            if (loaded.isNotEmpty()) {
                synchronized(pending) { pending.addAll(0, loaded) }
            }
        } catch (_: Exception) {}
    }

    private fun appendFile(ctx: Context, e: Entry) {
        try {
            val f = java.io.File(ctx.filesDir, FILE)
            f.appendText(toJson(e) + "\n")
            trimFile(ctx)
        } catch (_: Exception) {}
    }

    private fun rewriteFile(ctx: Context) {
        try {
            val f = java.io.File(ctx.filesDir, FILE)
            val lines = synchronized(pending) { pending.map { toJson(it) } }
            f.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n")
        } catch (_: Exception) {}
    }

    private fun trimFile(ctx: Context) {
        try {
            val f = java.io.File(ctx.filesDir, FILE)
            val lines = f.readLines()
            if (lines.size > MAX_LOCAL) {
                f.writeText(lines.takeLast(MAX_LOCAL).joinToString("\n") + "\n")
            }
        } catch (_: Exception) {}
    }

    private fun toJson(e: Entry): String =
        JSONObject().put("level", e.level).put("tag", e.tag)
            .put("message", e.message).put("time", e.time).toString()
}
