package com.example.elderlyassistant

import android.content.Context

/** 关系称谓 → 微信名的映射（如「儿子」→「张三」）。老人输入「给儿子打视频」时用它找真实微信名。 */
object RelationMap {

    private const val PREFS = "relation_map"

    fun save(context: Context, alias: String, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(alias, name).apply()
    }

    fun get(context: Context, alias: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(alias, null)

    fun remove(context: Context, alias: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(alias).apply()
    }

    /** 当前全部映射（称谓 → 微信名），用于把一句话里的称谓替换成真实微信名 */
    fun all(context: Context): Map<String, String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k to it } }
            .toMap()

    /** 用服务器拉下的关系映射整体覆盖本地（子女端是权威配置） */
    fun saveAll(context: Context, map: Map<String, String>) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = sp.edit().clear()
        for ((alias, name) in map) editor.putString(alias, name)
        editor.apply()
    }
}
