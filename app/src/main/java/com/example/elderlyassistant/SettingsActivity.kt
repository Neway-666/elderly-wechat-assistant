package com.example.elderlyassistant

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 设置页：权限、校准、语音、绑定、反馈、学习进度。
 * 从主界面右上角「⚙️ 设置」进入。主界面只保留老人日常用的「语音问 / 常用功能 / 陪聊」。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var rateLabel: TextView
    private lateinit var progressText: TextView
    private lateinit var surveyStatus: TextView
    private lateinit var asrLabel: TextView
    private lateinit var btnBall: Button
    private var pendingSelfCheck: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        GuideManager.initTts(this)
        OverlayController.init(this)
        Backend.init(this)

        statusText = findViewById(R.id.setStatus)
        rateLabel = findViewById(R.id.rateLabel)
        progressText = findViewById(R.id.progressText)
        surveyStatus = findViewById(R.id.surveyStatus)
        asrLabel = findViewById(R.id.asrLabel)
        btnBall = findViewById(R.id.btnSToggleBall)

        findViewById<Button>(R.id.btnSBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnSOverlay).setOnClickListener { requestOverlayPermission() }
        findViewById<Button>(R.id.btnSAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnSBattery).setOnClickListener { requestIgnoreBattery() }
        findViewById<Button>(R.id.btnSPermissionGuide).setOnClickListener {
            startActivity(Intent(this, PermissionGuideActivity::class.java))
        }
        findViewById<Button>(R.id.btnSCalibrate).setOnClickListener {
            GuideManager.startCalibration(this) { refresh() }
        }
        findViewById<Button>(R.id.btnSAccCheck).setOnClickListener { runCalibrationSelfCheck() }
        findViewById<Button>(R.id.btnSTts).setOnClickListener { checkTts() }
        findViewById<Button>(R.id.btnAsrStandard).setOnClickListener { changeAsrDialect(false) }
        findViewById<Button>(R.id.btnAsrDialect).setOnClickListener { changeAsrDialect(true) }
        findViewById<Button>(R.id.btnSurvey).setOnClickListener { chooseSurveyStage() }
        findViewById<Button>(R.id.btnSFeedback).setOnClickListener { showFeedbackDialog() }

        findViewById<Button>(R.id.btnRateSlow).setOnClickListener { changeRate(0.75f) }
        findViewById<Button>(R.id.btnRateNormal).setOnClickListener { changeRate(0.9f) }
        findViewById<Button>(R.id.btnRateFast).setOnClickListener { changeRate(1.1f) }

        findViewById<Button>(R.id.btnBind).setOnClickListener {
            val code = findViewById<EditText>(R.id.inputBindCode).text.toString().trim()
            if (code.isEmpty()) {
                GuideManager.speak("请先输入绑定码")
            } else {
                doBind(code)
            }
        }
        btnBall.setOnClickListener {
            val shown = OverlayController.toggleBall(this)
            btnBall.text = if (shown) "关闭悬浮球" else "打开悬浮球"
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // 屏幕级自检会切到微信，回来后在这里显示结果（避免在后台 Activity 上弹窗）
        val pending = pendingSelfCheck
        if (pending != null) {
            pendingSelfCheck = null
            AlertDialog.Builder(this).setTitle("校准自检").setMessage(pending)
                .setPositiveButton("好", null).show()
        }
    }

    private fun refresh() {
        val overlayOk = Permissions.canDrawOverlay(this)
        val accOk = Permissions.isAccessibilityEnabled(this)
        val notifOk = Permissions.notificationsGranted(this)
        val batteryOk = Permissions.isIgnoringBattery(this)
        val ttsText = when (GuideManager.chineseReady) {
            true -> "✅ 可用"
            false -> "❌ 缺失"
            null -> "检测中…"
        }
        val bindText = if (Backend.isBound) "✅ 已绑定（${Backend.elderName ?: ""}）" else "❌ 未绑定"
        val calText = if (Calibration.isCalibrated(this)) "✅ 已完成" else "❌ 未完成"
        statusText.text =
            "悬浮窗权限：${if (overlayOk) "✅ 已开启" else "❌ 未开启"}\n" +
            "无障碍服务：${if (accOk) "✅ 已开启" else "❌ 未开启"}\n" +
            "通知权限：${if (notifOk) "✅ 已开启" else "❌ 未开启"}\n" +
            "后台运行：${if (batteryOk) "✅ 已允许" else "❌ 未允许"}\n" +
            "按钮校准：$calText\n" +
            "中文语音：$ttsText\n" +
            "云同步：$bindText\n" +
            "版本：${appVersion()}"

        asrLabel.text = "语音识别引擎：${if (AsrClient.isDialect(this)) "方言（实验）" else "普通话"}"
        surveyStatus.text = Survey.localSummary(this)

        val rate = GuideManager.speechRate
        val rateName = when {
            rate < 0.85f -> "慢"
            rate > 1.0f -> "快"
            else -> "正常"
        }
        rateLabel.text = "当前语速：$rateName（${"%.2f".format(rate)}）"

        // 学习进度：每个任务当前到哪一级、独立完成/成功次数
        val list = LearningProgress.all(this)
        progressText.text = if (list.isEmpty()) {
            "还没有记录。老人每完成一次任务，这里会显示他离「独立完成」还有多远。"
        } else {
            list.take(8).joinToString("\n") { (_, p) ->
                "${p.name.ifBlank { "任务" }}：L${p.level} ${LearningProgress.levelName(p.level)} · 成功 ${p.success} 次" +
                    (if (p.resets > 0) " · 重置 ${p.resets} 次" else "")
            }
        }
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    private fun changeAsrDialect(dialect: Boolean) {
        AsrClient.setDialect(this, dialect)
        GuideManager.speak(if (dialect) "已切换到方言识别" else "已切换到普通话识别")
        refresh()
    }

    private fun chooseSurveyStage() {
        val items = arrayOf("使用前问卷（前测）", "使用后问卷（后测）")
        AlertDialog.Builder(this)
            .setTitle("填写哪一份问卷？")
            .setItems(items) { _, which ->
                val stage = if (which == 0) "pre" else "post"
                startActivity(Intent(this, QuestionnaireActivity::class.java)
                    .putExtra(QuestionnaireActivity.EXTRA_STAGE, stage))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 校准自检：先做静态检查，再让无障碍服务回到微信首页用 OCR 核对 4 个 Tab 与搜索 */
    private fun runCalibrationSelfCheck() {
        val dm = resources.displayMetrics
        val issues = Calibration.selfCheck(this, dm.widthPixels, dm.heightPixels)
        val basic = if (issues.isEmpty()) "✅ 坐标与模板检查通过"
        else "发现 ${issues.size} 个问题：\n" + issues.joinToString("\n") { "· $it" }
        val svc = MyAccessibilityService.instance
        if (issues.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("校准自检").setMessage(basic)
                .setPositiveButton("好", null).show()
            return
        }
        if (svc == null) {
            AlertDialog.Builder(this).setTitle("校准自检")
                .setMessage("$basic\n\n无障碍服务未开启，无法做微信界面核对（只做了静态检查）")
                .setPositiveButton("好", null).show()
            return
        }
        statusText.text = "正在到微信主界面核对校准，请稍等…"
        svc.selfCheckHomeByOcr { detail ->
            pendingSelfCheck = "$basic\n\n$detail"
            // 自检过程会把微信切到前台，这里把设置页拉回来，onResume 里显示结果
            startActivity(Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    private fun changeRate(rate: Float) {
        GuideManager.setSpeechRate(this, rate)
        GuideManager.speak("好的，我说话的速度调好了")
        refresh()
    }

    private fun doBind(code: String) {
        statusText.text = "正在绑定…"
        Backend.bind(code,
            onResult = { name ->
                statusText.text = "绑定成功：$name ✅"
                refresh()
                Backend.syncRelations()
                Backend.syncChatDown()
                Backend.syncLearnedPaths()
                AppLog.flush()
                // 绑定前在本地填过的问卷补传一次
                Survey.getLocal(this, "pre")?.let {
                    Backend.pushSurvey("pre", it.confidenceTotal, it.gsesTotal, it.answers)
                }
                Survey.getLocal(this, "post")?.let {
                    Backend.pushSurvey("post", it.confidenceTotal, it.gsesTotal, it.answers)
                }
            },
            onError = { err -> statusText.text = "绑定失败：$err" })
    }

    private fun showFeedbackDialog() {
        val edit = EditText(this).apply {
            hint = "请描述遇到的问题"
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("反馈问题")
            .setView(edit)
            .setPositiveButton("提交") { _, _ ->
                val text = edit.text.toString().trim()
                if (text.isEmpty()) {
                    GuideManager.speak("反馈内容不能为空")
                } else {
                    Backend.pushFeedback(text)
                    GuideManager.speak("反馈已提交，谢谢您")
                    statusText.text = "反馈已提交 ✅"
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun requestOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun requestIgnoreBattery() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            statusText.text = "已允许后台运行 ✅"
        } else {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun checkTts() {
        when (GuideManager.chineseReady) {
            null -> {
                GuideManager.initTts(this)
                statusText.text = "正在检测中文语音，请稍后再点一次…"
            }
            true -> {
                GuideManager.speak("中文语音正常")
                statusText.text = "中文语音：✅ 可用"
            }
            false -> {
                GuideManager.speak("中文语音包还没装好，我带你去下载")
                try {
                    startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (e: Exception) {
                    try {
                        startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                    } catch (e2: Exception) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                }
            }
        }
    }
}
