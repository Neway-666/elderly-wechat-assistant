package com.example.elderlyassistant

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 悬浮窗控制器（单例）。
 * 负责显示可拖动的"悬浮球"和指向目标按钮的"红色箭头"。
 */
object OverlayController {

    private lateinit var windowManager: WindowManager
    private lateinit var appContext: Context
    private var initialized = false

    private var ballView: View? = null
    private var arrowView: ArrowView? = null
    private var arrowAdded = false
    private var capturerView: View? = null
    private var dialogButton: View? = null
    private var chatEntryButton: View? = null
    private var confirmButton: View? = null
    private var exitButton: View? = null
    private var guideTipView: View? = null
    private var inputPanel: View? = null
    private var feedbackPanel: View? = null
    private var messageView: View? = null
    private var chatPanel: View? = null
    private var chatList: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private val chatListener: (List<ChatLog.Msg>) -> Unit = { renderChat() }
    private var ballX = 30
    private var ballY = 400

    fun canDrawOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** 在无障碍服务连接后调用一次 */
    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initialized = true
        ChatLog.init(context)
    }

    /** 显示可拖动的悬浮球 */
    fun showBall(context: Context) {
        if (!initialized || ballView != null || !canDrawOverlay(context)) return

        val size = dp(40)
        val ball = TextView(appContext).apply {
            text = "帮"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF3B30"))
            }
        }

        val params = WindowManager.LayoutParams(
            size, size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 记住上次拖到的位置，重开悬浮球不要跳回左上角
            x = ballX
            y = ballY
        }

        ball.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x; startY = params.y
                        touchX = e.rawX; touchY = e.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - touchX
                        val dy = e.rawY - touchY
                        if (Math.abs(dx) > 6 || Math.abs(dy) > 6) moved = true
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        ballX = params.x; ballY = params.y
                        windowManager.updateViewLayout(ball, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) onBallTap()
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(ball, params)
        ballView = ball
    }

    /** 隐藏悬浮球 */
    fun hideBall() {
        if (!initialized || ballView == null) return
        windowManager.removeView(ballView)
        ballView = null
        hideDialogButton()
        hideInputPanel()
        hideChatPanel()
    }

    /** 开关悬浮球，返回当前是否显示 */
    fun toggleBall(context: Context): Boolean {
        if (!initialized) return false
        if (ballView == null) {
            showBall(context)
        } else {
            hideBall()
        }
        return ballView != null
    }

    /** 点击一次悬浮球：弹出/收起「对话」按钮 */
    private fun onBallTap() {
        if (dialogButton != null) {
            hideDialogButton()
        } else {
            showDialogButton()
        }
    }

    /** 悬浮球下方的「对话」按钮，点击后弹出输入框 */
    private fun showDialogButton() {
        if (!initialized || dialogButton != null) return
        val size = dp(40)
        val btn = TextView(appContext).apply {
            text = "🤖 助手"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(18), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#FF3B30"))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, dp(44),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ballX
            y = ballY + size + dp(8)
        }
        btn.setOnClickListener {
            hideDialogButton()
            showChatPanel()
        }
        windowManager.addView(btn, params)
        dialogButton = btn

        // 「聊天」按钮：打开陪聊界面
        val chatBtn = TextView(appContext).apply {
            text = "💬 聊天"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(18), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#07C160"))
            }
        }
        val chatParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, dp(44),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ballX
            y = ballY + size * 2 + dp(16)
        }
        chatBtn.setOnClickListener {
            hideDialogButton()
            val intent = Intent(appContext, ChatActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        }
        windowManager.addView(chatBtn, chatParams)
        chatEntryButton = chatBtn
    }

    private fun hideDialogButton() {
        if (dialogButton != null) {
            windowManager.removeView(dialogButton)
            dialogButton = null
        }
        if (chatEntryButton != null) {
            windowManager.removeView(chatEntryButton)
            chatEntryButton = null
        }
        hideFeedbackPanel()
    }

    /** 弹出长聊天窗：顶部「新建对话/关闭」，中间消息气泡，底部输入框 */
    private fun showChatPanel() {
        if (!initialized || chatPanel != null) return

        val panel = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
            }
        }

        // 顶部标题栏
        val titleRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(appContext).apply {
            text = "🤖 助手 · 帮你操作微信"
            textSize = 18f
            setTextColor(Color.parseColor("#05944B"))
            typeface = Typeface.DEFAULT_BOLD
        }
        val newBtn = TextView(appContext).apply {
            text = "＋ 新建对话"
            textSize = 15f
            setTextColor(Color.parseColor("#FF3B30"))
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        val closeBtn = TextView(appContext).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.parseColor("#888888"))
            setPadding(dp(16), dp(6), dp(4), dp(6))
        }
        titleRow.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(newBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        titleRow.addView(closeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 中间消息列表
        val scroll = ScrollView(appContext).apply {
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        scroll.addView(list, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        chatList = list
        chatScroll = scroll

        // 底部输入行
        val inputRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val edit = EditText(appContext).apply {
            hint = "请输入你想做什么，例如：打开朋友圈"
            textSize = 16f
            setHintTextColor(Color.GRAY)
            setTextColor(Color.BLACK)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F2F2F2"))
            }
        }
        // 语音按钮：按住说话（腾讯云实时识别），松开发送识别结果
        val mic = TextView(appContext).apply {
            text = "🎤 按住说话"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#4A90D9"))
            }
        }
        val micReset = {
            mic.text = "🎤 按住说话"
            (mic.background as GradientDrawable).setColor(Color.parseColor("#4A90D9"))
        }
        val micActive = {
            mic.text = "松开发送"
            (mic.background as GradientDrawable).setColor(Color.parseColor("#FF3B30"))
        }
        mic.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!AsrClient.hasPermission(appContext)) {
                        GuideManager.speak("请先允许录音权限")
                        showMessage("请先允许录音权限")
                    } else {
                        AsrClient.start(appContext, object : AsrClient.Listener {
                            override fun onStart() { micActive() }
                            override fun onResult(text: String) {
                                micReset()
                                ChatLog.addUser(text)
                                GuideManager.startGuideBySentence(appContext, text) { }
                            }
                            override fun onError(msg: String) {
                                micReset()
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
        val send = TextView(appContext).apply {
            text = "发送"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#FF3B30"))
            }
        }
        inputRow.addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(8) })
        inputRow.addView(mic, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = dp(8) })
        inputRow.addView(send, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        panel.addView(titleRow)
        panel.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(8) })
        panel.addView(inputRow)

        // 悬浮窗参数
        val dm = appContext.resources.displayMetrics
        val w = dm.widthPixels - dp(24)
        val h = (dm.heightPixels * 0.62f).toInt()
        val params = WindowManager.LayoutParams(
            w, h, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(64)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        send.setOnClickListener {
            val text = edit.text.toString().trim()
            if (text.isNotEmpty()) {
                edit.setText("")
                ChatLog.addUser(text)
                GuideManager.startGuideBySentence(appContext, text) { }
            }
        }
        newBtn.setOnClickListener { ChatLog.clearGuide() }
        closeBtn.setOnClickListener { hideChatPanel() }

        windowManager.addView(panel, params)
        chatPanel = panel

        ChatLog.addListener(chatListener)
        // 全新对话时先给一句文字提示（只显示文字、不语音播报、不上传）
        if (ChatLog.list().none { it.source != "chat" }) {
            ChatLog.addLocal("assistant", "说出你想做什么，比如：给儿子打视频、打开朋友圈")
        }
        renderChat()

        edit.post {
            edit.requestFocus()
            val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun hideChatPanel() {
        if (chatPanel != null) {
            ChatLog.removeListener(chatListener)
            windowManager.removeView(chatPanel)
            chatPanel = null
            chatList = null
            chatScroll = null
        }
    }

    /** 用 ChatLog 里的消息重绘气泡列表（在消息容器线程上执行，保证主线程） */
    private fun renderChat() {
        val list = chatList ?: return
        list.post {
            list.removeAllViews()
            // 助手面板只显示「助手操作」消息，不混入陪聊记录
            for (m in ChatLog.list().filter { it.source != "chat" }) {
                list.addView(buildBubble(m))
            }
            chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
        }
    }

    /** 一条消息气泡：用户靠右蓝色，AI 靠左灰色 */
    private fun buildBubble(m: ChatLog.Msg): View {
        val user = m.role == "user"
        val maxW = (appContext.resources.displayMetrics.widthPixels * 0.72f).toInt()
        val tv = TextView(appContext).apply {
            text = m.text
            textSize = 16f
            maxWidth = maxW
            setTextColor(if (user) Color.WHITE else Color.parseColor("#15201A"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(if (user) Color.parseColor("#07C160") else Color.parseColor("#F2F4F3"))
            }
        }
        val wrapper = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (user) Gravity.END else Gravity.START
            setPadding(0, dp(4), 0, dp(4))
        }
        wrapper.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return wrapper
    }

    /** 弹出悬浮输入框：输入要求 → 确定 → 交给 GuideManager 解析并引导 */
    private fun showInputPanel() {
        if (!initialized || inputPanel != null) return

        val panel = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.WHITE)
            }
        }

        val edit = EditText(appContext).apply {
            hint = "请输入你想做什么，例如：打开朋友圈"
            textSize = 16f
            maxLines = 3
            setHintTextColor(Color.GRAY)
            setTextColor(Color.BLACK)
        }

        val btnRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancel = TextView(appContext).apply {
            text = "取消"
            textSize = 16f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val confirm = TextView(appContext).apply {
            text = "确定"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(10), dp(24), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#FF3B30"))
            }
        }
        btnRow.addView(cancel, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT))
        btnRow.addView(confirm, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT))

        panel.addView(edit, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT))
        panel.addView(btnRow, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = dp(80)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        cancel.setOnClickListener { hideInputPanel() }
        confirm.setOnClickListener {
            val text = edit.text.toString().trim()
            hideInputPanel()
            if (text.isNotEmpty()) {
                GuideManager.startGuideBySentence(appContext, text) { }
            }
        }

        windowManager.addView(panel, params)
        inputPanel = panel
        edit.post {
            edit.requestFocus()
            val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideInputPanel() {
        if (inputPanel != null) {
            windowManager.removeView(inputPanel)
            inputPanel = null
        }
    }

    /** 老人反馈问题：输入文字提交到服务器（管理员在后台查看） */
    private fun showFeedbackPanel() {
        if (!initialized || feedbackPanel != null) return

        val panel = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.WHITE)
            }
        }
        val title = TextView(appContext).apply {
            text = "反馈问题"
            textSize = 17f
            setTextColor(Color.parseColor("#111111"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        }
        val edit = EditText(appContext).apply {
            hint = "请描述遇到的问题"
            textSize = 16f
            maxLines = 4
            setHintTextColor(Color.GRAY)
            setTextColor(Color.BLACK)
        }
        val btnRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancel = TextView(appContext).apply {
            text = "取消"
            textSize = 16f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val submit = TextView(appContext).apply {
            text = "提交"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(10), dp(24), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#FF3B30"))
            }
        }
        btnRow.addView(cancel, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT))
        btnRow.addView(submit, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT))

        panel.addView(title, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT))
        panel.addView(edit, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT))
        panel.addView(btnRow, LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = dp(80)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        cancel.setOnClickListener { hideFeedbackPanel() }
        submit.setOnClickListener {
            val text = edit.text.toString().trim()
            hideFeedbackPanel()
            if (text.isNotEmpty()) {
                Backend.pushFeedback(text)
                showMessage("反馈已提交")
                GuideManager.speak("反馈已提交")
            }
        }

        windowManager.addView(panel, params)
        feedbackPanel = panel
        edit.post {
            edit.requestFocus()
            val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideFeedbackPanel() {
        if (feedbackPanel != null) {
            windowManager.removeView(feedbackPanel)
            feedbackPanel = null
        }
    }

    /** 校准图标项时用的「我到了」确认按钮：先由老人自由导航到目标页面，再点击该项开始拾取坐标 */
    fun showConfirmButton(text: String, onClick: () -> Unit) {
        if (!initialized || confirmButton != null) return
        val btn = TextView(appContext).apply {
            this.text = text
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(14), dp(28), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#FF3B30"))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(170)
        }
        btn.setOnClickListener {
            hideConfirmButton()
            onClick()
        }
        windowManager.addView(btn, params)
        confirmButton = btn
    }

    fun hideConfirmButton() {
        if (confirmButton != null) {
            windowManager.removeView(confirmButton)
            confirmButton = null
        }
    }

    /**
     * 引导/校准进行中，在屏幕右侧中间靠下的位置显示「退出」按钮。
     * 老人遇到页面不对（如刚付完款、停滞了）时点击一次即可退出并回到 App 主界面。
     */
    fun showExitButton(text: String, onClick: () -> Unit) {
        if (!initialized) return
        val existing = exitButton
        if (existing != null) {
            (existing as? TextView)?.text = text
            existing.setOnClickListener { onClick() }
            return
        }
        val btn = TextView(appContext).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E8453C"))
            }
            elevation = dp(4).toFloat()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = 0
            y = dp(90)
        }
        btn.setOnClickListener { onClick() }
        windowManager.addView(btn, params)
        exitButton = btn
    }

    fun hideExitButton() {
        val v = exitButton ?: return
        exitButton = null
        try { windowManager.removeView(v) } catch (_: Exception) {}
    }

    /**
     * 顶部常驻引导提示（如「请点击「通讯录」」）：给未开启声音/听不清的老人看。
     * 与语音同步更新，直到下一步 / 结束 / 退出时才隐藏。
     */
    fun showGuideTip(text: String) {
        if (!initialized) return
        val existing = guideTipView as? TextView
        if (existing != null) {
            existing.text = text
            return
        }
        val tv = TextView(appContext).apply {
            this.text = text
            textSize = 18f
            setTextColor(Color.parseColor("#15201A"))
            setPadding(dp(18), dp(14), dp(18), dp(14))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#DDDDDD"))
            }
            elevation = dp(4).toFloat()
        }
        val sw = appContext.resources.displayMetrics.widthPixels
        val params = WindowManager.LayoutParams(
            sw - dp(48), WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }
        windowManager.addView(tv, params)
        guideTipView = tv
    }

    fun hideGuideTip() {
        val v = guideTipView ?: return
        guideTipView = null
        try { windowManager.removeView(v) } catch (_: Exception) {}
    }

    /** 屏幕上方显示一段文字提示（追问、结果等），几秒后自动消失；与语音播报配合使用 */
    fun showMessage(text: String, durationMs: Long = 6000L) {
        if (!initialized) return
        hideMessage()
        val tv = TextView(appContext).apply {
            this.text = text
            textSize = 18f
            setTextColor(Color.BLACK)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#DDDDDD"))
            }
        }
        val sw = appContext.resources.displayMetrics.widthPixels
        val params = WindowManager.LayoutParams(
            sw - dp(48),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24)
            y = dp(100)
        }
        windowManager.addView(tv, params)
        messageView = tv
        // 只隐藏自己：如果 6 秒内又弹了新提示，旧计时器不能把新提示同时关掉
        tv.postDelayed({ if (messageView === tv) hideMessage() }, durationMs)
    }

    private fun hideMessage() {
        if (messageView != null) {
            windowManager.removeView(messageView)
            messageView = null
        }
    }

    /** 在目标旁画箭头：默认画在目标上方、尖端朝下；目标在屏幕顶部（搜索/加号）时画在下方、尖端朝上 */
    fun showArrow(centerX: Int, centerY: Int) {
        if (!initialized) return
        val arrowH = dp(28)
        val w = arrowH * 2          // 箭头底宽
        val gap = dp(20)            // 尖端与目标之间的空隙
        if (arrowView == null) arrowView = ArrowView(appContext)
        val v = arrowView!!
        v.arrowHeightPx = arrowH

        // 目标靠近屏幕顶部时，箭头若画在上方会顶出屏幕/被状态栏挡住，改为画在下方、尖端朝上
        val screenH = appContext.resources.displayMetrics.heightPixels
        val pointingUp = centerY < screenH * 0.22f
        v.pointingUp = pointingUp

        val params = WindowManager.LayoutParams(
            w,
            arrowH,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = centerX - w / 2
            y = if (pointingUp) centerY + gap else (centerY - arrowH - gap).coerceAtLeast(0)
        }

        if (arrowAdded) {
            windowManager.updateViewLayout(v, params)
        } else {
            windowManager.addView(v, params)
            arrowAdded = true
        }
    }

    /** 隐藏箭头 */
    fun hideArrow() {
        if (arrowAdded && arrowView != null) {
            windowManager.removeView(arrowView)
            arrowView = null
            arrowAdded = false
        }
    }

    /** 全屏透明可触摸的「拾取层」：记录用户下一次点击的屏幕坐标（用于校准四个按钮） */
    fun showTapCapturer(onTap: (x: Int, y: Int) -> Unit) {
        if (!initialized || capturerView != null) return
        val v = View(appContext)
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                val x = e.rawX.toInt()
                val y = e.rawY.toInt()
                // 延迟到下一帧再移除，避免在触摸回调里直接 removeView
                v.post {
                    hideTapCapturer()
                    onTap(x, y)
                }
                true
            } else {
                true
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        windowManager.addView(v, params)
        capturerView = v
    }

    /** 移除拾取层 */
    fun hideTapCapturer() {
        if (capturerView != null) {
            windowManager.removeView(capturerView)
            capturerView = null
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()
}
