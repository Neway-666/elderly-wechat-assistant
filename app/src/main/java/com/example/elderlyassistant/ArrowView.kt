package com.example.elderlyassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** 只画一个红色三角箭头（不带文字），用于指示目标位置。默认尖端朝下（画在目标上方）；目标在屏幕顶部时尖端朝上。 */
class ArrowView(context: Context) : View(context) {

    /** 三角形的高度（px），由外部传入 */
    var arrowHeightPx: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    /** true = 尖端朝上（箭头画在目标下方，用于屏幕顶部的搜索框/加号等） */
    var pointingUp: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF3B30")
    }

    // 白色描边，让红箭头在微信深浅不一的背景上更醒目
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val ah = arrowHeightPx.toFloat().coerceIn(0f, height.toFloat())
        val cx = w / 2f

        val arrow = Path().apply {
            if (pointingUp) {
                // 尖端朝上：底边在下、顶点在上
                moveTo(cx - ah, ah)
                lineTo(cx + ah, ah)
                lineTo(cx, 0f)
            } else {
                // 尖端朝下：底边在上、顶点在下
                moveTo(cx - ah, 0f)
                lineTo(cx + ah, 0f)
                lineTo(cx, ah)
            }
            close()
        }
        canvas.drawPath(arrow, arrowPaint)
        canvas.drawPath(arrow, outlinePaint)
    }
}
