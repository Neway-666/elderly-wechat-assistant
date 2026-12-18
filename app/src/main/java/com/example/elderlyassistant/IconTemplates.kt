package com.example.elderlyassistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * 图标模板的本地存储（filesDir/icon_templates/ 下的 PNG）。
 * 模板来自本机微信实际截图裁剪（见 MyAccessibilityService.captureIconTemplate），
 * 是像素模板匹配的「打底」来源——微信官方不公开 App 内图标的精确像素，截图裁剪最可靠。
 */
object IconTemplates {

    private const val TAG = "IconTemplates"
    private const val DIR = "icon_templates"

    fun save(context: Context, name: String, bitmap: Bitmap) {
        try {
            val f = File(context.filesDir, "$DIR/$name.png")
            f.parentFile?.mkdirs()
            FileOutputStream(f).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "保存模板失败 $name: ${e.message}")
        }
    }

    fun load(context: Context, name: String): Bitmap? {
        return try {
            val f = File(context.filesDir, "$DIR/$name.png")
            if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        } catch (e: Exception) {
            Log.w(TAG, "读取模板失败 $name: ${e.message}")
            null
        }
    }

    fun has(context: Context, name: String): Boolean =
        File(context.filesDir, "$DIR/$name.png").exists()
}
