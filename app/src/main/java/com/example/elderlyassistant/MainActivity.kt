package com.example.elderlyassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 老人端主界面（简化版）：只保留 语音问 / 常用功能 / 陪聊。
 * 权限、校准、绑定、语音设置等收进右上角「⚙️ 设置」（SettingsActivity）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var commonBox: LinearLayout
    private var lastRelSync = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 首次启动：先走权限引导页，完成后再进入主界面
        if (!FirstRun.isGuided(this)) {
            startActivity(Intent(this, PermissionGuideActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        GuideManager.initTts(this)
        requestNotificationPermission()
        requestRecordPermission()

        statusText = findViewById(R.id.statusText)
        commonBox = findViewById(R.id.commonBox)

        // 提前初始化悬浮窗控制器，这样即使无障碍服务还没连接，也能用「校准」功能
        OverlayController.init(this)
        Backend.init(this)

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // 首次使用引导卡（校准 + 云同步），两项都完成后自动隐藏并提示已收进设置
        findViewById<Button>(R.id.btnSetupCalibrate).setOnClickListener {
            GuideManager.startCalibration(this) { refreshSetup() }
        }
        findViewById<Button>(R.id.btnSetupBind).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // 再说一遍：重播最近一句播报（老人没听清时用）
        findViewById<Button>(R.id.btnRepeat).setOnClickListener { GuideManager.repeatLast() }

        // 打字输入（备用）
        findViewById<Button>(R.id.btnGuideByText).setOnClickListener {
            val sentence = findViewById<EditText>(R.id.inputSentence).text.toString().trim()
            if (sentence.isEmpty()) {
                GuideManager.speak("请先输入你想做什么")
            } else {
                findViewById<EditText>(R.id.inputSentence).setText("")
                runCommand(sentence)
            }
        }

        // 语音提问：按住说话（腾讯云实时识别）→ 解析意图 → 引导
        findViewById<Button>(R.id.btnVoice).setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!AsrClient.hasPermission(this)) {
                        GuideManager.speak("请先允许录音权限")
                    } else {
                        AsrClient.start(this, object : AsrClient.Listener {
                            override fun onStart() {}
                            override fun onResult(text: String) {
                                runCommand(text)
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

        // 陪聊天：独立界面
        findViewById<Button>(R.id.btnChat).setOnClickListener {
            startActivity(Intent(this, ChatActivity::class.java))
        }

        // 此前绑定过：启动时自动同步关系映射和聊天记录
        if (Backend.isBound) {
            Backend.syncRelations()
            Backend.syncChatDown()
            Backend.syncLearnedPaths()
        }
    }

    override fun onResume() {
        super.onResume()
        loadCommonCommands()
        refreshSetup()
        checkServiceHealth()
        if (!Permissions.allReady(this)) {
            statusText.text = "有权限还没开好，请点右上角的「设置」完成"
        } else if (statusText.text == "有权限还没开好，请点右上角的「设置」完成") {
            statusText.text = ""
        }
        // 回到前台时同时拉取一次关系映射（最多每分钟一次）
        if (Backend.isBound && System.currentTimeMillis() - lastRelSync > 60_000) {
            lastRelSync = System.currentTimeMillis()
            Backend.syncRelations()
        }
    }

    /** 首次使用引导卡：校准和云同步都完成前留在主页；完成后收进设置并提示一次 */
    private fun refreshSetup() {
        val cal = Calibration.isCalibrated(this)
        val bound = Backend.isBound
        val card = findViewById<View>(R.id.setupCard)
        if (!cal || !bound) {
            card.visibility = View.VISIBLE
            findViewById<TextView>(R.id.setupStatus).text =
                "① 校准微信按钮：${if (cal) "✅ 已完成" else "❌ 未完成"}\n" +
                "② 云同步：${if (bound) "✅ 已绑定" else "❌ 未绑定"}"
        } else {
            card.visibility = View.GONE
            val prefs = getSharedPreferences("setup_hint", MODE_PRIVATE)
            if (!prefs.getBoolean("shown", false)) {
                prefs.edit().putBoolean("shown", true).apply()
                Toast.makeText(
                    this,
                    "校准和云同步都完成了。这些功能已经收进右上角「设置」，以后需要可以从那里找。",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** 执行一句话：写入聊天记录 → 交给 GuideManager 解析并引导 */
    private fun runCommand(sentence: String) {
        ChatLog.addUser(sentence)
        GuideManager.startGuideBySentence(this, sentence) { err ->
            statusText.text = "解析失败：$err"
        }
    }

    /** 常用功能：从历史使用记录里取最常说的 3 句；没有记录时给默认推荐 */
    private fun loadCommonCommands() {
        commonBox.removeAllViews()
        val counts = LinkedHashMap<String, Int>()
        for (m in ChatLog.list()) {
            if (m.source == "chat" || m.role != "user") continue
            val t = m.text.replace(" ", "").trim()
            // 「我还是不会」这类求助不是功能指令，不进常用功能
            val isResetTalk = listOf("不会", "不懂", "教教我", "学不会").any { t.contains(it) }
            if (t.isNotEmpty() && !isResetTalk) counts[t] = (counts[t] ?: 0) + 1
        }
        val top = counts.entries.sortedByDescending { it.value }.take(3).map { it.key }
        val list = if (top.isNotEmpty()) top else listOf("打开朋友圈", "打开钱包", "给儿子打视频")

        val density = resources.displayMetrics.density
        for (cmd in list) {
            val b = AppCompatButton(this).apply {
                text = cmd
                textSize = 19f
                isAllCaps = false
                setTextColor(0xFF05944B.toInt())
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_btn_white)
                setOnClickListener { runCommand(cmd) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * density).toInt() }
            commonBox.addView(b, lp)
        }
    }

    /** Android 13+ 需要运行时申请通知权限，前台服务才有常驻通知 */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    /** 录音权限：腾讯云实时语音识别「按住说话」用 */
    private fun requestRecordPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }
    }

    /** 检测无障碍服务是否从「开启」变成「关闭」，变了就提醒老人重新开启 */
    private fun checkServiceHealth() {
        val accOk = Permissions.isAccessibilityEnabled(this)
        val prefs = getSharedPreferences("health", MODE_PRIVATE)
        val wasOk = prefs.getBoolean("acc_was_on", false)
        if (wasOk && !accOk) {
            AppLog.warn("Health", "检测到无障碍服务被关闭")
            GuideManager.speak("无障碍服务被关闭了，请重新开启")
            OverlayController.showMessage("无障碍服务被关闭，请重新开启")
        }
        prefs.edit().putBoolean("acc_was_on", accOk).apply()
    }
}
