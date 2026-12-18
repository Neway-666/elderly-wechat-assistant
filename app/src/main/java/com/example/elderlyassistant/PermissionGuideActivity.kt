package com.example.elderlyassistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 首次启动的权限引导页：逐项检查并引导老人开启 悬浮窗 / 无障碍 / 通知 / 后台运行。
 * 每一项点按钮会跳到对应系统设置页，返回本页时 onResume 自动刷新状态。
 * 前三项（悬浮窗 / 无障碍 / 通知）全部就绪后，「开始使用」才可点，进入主界面。
 */
class PermissionGuideActivity : AppCompatActivity() {

    private class Step(
        val title: String,
        val desc: String,
        val check: (Context) -> Boolean,
        val go: (Activity) -> Unit
    )

    private val steps = listOf(
        Step(
            title = "① 开启悬浮窗",
            desc = "让红色箭头能画在微信上面。点「去开启」→ 在列表里找到「老人微信助手」→ 打开「允许显示在其他应用上层」的开关 → 按返回键回到这里",
            check = { Permissions.canDrawOverlay(it) }
        ) { act ->
            act.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${act.packageName}"))
            )
        },
        Step(
            title = "② 开启无障碍服务",
            desc = "点「去开启」后，在打开的页面里找到「老人微信助手」→ 点进去 → 打开右上角的开关 → 再返回这里",
            check = { Permissions.isAccessibilityEnabled(it) },
            go = { act -> act.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        ),
        Step(
            title = "③ 允许通知",
            desc = "让助手能在后台一直待命。点「去开启」→ 打开「允许通知」的开关 → 按返回键回到这里",
            check = { Permissions.notificationsGranted(it) }
        ) { act ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                act.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, act.packageName)
                )
            }
        },
        Step(
            title = "④ 允许后台运行（建议）",
            desc = "防止手机把助手关掉。点「去开启」→ 在弹出的提示里选择「允许」→ 按返回键回到这里",
            check = { Permissions.isIgnoringBattery(it) }
        ) { act ->
            act.startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${act.packageName}")
                )
            )
        }
    )

    private val statusViews = mutableListOf<Pair<TextView, TextView>>()
    private lateinit var btnStart: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permission_guide)

        GuideManager.initTts(this)

        val container = findViewById<LinearLayout>(R.id.stepContainer)
        steps.forEach { step -> container.addView(buildStepCard(step)) }

        btnStart = findViewById(R.id.btnStart)
        btnStart.setOnClickListener {
            if (Permissions.allReady(this)) {
                FirstRun.markGuided(this)
                goMain()
            }
        }
        findViewById<Button>(R.id.btnSkip).setOnClickListener {
            FirstRun.markGuided(this)
            goMain()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun buildStepCard(step: Step): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val title = TextView(this).apply {
            text = step.title
            textSize = 20f
            setTextColor(Color.parseColor("#15201A"))
            typeface = Typeface.DEFAULT_BOLD
        }
        val desc = TextView(this).apply {
            text = step.desc
            textSize = 17f
            setTextColor(Color.parseColor("#66756C"))
            setLineSpacing(0f, 1.3f)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val status = TextView(this).apply {
            textSize = 16f
        }
        val btn = TextView(this).apply {
            text = "去开启"
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#07C160"))
            }
            setOnClickListener {
                step.go(this@PermissionGuideActivity)
            }
        }
        row.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)))

        card.addView(title)
        card.addView(desc)
        card.addView(
            row,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        )

        statusViews.add(status to btn)
        return card
    }

    private fun refresh() {
        steps.forEachIndexed { i, step ->
            val ok = step.check(this)
            val (status, btn) = statusViews[i]
            if (ok) {
                status.text = "✅ 已完成"
                status.setTextColor(Color.parseColor("#07C160"))
                btn.visibility = View.GONE
            } else {
                status.text = "❌ 未完成"
                status.setTextColor(Color.parseColor("#E8453C"))
                btn.visibility = View.VISIBLE
            }
        }
        val allOk = Permissions.allReady(this)
        btnStart.isEnabled = allOk
        btnStart.alpha = if (allOk) 1f else 0.5f
    }

    private fun goMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
