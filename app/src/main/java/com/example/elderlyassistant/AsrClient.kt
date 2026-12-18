package com.example.elderlyassistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 腾讯云实时语音识别客户端（单例）。
 * 按住说话：start() 开始录音并建立 WebSocket 推流；stop() 停止并等待最终识别结果。
 * 音频：16kHz / 16bit / 单声道 PCM。签名：HMAC-SHA1 + Base64 + urlencode。
 */
object AsrClient {

    private const val TAG = "AsrClient"
    private const val SAMPLE_RATE = 16000
    private const val HOST_PATH = "asr.cloud.tencent.com/asr/v2/${TencentConfig.APP_ID}"

    interface Listener {
        fun onStart()
        fun onResult(text: String)
        fun onError(msg: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val recording = AtomicBoolean(false)

    private var webSocket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null
    private var listener: Listener? = null

    private var stopped = false
    private var finished = false
    private var latest = ""
    private var timeoutTask: Runnable? = null
    private var dialectEnabled = false

    private const val PREFS = "asr_pref"
    private const val KEY_DIALECT = "dialect"

    /** 方言识别（腾讯云 16k_zh_dialect 方言引擎）是否开启 */
    fun isDialect(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DIALECT, false)

    fun setDialect(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DIALECT, on).apply()
    }

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(ctx: Context, l: Listener) {
        if (recording.get()) return
        if (!hasPermission(ctx)) {
            mainHandler.post { l.onError("没有录音权限，请先允许录音") }
            return
        }
        listener = l
        stopped = false
        finished = false
        latest = ""
        dialectEnabled = isDialect(ctx)
        recording.set(true)
        connect()
        recordThread = Thread({ recordLoop() }, "asr-record").also { it.start() }
        mainHandler.post { l.onStart() }
    }

    fun stop() {
        if (!recording.get()) return
        recording.set(false)
        stopped = true
        // 中断阻塞中的 read，让录音线程尽快退出（线程尾部自行释放 AudioRecord）
        audioRecord?.let { try { it.stop() } catch (_: Exception) {} }
        // 通知服务端结束，等待最终结果（slice_type=2）
        try {
            webSocket?.send("{\"type\":\"end\"}")
        } catch (_: Exception) {
        }
        // 兜底：3 秒内未获取最终结果时，以现有文字返回
        timeoutTask = Runnable {
            if (!finished) {
                if (latest.isNotBlank()) deliver(latest) else fail("识别超时，请再试一次")
            }
        }
        mainHandler.postDelayed(timeoutTask!!, 3000)
    }

    private fun recordLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 6400))
        } catch (e: Exception) {
            mainHandler.post { fail("麦克风打开失败") }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            mainHandler.post { fail("麦克风初始化失败") }
            return
        }
        audioRecord = rec
        rec.startRecording()
        val buf = ByteArray(6400)
        while (recording.get()) {
            val n = rec.read(buf, 0, buf.size)
            if (n > 0) {
                try {
                    webSocket?.send(buf.toByteString(0, n))
                } catch (_: Exception) {
                    // 连接尚未就绪或已关闭时忽略，继续录音
                }
            }
        }
        try { rec.stop() } catch (_: Exception) {}
        try { rec.release() } catch (_: Exception) {}
        audioRecord = null
    }

    private fun connect() {
        val ts = System.currentTimeMillis() / 1000
        val params = linkedMapOf(
            "secretid" to TencentConfig.SECRET_ID,
            "timestamp" to ts.toString(),
            "expired" to (ts + 3600).toString(),
            "nonce" to (Math.random() * 100000).toInt().toString(),
            "engine_model_type" to (if (dialectEnabled) "16k_zh_dialect" else "16k_zh"),
            "voice_format" to "1",
            "needvad" to "1",
            "voice_id" to UUID.randomUUID().toString().replace("-", ""),
        )
        params["signature"] = sign(params)
        val query = params.entries.joinToString("&") { "${it.key}=${it.value}" }
        val url = "wss://$HOST_PATH?$query"
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .build()
        webSocket = client.newWebSocket(Request.Builder().url(url).build(), wsListener)
    }

    /** 腾讯云实时识别签名：参数按字典序排序 → HMAC-SHA1 → Base64 → urlencode */
    private fun sign(params: Map<String, String>): String {
        val sorted = params.toSortedMap()
        val query = sorted.entries.joinToString("&") { "${it.key}=${it.value}" }
        val signStr = "$HOST_PATH?$query"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(TencentConfig.SECRET_KEY.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val raw = mac.doFinal(signStr.toByteArray(Charsets.UTF_8))
        val b64 = Base64.encodeToString(raw, Base64.NO_WRAP)
        return URLEncoder.encode(b64, "UTF-8")
    }

    private val wsListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "asr websocket 已连接")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleMessage(text)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.e(TAG, "asr websocket 失败", t)
            if (finished) return
            val code = response?.code
            if (code != null) Log.e(TAG, "asr 失败 HTTP code=$code")
            val msg = when (code) {
                401 -> "语音识别鉴权失败，请检查腾讯云密钥"
                403 -> "语音识别服务未开通，或密钥没有该服务权限"
                else -> "识别连接失败，请检查网络"
            }
            fail(msg)
        }
    }

    private fun handleMessage(text: String) {
        try {
            val obj = JSONObject(text)
            val code = obj.optInt("code", -1)
            if (code != 0) {
                Log.w(TAG, "识别返回错误 code=$code msg=${obj.optString("message")}")
                if (!finished) fail("识别出错：${obj.optString("message", "未知错误")}")
                return
            }
            val result = obj.optJSONObject("result") ?: return
            val slice = result.optInt("slice_type", -1)
            val seg = result.optString("voice_text_str", "")
            if (seg.isNotEmpty()) latest = seg
            // 松手后收到 slice_type=2 表示一句话识别完成
            if (slice == 2 && stopped) {
                deliver(latest)
            }
        } catch (e: Exception) {
            Log.w(TAG, "解析识别结果失败：$text", e)
        }
    }

    private fun deliver(text: String) {
        if (finished) return
        finished = true
        timeoutTask?.let { mainHandler.removeCallbacks(it) }
        recording.set(false)
        closeWs()
        val l = listener
        listener = null
        val t = text.trim()
        mainHandler.post {
            if (t.isEmpty()) l?.onError("没听清，请再说一次") else l?.onResult(t)
        }
    }

    private fun fail(msg: String) {
        if (finished) return
        finished = true
        timeoutTask?.let { mainHandler.removeCallbacks(it) }
        recording.set(false)
        closeWs()
        val l = listener
        listener = null
        mainHandler.post { l?.onError(msg) }
    }

    private fun closeWs() {
        webSocket?.let { try { it.close(1000, "done") } catch (_: Exception) {} }
        webSocket = null
    }
}
