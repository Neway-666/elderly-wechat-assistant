package com.example.elderlyassistant

import android.app.Application

/** 进程级初始化 + 全局崩溃捕获上报（见 AppLog 与 server POST /api/logs） */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        Backend.init(this)
        installCrashHandler()
        AppLog.info("App", "App 启动")
        // 补传上次崩溃 / 未上传的日志（loadPending 已在 AppLog.init 里读回队列）
        AppLog.flush()
    }

    private fun installCrashHandler() {
        val def = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val stack = e.stackTrace.take(10).joinToString("\n") { it.toString() }
                AppLog.crash("Crash", "${e.javaClass.name}: ${e.message}\n$stack")
                // 给异步上传留一点时间（来不及也已落盘，下次启动补传）
                Thread.sleep(300)
            } catch (_: Exception) {}
            def?.uncaughtException(t, e)
        }
    }
}
