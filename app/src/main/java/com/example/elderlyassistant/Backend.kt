package com.example.elderlyassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 后端云同步（单例）。老人端「输入绑定码一次 → 获取设备 token」，之后自动同步：
 *   - 关系映射：启动/绑定后 GET /api/relations 覆盖本地 RelationMap
 *   - 聊天记录：ChatLog 每加一条自动 POST /api/chat；绑定/启动时 GET /api/chat 恢复
 * 服务端接口见 server/server.js，地址见 BASE_URL。
 */
object Backend {

    private const val TAG = "Backend"
    private const val BASE_URL = "http://49.232.138.117:3000"

    private const val PREFS = "backend"
    private const val KEY_TOKEN = "elder_token"
    private const val KEY_NAME = "elder_name"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        // 聊天记录每新增一条就异步上传（未绑定时内部自动跳过）
        ChatLog.onAdded = { m -> pushChat(m.role, m.text, m.source) }
    }

    private fun prefs() = appContext!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val isBound: Boolean get() = !prefs().getString(KEY_TOKEN, null).isNullOrEmpty()

    val elderName: String? get() = prefs().getString(KEY_NAME, null)

    private fun elderToken(): String = prefs().getString(KEY_TOKEN, "") ?: ""

    // ===== 绑定：用 6 位绑定码换设备 token =====
    fun bind(bindCode: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        executor.execute {
            try {
                val body = JSONObject().put("bind_code", bindCode)
                val resp = JSONObject(http("POST", "/api/bind", body.toString(), null))
                val token = resp.getString("token")
                val name = resp.optString("name", "")
                prefs().edit().putString(KEY_TOKEN, token).putString(KEY_NAME, name).apply()
                mainHandler.post { onResult(name) }
            } catch (e: Exception) {
                Log.e(TAG, "绑定失败", e)
                mainHandler.post { onError(e.message ?: "绑定失败") }
            }
        }
    }

    // ===== 关系映射：服务器覆盖本地 =====
    fun syncRelations(onDone: ((Int) -> Unit)? = null) {
        if (!isBound) return
        val ctx = appContext ?: return
        executor.execute {
            try {
                val arr = JSONArray(http("GET", "/api/relations", null, elderToken()))
                val map = mutableMapOf<String, String>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val alias = o.optString("alias")
                    val name = o.optString("wechat_name")
                    if (alias.isNotEmpty() && name.isNotEmpty()) map[alias] = name
                }
                RelationMap.saveAll(ctx, map)
                mainHandler.post { onDone?.invoke(map.size) }
            } catch (e: Exception) {
                Log.e(TAG, "同步关系映射失败", e)
                mainHandler.post { onDone?.invoke(-1) }
            }
        }
    }

    /** 将老人端追问记录的关系映射反向同步（单条 upsert，子女端与重启后均可获取） */
    fun pushRelation(alias: String, name: String) {
        if (!isBound) return
        executor.execute {
            try {
                val body = JSONObject().put("alias", alias).put("wechat_name", name)
                http("POST", "/api/relations", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传关系映射失败", e)
            }
        }
    }

    /** 将老人端成功执行的自学习路径上传至云端（单条 upsert） */
    fun pushLearnedPath(phrase: String, steps: List<LlmClient.Step>) {
        if (!isBound) return
        executor.execute {
            try {
                val arr = JSONArray()
                for (s in steps) arr.put(JSONObject().put("action", s.action).put("target", s.target))
                val body = JSONObject().put("phrase", phrase).put("steps", arr)
                http("POST", "/api/learned", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传学习路径失败", e)
            }
        }
    }

    /** 上传学习进度（渐进式脚手架）到云端，子女端可见 */
    fun pushProgress(context: Context) {
        if (!isBound) return
        val arr = LearningProgress.toJsonArray(context)
        if (arr.length() == 0) return
        executor.execute {
            try {
                val body = JSONObject().put("items", arr)
                http("POST", "/api/progress", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传学习进度失败", e)
            }
        }
    }

    /** 拉取云端学习库覆盖本地（和关系映射一样，云端权威） */
    fun syncLearnedPaths(onDone: ((Int) -> Unit)? = null) {
        if (!isBound) return
        val ctx = appContext ?: return
        executor.execute {
            try {
                val arr = JSONArray(http("GET", "/api/learned", null, elderToken()))
                val list = mutableListOf<Pair<String, List<LlmClient.Step>>>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val sa = o.optJSONArray("steps")
                    if (sa == null) continue
                    val steps = mutableListOf<LlmClient.Step>()
                    for (j in 0 until sa.length()) {
                        val so = sa.getJSONObject(j)
                        steps.add(LlmClient.Step(so.optString("action", "click"), so.optString("target", "")))
                    }
                    val phrase = o.optString("phrase")
                    if (phrase.isNotEmpty() && steps.isNotEmpty()) list.add(phrase to steps)
                }
                LearnedPaths.saveAll(ctx, list)
                mainHandler.post { onDone?.invoke(list.size) }
            } catch (e: Exception) {
                Log.e(TAG, "同步学习库失败", e)
                mainHandler.post { onDone?.invoke(-1) }
            }
        }
    }

    // ===== 聊天记录：下拉恢复 / 上传 =====
    fun syncChatDown(onDone: (() -> Unit)? = null) {
        if (!isBound) return
        executor.execute {
            try {
                val arr = JSONArray(http("GET", "/api/chat", null, elderToken()))
                val msgs = mutableListOf<ChatLog.Msg>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    msgs.add(ChatLog.Msg(o.optString("role", "assistant"), o.optString("text", ""), o.optString("source", "guide")))
                }
                mainHandler.post {
                    // 本地为空时才用服务器记录填充，避免重复叠加
                    if (ChatLog.list().isEmpty() && msgs.isNotEmpty()) ChatLog.replaceAll(msgs)
                    onDone?.invoke()
                }
            } catch (e: Exception) {
                Log.e(TAG, "拉取聊天记录失败", e)
                mainHandler.post { onDone?.invoke() }
            }
        }
    }

    fun pushChat(role: String, text: String, source: String = "guide") {
        if (!isBound) return
        executor.execute {
            try {
                val body = JSONObject().put("role", role).put("text", text).put("source", source)
                http("POST", "/api/chat", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传聊天记录失败", e)
            }
        }
    }

    /** 上传前后测问卷（实验数据） */
    fun pushSurvey(stage: String, confidenceTotal: Int, gsesTotal: Int, answers: List<Int>) {
        if (!isBound) return
        executor.execute {
            try {
                val arr = JSONArray()
                for (a in answers) arr.put(a)
                val body = JSONObject()
                    .put("stage", stage)
                    .put("confidence_total", confidenceTotal)
                    .put("confidence_max", Survey.CONFIDENCE_MAX)
                    .put("gses_total", gsesTotal)
                    .put("gses_max", Survey.GSES_MAX)
                    .put("answers", JSONObject().put("scores", arr))
                http("POST", "/api/survey", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传问卷失败", e)
            }
        }
    }

    /** 老人端提交问题反馈（管理员在后台查看） */
    fun pushFeedback(content: String) {
        if (!isBound) return
        executor.execute {
            try {
                val body = JSONObject().put("content", content)
                http("POST", "/api/feedback", body.toString(), elderToken())
            } catch (e: Exception) {
                Log.e(TAG, "上传反馈失败", e)
            }
        }
    }

    /** 批量上报运行/崩溃日志（AppLog 调用，onDone 传是否成功；成功才清本地队列） */
    fun pushLogs(logs: List<AppLog.Entry>, onDone: (Boolean) -> Unit) {
        if (!isBound) { onDone(false); return }
        executor.execute {
            try {
                val arr = JSONArray()
                for (l in logs) {
                    arr.put(JSONObject().put("level", l.level).put("tag", l.tag)
                        .put("message", l.message).put("time", l.time))
                }
                val body = JSONObject().put("logs", arr)
                http("POST", "/api/logs", body.toString(), elderToken())
                onDone(true)
            } catch (e: Exception) {
                Log.e(TAG, "上传日志失败", e)
                onDone(false)
            }
        }
    }

    // ===== 底层 HTTP（同步，跑在 executor 线程） =====
    private fun http(method: String, path: String, body: String?, token: String?): String {
        val conn = URL(BASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("Content-Type", "application/json")
            if (!token.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try { JSONObject(text).optString("error") } catch (_: Exception) { null }
                throw IllegalStateException(msg ?: "HTTP $code")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
