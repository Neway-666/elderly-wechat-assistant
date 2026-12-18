package com.example.elderlyassistant

import android.graphics.Bitmap
import android.graphics.Point
import android.util.Log

/**
 * 像素模板匹配：在截图上、以参考坐标为中心的有限区域内，找与图标模板最像的位置。
 *
 * 模板来自本机微信实际截图裁剪（同源像素），用灰度图 + 平方差（SSD）度量即可靠，
 * 且只需在参考坐标附近搜索（半径 [radius]），避免全图滑动太慢。
 */
object IconMatcher {

    private const val TAG = "IconMatcher"

    /** 平均每像素灰度差超过该值（≈90）视为不匹配 */
    private const val MAX_AVG_DIFF = 90.0

    /** 在 [bitmap] 上、以 ([refX],[refY]) 为中心 [radius] 像素范围内，搜索 [template] 的最佳匹配中心（截图坐标）。 */
    fun find(bitmap: Bitmap, template: Bitmap, refX: Int, refY: Int, radius: Int = 120): Point? {
        val tw = template.width
        val th = template.height
        if (tw <= 0 || th <= 0 || bitmap.width < tw || bitmap.height < th) return null

        // 搜索区域（保证模板不越界）
        val left = (refX - radius).coerceIn(0, bitmap.width - tw)
        val top = (refY - radius).coerceIn(0, bitmap.height - th)
        val right = (refX + radius).coerceIn(left, bitmap.width - tw)
        val bottom = (refY + radius).coerceIn(top, bitmap.height - th)
        if (right < left || bottom < top) return null

        // 只灰度「搜索区域 + 模板尺寸」这一块，避免灰度整张截图
        val sw = right - left + tw
        val sGray = grayRegion(bitmap, left, top, sw, bottom - top + th)
        val tGray = grayRegion(template, 0, 0, tw, th)

        val w = right - left + 1
        val h = bottom - top + 1
        var bestX = 0
        var bestY = 0
        var bestScore = Long.MAX_VALUE
        for (oy in 0 until h) {
            var s = oy * sw
            for (ox in 0 until w) {
                var sum = 0L
                var si = s + ox
                var ti = 0
                for (ty in 0 until th) {
                    for (tx in 0 until tw) {
                        val d = sGray[si + tx] - tGray[ti + tx]
                        sum += d * d
                    }
                    si += sw
                    ti += tw
                }
                if (sum < bestScore) {
                    bestScore = sum
                    bestX = ox
                    bestY = oy
                }
            }
        }

        val avg = bestScore.toDouble() / (tw * th)
        Log.d(TAG, "匹配得分 avg=$avg（阈值 $MAX_AVG_DIFF）")
        if (avg > MAX_AVG_DIFF * MAX_AVG_DIFF) return null

        return Point(left + bestX + tw / 2, top + bestY + th / 2)
    }

    /** 截取位图区域并转灰度（Rec. 601 加权），返回 0..255 的单字节数组 */
    private fun grayRegion(bitmap: Bitmap, x: Int, y: Int, w: Int, h: Int): IntArray {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, x, y, w, h)
        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return gray
    }
}
