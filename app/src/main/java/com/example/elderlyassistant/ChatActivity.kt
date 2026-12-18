package com.example.elderlyassistant

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 陪聊界面（和「助手操作微信」的界面分开）。
 * 老人可在此与 AI 自由交流，对话标记 source="chat"，
 * 单独持久化并同步到云端，子女网站「查看聊天记录」里能看到并区分「陪聊」。
 */
class ChatActivity : AppCompatActivity() {

    private lateinit var msgContainer: LinearLayout
    private lateinit var input: EditText
    private lateinit var chatScroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        // 浮窗形式：占屏幕约 92% 宽、72% 高，居中显示，不遮住整屏
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                (resources.displayMetrics.heightPixels * 0.72f).toInt()
            )
        }
        GuideManager.initTts(this)

        msgContainer = findViewById(R.id.chatMessages)
        input = findViewById(R.id.chatInput)
        chatScroll = findViewById(R.id.chatScroll)

        findViewById<Button>(R.id.chatBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.chatSend).setOnClickListener { sendText() }
        findViewById<Button>(R.id.chatVoice).setOnTouchListener { _, e -> onVoiceTouch(e) }

        // 恢复历史陪聊记录（只显示 source="chat"，助手操作的消息不在这里）
        for (m in ChatLog.list().filter { it.source == "chat" }) {
            addBubble(m.role, m.text)
        }

        // 开场问候：仅在无陪聊记录时发送一次，避免每次进入重复出现
        if (ChatLog.list().none { it.source == "chat" }) {
            greet()
        } else {
            scrollToBottom()
        }
    }

    /** 开场：一句问候 +（遇到节日时）一句祝福 */
    private fun greet() {
        val festival = Festival.todayGreeting()
        val hello = if (festival != null) {
            "您好，今天想聊点什么？$festival"
        } else {
            "您好，今天想聊点什么？"
        }
        ChatLog.addAssistant(hello, "chat")
        addBubble("assistant", hello)
        GuideManager.speak(hello)
        scrollToBottom()
    }

    private fun sendText() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        ChatLog.addUser(text, "chat")
        addBubble("user", text)
        scrollToBottom()

        if (!LlmClient.configured) {
            val fallback = "我在呢，您继续说。"
            ChatLog.addAssistant(fallback, "chat")
            addBubble("assistant", fallback)
            GuideManager.speak(fallback)
            return
        }

        LlmClient.chatReply(
            text,
            onResult = { reply ->
                ChatLog.addAssistant(reply, "chat")
                addBubble("assistant", reply)
                GuideManager.speak(reply)
                scrollToBottom()
            },
            onError = {
                val fallback = "网络不太好，我没听清，您再说一遍？"
                ChatLog.addAssistant(fallback, "chat")
                addBubble("assistant", fallback)
                GuideManager.speak(fallback)
            }
        )
    }

    /** 按住说话：语音识别转成文字后，跟文字输入复用同一流程 */
    private fun onVoiceTouch(e: MotionEvent): Boolean {
        return when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!AsrClient.hasPermission(this)) {
                    GuideManager.speak("请先允许录音权限")
                } else {
                    AsrClient.start(this, object : AsrClient.Listener {
                        override fun onStart() {}
                        override fun onResult(text: String) {
                            input.setText(text)
                            sendText()
                        }
                        override fun onError(msg: String) {
                            GuideManager.speak(msg)
                        }
                    })
                }
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                AsrClient.stop()
                true
            }
            else -> false
        }
    }

    /** 向消息区添加气泡（老人消息靠右、AI 消息靠左） */
    private fun addBubble(role: String, text: String) {
        val density = resources.displayMetrics.density
        val tv = TextView(this).apply {
            this.text = text
            textSize = 19f
            setTextColor(0xFF15201A.toInt())
            // 气泡最宽约占屏幕 78%，长回复自动换行，不会触及屏幕边缘
            maxWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
            setLineSpacing(5f * density, 1f)
            val pad = (13 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        tv.background = GradientDrawable().apply {
            cornerRadius = 18 * density
            if (role == "user") {
                setColor(0xFFFFE4CC.toInt())
            } else {
                setColor(0xFFFFFFFF.toInt())
                setStroke((1 * density).toInt(), 0xFFF3DCC2.toInt())
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (8 * density).toInt()
            gravity = if (role == "user") Gravity.END else Gravity.START
        }
        msgContainer.addView(tv, lp)
    }

    private fun scrollToBottom() {
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }
}
