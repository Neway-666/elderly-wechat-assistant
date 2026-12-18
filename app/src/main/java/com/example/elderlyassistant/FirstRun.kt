package com.example.elderlyassistant

import android.content.Context

/** 首次启动引导状态。完成权限引导后写标记，避免每次启动都弹引导页。 */
object FirstRun {

    private const val PREFS = "first_run"
    private const val KEY_GUIDED = "guided_done"

    fun isGuided(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GUIDED, false)

    fun markGuided(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_GUIDED, true).apply()
    }

    /** 演示用：重置后下次启动重新走引导 */
    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
