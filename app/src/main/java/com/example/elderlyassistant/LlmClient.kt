package com.example.elderlyassistant

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 大模型意图解析客户端（单例）。
 * 把老人输入的一句话，解析成微信操作步骤列表。
 *
 * 使用 OpenAI 兼容接口（DeepSeek / 通义千问 / 智谱 / Moonshot 等都支持），
 * 只需要修改下面 API_URL / API_KEY / MODEL 三个常量即可切换服务商。
 */
object LlmClient {

    private const val TAG = "ElderlyAssistant"

    // ===== 在这里填你自己的配置 =====
    // API Key 填在 ApiConfig.kt（本地文件，已 gitignore），不要写入这里。
    // DeepSeek 申请：https://platform.deepseek.com 注册后在「API Keys」里创建，key 形如 sk-xxx
    private const val API_URL = "https://api.deepseek.com/chat/completions"
    private val API_KEY: String = ApiConfig.API_KEY
    private const val MODEL = "deepseek-chat"
    // 其它服务商（OpenAI 兼容）参考：
    //   通义千问：API_URL=https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions  MODEL=qwen-plus
    //   智谱：    API_URL=https://open.bigmodel.cn/api/paas/v4/chat/completions           MODEL=glm-4-flash
    // ===============================

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 一个操作步骤；noAutoClick=true 表示该步强制「只引导不代点」（如红包/转账涉及金额） */
    data class Step(val action: String, val target: String, val noAutoClick: Boolean = false)

    /** 是否已配置大模型 */
    val configured: Boolean get() = API_KEY.isNotBlank()

    /**
     * 解析老人输入的一句话 → 操作步骤。
     * 结果 / 错误都回调到主线程。
     */
    fun parseIntent(
        sentence: String,
        onResult: (List<Step>) -> Unit,
        onError: (String) -> Unit
    ) {
        executor.execute {
            try {
                val steps = callLlm(sentence)
                mainHandler.post { onResult(steps) }
            } catch (e: Exception) {
                Log.e(TAG, "LLM 解析失败", e)
                mainHandler.post { onError(e.message ?: "解析失败") }
            }
        }
    }

    /** 陪聊：老人输入一句，返回一句温暖的回复（不是操作步骤），结果/错误都回调主线程 */
    fun chatReply(
        sentence: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        executor.execute {
            try {
                val reply = callChat(sentence)
                mainHandler.post { onResult(reply) }
            } catch (e: Exception) {
                Log.e(TAG, "陪聊失败", e)
                mainHandler.post { onError(e.message ?: "回复失败") }
            }
        }
    }

    /** 真正调用大模型，返回解析好的步骤列表（在子线程执行） */
    private fun callLlm(sentence: String): List<Step> {
        val systemPrompt = "你是「老人微信 AI 助手」的意图解析器。把老人说的话翻译成微信操作步骤（从微信主界面开始）。" +
            "只能输出 JSON 数组，不要输出任何解释或多余文字。" +
            "每个步骤格式：{\"action\":\"click\",\"target\":\"按钮文字\"}；要老人输入文字时用 {\"action\":\"input\",\"target\":\"要输入的文字\"}。" +
            "微信底部四个入口：微信、通讯录、发现、我。目标功能在深层页面时，必须输出完整路径：先点入口，再点中间层，最后点目标。" +
            "已知功能的正确路径（格式：功能→步骤）：" + WechatPaths.promptSection() + "。" +
            "找具体联系人（如“找张三”）：先点“通讯录”，再点联系人名字，联系人名字原样用老人说的词。" +
            "给某人打视频/语音电话：先点“通讯录”，点顶部“搜索”，用 input 让老人输入对方名字，在结果里点这个名字进聊天页；然后点聊天页右上角的“聊天更多”，点好友头像（聊天头像），再点“音视频通话”，最后按要打的是视频还是语音点“视频通话”或“语音通话”。" +
            "示例：“打开朋友圈”→[{\"action\":\"click\",\"target\":\"发现\"},{\"action\":\"click\",\"target\":\"朋友圈\"}]；" +
            "“打开钱包”→[{\"action\":\"click\",\"target\":\"我\"},{\"action\":\"click\",\"target\":\"服务\"},{\"action\":\"click\",\"target\":\"钱包\"}]；" +
            "“给妈妈打视频电话”→[{\"action\":\"click\",\"target\":\"通讯录\"},{\"action\":\"click\",\"target\":\"搜索\"},{\"action\":\"input\",\"target\":\"妈妈\"},{\"action\":\"click\",\"target\":\"聊天更多\"},{\"action\":\"click\",\"target\":\"聊天头像\"},{\"action\":\"click\",\"target\":\"音视频通话\"},{\"action\":\"click\",\"target\":\"视频通话\"}]；" +
            "“给张三打电话”→[{\"action\":\"click\",\"target\":\"通讯录\"},{\"action\":\"click\",\"target\":\"搜索\"},{\"action\":\"input\",\"target\":\"张三\"},{\"action\":\"click\",\"target\":\"聊天更多\"},{\"action\":\"click\",\"target\":\"聊天头像\"},{\"action\":\"click\",\"target\":\"音视频通话\"},{\"action\":\"click\",\"target\":\"语音通话\"}]。" +
            "给某人发红包/转账：先点“通讯录”，点联系人名字进聊天，点输入框旁的“聊天加号”展开菜单，最后点“红包”或“转账”。"

        val body = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "system"); put("content", systemPrompt) })
                put(JSONObject().apply { put("role", "user"); put("content", sentence) })
            })
            put("temperature", 0)
        }

        val conn = URL(API_URL).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $API_KEY")
            conn.doOutput = true

            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code: $text")

            return parseSteps(text)
        } finally {
            conn.disconnect()
        }
    }

    /** 陪聊用的调用：一套「陪伴老人」的人设，返回纯文本回复 */
    private fun callChat(sentence: String): String {
        val systemPrompt = "你是一个陪伴老人的 AI 助手，老人可能孤独、想找人说话。请用温暖、简短、口语化的中文回复，一到三句话，像晚辈一样亲切自然。不要输出代码、列表或任何格式符号，不要说教、不要连续追问，就陪他/她聊下去。"

        val body = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "system"); put("content", systemPrompt) })
                put(JSONObject().apply { put("role", "user"); put("content", sentence) })
            })
            put("temperature", 0.7)
        }

        val conn = URL(API_URL).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $API_KEY")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code: $text")

            val root = JSONObject(text)
            return root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 敏感目标：金额相关（红包/转账/支付…）和「发送」这类一经点击就无法撤回的动作。
     * 命中的步骤一律只画箭头 + 播报，由老人自行动手点。
     */
    private val SENSITIVE_WORDS = listOf(
        "红包", "转账", "付款", "收款", "提现", "充值", "还款", "缴费", "支付", "银行卡", "确认支付", "发送"
    )

    private fun isSensitiveTarget(target: String): Boolean =
        SENSITIVE_WORDS.any { target.contains(it) }

    /** 从 OpenAI 兼容返回里抽出 assistant 内容里的 JSON 数组 */
    private fun parseSteps(respText: String): List<Step> {
        val root = JSONObject(respText)
        val content = root.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")

        // 模型有时会用 ```json ... ``` 或前后加说明文字，取第一个 [ 到最后一个 ] 之间
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) {
            throw IllegalStateException("模型输出里没找到 JSON 数组：$content")
        }

        val arr = JSONArray(content.substring(start, end + 1))
        val steps = mutableListOf<Step>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val action = obj.optString("action", "click")
            val target = obj.optString("target", "")
            // 安全红线：金额相关按钮一律强制「只引导不代点」。
            // 大模型返回的步骤默认不带 noAutoClick，若不在这一层兜住，
            // 「给张三发个红包」这类没走本地知识库的说法就会被自动点掉。
            steps.add(Step(action, target, noAutoClick = isSensitiveTarget(target)))
        }
        return steps
    }
}
