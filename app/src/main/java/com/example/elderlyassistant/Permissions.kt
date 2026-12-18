package com.example.elderlyassistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * 权限 / 系统开关的检测工具（悬浮窗、无障碍、通知、后台运行）。
 * MainActivity 和 PermissionGuideActivity 共用，避免两处各写一份检测逻辑。
 */
object Permissions {

    fun canDrawOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = "${context.packageName}/${MyAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    /** Android 13+ 才需要运行时申请通知权限；更老版本默认视为已允许 */
    fun notificationsGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBattery(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** 核心三项（悬浮窗 / 无障碍 / 通知）是否全部就绪——这是能正常演示的最低要求 */
    fun allReady(context: Context): Boolean =
        canDrawOverlay(context) && isAccessibilityEnabled(context) && notificationsGranted(context)
}
