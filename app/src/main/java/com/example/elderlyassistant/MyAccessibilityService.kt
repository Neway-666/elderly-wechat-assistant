package com.example.elderlyassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Bitmap
import android.view.Display
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

class MyAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())

    // 截图 + OCR 找按钮（微信不暴露无障碍节点时使用）
    private var ocrBusy = false
    private var homeTarget: String? = null
    // 当前目标连续 OCR 未命中的计数（决定：原地重试 → 向下滚动 → 放弃）
    private var missTarget: String? = null
    private var missCount = 0
    // 截图坐标 → 屏幕坐标的全局偏移（用通讯录 Tab 锚点算出后缓存，详情页等无底部 Tab 的页面复用）
    private var screenOffsetX = 0
    private var screenOffsetY = 0
    private var hasScreenOffset = false

    // 只引导模式：画完箭头后等老人真的点了（微信界面发生变化）再进下一步
    private var waitingAction = false
    private var waitingTargetName: String? = null
    private var lastGuideRect: Rect? = null
    private var waitGen = 0
    private var waitRemindCount = 0
    private var waitArrowShown = false
    private var pendingActed = false

    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    companion object {
        private const val TAG = "ElderlyAssistant"
        private const val MAX_RETRY = 10

        // OCR 未找到目标时的策略：先原地重试几次（等页面加载），再向下滚动几屏，最后放弃
        private const val PLAIN_RETRY = 3
        private const val MAX_SCROLL = 5

        // 引导老人输入文字时：每隔多久截图看一次结果、最多等多少次（约 20 * 1.2s ≈ 24 秒）
        private const val INPUT_INTERVAL_MS = 1200L
        private const val INPUT_MAX_WAIT = 20

        private const val NOTIF_ID = 1001

        // 微信底部 4 个 Tab 的中心 X 坐标（占屏宽比例）：微信 / 通讯录 / 发现 / 我
        private val TAB_FRACTIONS = mapOf(
            "微信" to 0.125f, "通讯录" to 0.375f, "发现" to 0.625f, "我" to 0.875f
        )

        // 微信底部 Tab 中心距「物理屏幕底边」的偏移（dp）。微信 Tab 是贴底绘制的，约 28dp
        private const val TAB_CENTER_FROM_BOTTOM_DP = 28

        // 箭头提示显示多久后自动消失（毫秒）
        private const val ARROW_DISMISS_MS = 6000L

        // 等老人点击：超过这个时间无操作就再指一次
        private const val WAIT_TIMEOUT_MS = 20000L
        // 最多提醒几次（提醒太多次反而打击信心）
        private const val WAIT_MAX_REMIND = 2
        // L2/L3 先由老人自行找，超过这个时间还没动就画箭头帮忙（降回 L1）
        private const val WAIT_FALLBACK_MS = 8000L

        // 回主界面最多按几次返回键
        private const val MAX_BACK_HOME = 6

        // 除底部 Tab 外可单独校准的项（搜索框、右上角加号、聊天信息页的好友头像）：
        // OCR 无法识别或内容因人而异，直接使用校准时的坐标
        private val CALIBRATED_ICONS = setOf("搜索", "加号", "聊天头像")

        // 纯图标入口：OCR 无法识别，用像素模板匹配定位（模板来自校准时的截图裁剪）。
        // 音视频通话/视频通话/语音通话在聊天信息页和弹层里都有文字，交给 OCR 即可，不再做模板。
        private val ICON_TARGETS = setOf("相机", "聊天加号", "聊天更多")

        // 供 GuideManager 调用（如校准前回主界面）
        @Volatile
        var instance: MyAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "无障碍服务已连接")
        AppLog.info("Accessibility", "无障碍服务已连接")

        // XML 里已声明 canPerformGestures / canRetrieveWindowContent。
        // 这里在「当前服务信息」基础上补运行时参数，不能用 new AccessibilityServiceInfo() 覆盖（否则会把能力清零）。
        val info = serviceInfo
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPES_ALL_MASK
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            info.notificationTimeout = 100
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            setServiceInfo(info)
            val canGesture = info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
            Log.d(TAG, "服务参数已配置 canRetrieveWindowContent=${info.canRetrieveWindowContent} canPerformGestures=$canGesture")
        } else {
            Log.w(TAG, "拿不到 serviceInfo，跳过运行时配置")
        }

        OverlayController.init(this)
        OverlayController.showBall(this)

        // 提升为前台服务（带常驻通知），防止清理后台时被系统杀掉
        startForegroundService()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AppLog.warn("Accessibility", "无障碍服务被解绑（可能被系统关闭）")
        return super.onUnbind(intent)
    }

    /** 提升为前台服务：带常驻通知，避免清理后台时被系统杀掉/关闭 */
    private fun startForegroundService() {
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            Log.d(TAG, "已提升为前台服务")
        } catch (e: Exception) {
            Log.w(TAG, "startForeground 失败：${e.message}")
        }
    }

    private fun buildNotification(): Notification {
        val channelId = "guide_service"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "引导服务", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, channelId) else Notification.Builder(this)
        return builder
            .setContentTitle("老人微信助手运行中")
            .setContentText("正在为你提供引导，请勿关闭")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return

        val pkg = event.packageName?.toString() ?: "?"

        // 校准流程：微信窗口切到前台时，通知 GuideManager 开始第一步
        if (pkg == "com.tencent.mm" && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            GuideManager.onWechatForeground()
        }

        // 只引导模式：等老人点击时，微信界面一变化就说明他点了，推进下一步
        if (pkg == "com.tencent.mm" && onUserActed()) return

        // 非微信 App：直接忽略。
        // 注意：这里绝不能再遍历/打印控件树——系统里其它 App 的内容变化事件非常频繁，
        // 每次都 dump 会影响系统性能并产生大量日志。
        if (pkg != "com.tencent.mm") return

        val target = GuideManager.pendingTarget ?: return
        Log.d(TAG, "微信事件 ${typeName(type)} 目标=$target")
        searchAndAct(target, 0)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        AppLog.warn("Accessibility", "无障碍服务被销毁")
        instance = null
        super.onDestroy()
    }

    /** 目标可能是 "界面与显示|通用" 这种多候选写法（微信不同版本菜单名不同），拆成候选列表 */
    private fun candidates(target: String): List<String> =
        target.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    /** 在全屏幕所有窗口里找目标文字（不局限于微信窗口，避免漏掉内容） */
    private fun searchAllWindows(target: String): AccessibilityNodeInfo? {
        val cands = candidates(target)
        try {
            val active = rootInActiveWindow
            if (active != null) {
                Log.d(TAG, "活动窗口 pkg=${active.packageName} ${describeWindow(active)}")
                for (c in cands) {
                    val n = findTarget(active, c) ?: findByText(active, c)
                    if (n != null) return n
                }
                active.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "搜活动窗口失败：${e.message}")
        }
        try {
            for (w in windows) {
                val r = w.root ?: continue
                Log.d(TAG, "窗口 type=${w.type} pkg=${r.packageName} ${describeWindow(r)}")
                for (c in cands) {
                    val n = findTarget(r, c) ?: findByText(r, c)
                    if (n != null) return n
                }
                r.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "搜所有窗口失败：${e.message}")
        }
        return null
    }

    /** 找目标：先无障碍节点，再底部 Tab 校准坐标，最后截图+OCR 找文字 */
    private fun searchAndAct(target: String, attempt: Int) {
        if (GuideManager.pendingTarget != target) return  // 已被处理或取消
        // 有新的引导目标（老人又说了一句）：取消上一个"等点击"状态
        if (waitingTargetName != null) {
            waitingAction = false
            waitingTargetName = null
            lastGuideRect = null
            waitGen++
        }

        // 1. 无障碍节点（快；微信读不到时为空）
        val node = searchAllWindows(target)
        if (node != null) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            node.recycle()
            GuideManager.pendingTarget = null
            Log.d(TAG, "节点命中 [$target] 坐标=$rect")
            performGuide(rect, target)
            return
        }

        // 已校准的图标（搜索/加号）：优先用真实校准坐标（纯图标/提示文字 OCR 无法识别）
        if (target in CALIBRATED_ICONS) {
            val cal = Calibration.getTab(this, target)
            if (cal != null) {
                val half = dp(24)
                val rect = Rect(cal.x - half, cal.y - half, cal.x + half, cal.y + half)
                GuideManager.pendingTarget = null
                Log.d(TAG, "使用校准图标坐标 [$target] (${cal.x},${cal.y})")
                performGuide(rect, target)
                return
            }
        }

        // 纯图标入口（相机/发送/通话）：优先像素模板匹配（无模板/无坐标则降级 OCR）
        if (target in ICON_TARGETS) {
            searchIcon(target, attempt)
            return
        }

        // 2. 底部 Tab：先确认已回到微信主界面（子页面里没有 Tab 栏，按坐标会误点空白）
        if (TAB_FRACTIONS.containsKey(target)) {
            ensureHomeThenClickTab(target)
            return
        }

        // 3. 截图 + OCR 找文字（微信不暴露节点时的兜底）
        captureAndFind(target, attempt)
    }

    /** 截取当前屏幕。成功回调拿到 ARGB_8888 位图（调用方负责 recycle），失败回调用于兜底 */
    private fun captureScreen(onBitmap: (Bitmap) -> Unit, onFail: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.w(TAG, "系统低于 Android 11，不支持截图")
            onFail()
            return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    try {
                        val hw = result.hardwareBuffer
                        val bmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.close()
                        if (bmp == null) {
                            Log.w(TAG, "截图为空")
                            onFail()
                        } else {
                            onBitmap(bmp)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "截图处理异常：${e.message}")
                        onFail()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "截图失败 code=$errorCode")
                    onFail()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "截图调用异常：${e.message}")
            onFail()
        }
    }

    /** 截图并在截图中用 OCR 找目标文字，找到后回主线程引导 */
    private fun captureAndFind(target: String, attempt: Int) {
        if (ocrBusy) return
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp -> runOcr(bmp, target, attempt) },
            onFail = {
                ocrBusy = false
                scheduleRetry(target, attempt)
            }
        )
    }

    /** 纯图标入口：截图后用像素模板匹配，在参考坐标附近找图标；无模板/无坐标则降级 OCR */
    private fun searchIcon(target: String, attempt: Int) {
        val ref = Calibration.getTab(this, target)
        val tmpl = IconTemplates.load(this, target)
        if (ref == null || tmpl == null) {
            // 音视频通话等项有时带文字，OCR 也能命中，降级兜底
            captureAndFind(target, attempt)
            return
        }
        if (ocrBusy) return
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    val refBmp = screenToBitmap(bmp, ref.x, ref.y)
                    val p = IconMatcher.find(bmp, tmpl, refBmp.x, refBmp.y)
                    bmp.recycle()   // 匹配结果只是坐标，位图用完必须回收（否则每次重试泄漏一张全屏位图）
                    handler.post {
                        ocrBusy = false
                        if (p != null && GuideManager.pendingTarget == target) {
                            GuideManager.pendingTarget = null
                            val sp = bitmapToScreen(bmp, p.x, p.y)
                            val half = dp(22)
                            val rect = Rect(sp.x - half, sp.y - half, sp.x + half, sp.y + half)
                            Log.d(TAG, "模板匹配命中 [$target] (${sp.x},${sp.y})")
                            performGuide(rect, target)
                        } else {
                            Log.d(TAG, "模板匹配未找到 [$target]（第 ${attempt + 1} 次）")
                            onOcrMiss(target, attempt)
                        }
                    }
                }.start()
            },
            onFail = {
                ocrBusy = false
                scheduleRetry(target, attempt)
            }
        )
    }

    /** 校准用：截图并在屏幕坐标 (cx, cy) 周围裁剪一块，存成图标模板 */
    fun captureIconTemplate(name: String, cx: Int, cy: Int, onDone: () -> Unit) {
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    try {
                        val p = screenToBitmap(bmp, cx, cy)
                        val half = dp(48)
                        val left = (p.x - half).coerceIn(0, bmp.width - 1)
                        val top = (p.y - half).coerceIn(0, bmp.height - 1)
                        val size = (half * 2).coerceAtMost(bmp.width - left).coerceAtMost(bmp.height - top)
                        if (size > 0) {
                            val cropped = Bitmap.createBitmap(bmp, left, top, size, size)
                            IconTemplates.save(this, name, cropped)
                            cropped.recycle()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "裁剪图标模板失败 $name: ${e.message}")
                    } finally {
                        bmp.recycle()
                    }
                    handler.post { onDone() }
                }.start()
            },
            onFail = { onDone() }
        )
    }

    /** 屏幕坐标 -> 截图坐标（截图的坐标系可能与屏幕有偏移，用已缓存的偏移校正） */
    private fun screenToBitmap(bmp: Bitmap, sx: Int, sy: Int): Point {
        if (hasScreenOffset) return Point(sx - screenOffsetX, sy - screenOffsetY)
        return Point(sx * bmp.width / resources.displayMetrics.widthPixels,
            sy * bmp.height / resources.displayMetrics.heightPixels)
    }

    /** 截图坐标 -> 屏幕坐标 */
    private fun bitmapToScreen(bmp: Bitmap, bx: Int, by: Int): Point {
        if (hasScreenOffset) return Point(bx + screenOffsetX, by + screenOffsetY)
        return Point(bx * resources.displayMetrics.widthPixels / bmp.width,
            by * resources.displayMetrics.heightPixels / bmp.height)
    }

    /** 当前前台活动窗口是否是微信 */
    private fun isWechatForeground(): Boolean {
        return try {
            val r = rootInActiveWindow
            val w = r?.packageName?.toString() == "com.tencent.mm"
            r?.recycle()
            w
        } catch (e: Exception) {
            false
        }
    }

    /** 让微信回到主界面（按返回键直到底部出现 Tab 栏），完成后回调；供校准前使用 */
    fun ensureHome(onHome: () -> Unit) {
        ensureHomeStep(0, onHome)
    }

    private fun ensureHomeStep(attempt: Int, onHome: () -> Unit) {
        if (ocrBusy) {
            handler.postDelayed({ ensureHomeStep(attempt, onHome) }, 400)
            return
        }
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    val result = analyzeBitmap(bmp)
                    val home = result != null && isHome(result, bmp.height)
                    val empty = result == null || result.textBlocks.isEmpty()
                    bmp.recycle()
                    handler.post {
                        ocrBusy = false
                        if (home) {
                            onHome()
                        } else if (attempt < MAX_BACK_HOME) {
                            when {
                                // 已经不在微信里（冷启动还没起来 / 被返回键退到桌面或自己 App）：重新拉起微信，不再按返回键
                                !isWechatForeground() -> {
                                    Log.d(TAG, "校准回主界面：不在微信，重新拉起微信")
                                    GuideManager.openWechat(this)
                                    handler.postDelayed({ ensureHomeStep(attempt + 1, onHome) }, 1400)
                                }
                                // 微信在前台但 OCR 没认到任何文字，多半还在启动/加载：等一等，不按返回键
                                empty -> {
                                    Log.d(TAG, "校准回主界面：微信加载中，等待（第 ${attempt + 1} 次）")
                                    handler.postDelayed({ ensureHomeStep(attempt + 1, onHome) }, 1000)
                                }
                                else -> {
                                    Log.d(TAG, "校准前回主界面：按返回键（第 ${attempt + 1} 次）")
                                    performGlobalAction(GLOBAL_ACTION_BACK)
                                    handler.postDelayed({ ensureHomeStep(attempt + 1, onHome) }, 900)
                                }
                            }
                        } else {
                            onHome()   // 退不回去也照常开始，避免卡住
                        }
                    }
                }.start()
            },
            onFail = {
                ocrBusy = false
                onHome()
            }
        )
    }

    /**
     * 校准自检（屏幕级）：回到微信主界面，截图 OCR 找底部 4 个 Tab 与顶部「搜索」，
     * 和校准坐标比较偏差；回调在主线线程，返回可读结果文本。
     */
    fun selfCheckHomeByOcr(onResult: (String) -> Unit) {
        ensureHome {
            if (ocrBusy) {
                handler.postDelayed({ selfCheckHomeByOcr(onResult) }, 500)
                return@ensureHome
            }
            ocrBusy = true
            captureScreen(
                onBitmap = { bmp ->
                    Thread {
                        val out = mutableListOf<String>()
                        try {
                            val result = analyzeBitmap(bmp)
                            if (result == null) {
                                out.add("OCR 识别失败，请确认无障碍服务与微信正常运行")
                            } else {
                                val tol = maxOf(dp(56), (bmp.width * 0.08f).toInt())
                                fun check(name: String, minFrac: Float, maxFrac: Float, hint: String) {
                                    val cal = Calibration.getTab(this@MyAccessibilityService, name)
                                    if (cal == null) { out.add("$name：未校准"); return }
                                    val box = findBestRect(result, name, bmp.height, minFrac, maxFrac)
                                    if (box == null) { out.add("$name：$hint"); return }
                                    val calB = screenToBitmap(bmp, cal.x, cal.y)
                                    val dist = Math.hypot((box.centerX() - calB.x).toDouble(),
                                        (box.centerY() - calB.y).toDouble()).toInt()
                                    out.add(if (dist <= tol) "$name：✓ 坐标一致（偏差 ${dist}px）"
                                            else "$name：✗ 偏差 ${dist}px，建议重新校准")
                                }
                                for (tab in listOf("微信", "通讯录", "发现", "我")) {
                                    check(tab, 0.75f, 1.0f, "在微信主界面没认出来（可能不在微信首页）")
                                }
                                check("搜索", 0.0f, 0.35f, "顶部没认出「搜索」框，可忽略")
                                out.add("（纯图标：相机 / 聊天更多 / 聊天加号 / 聊天头像 不在首页，需在对应页面人工确认）")
                            }
                        } catch (e: Exception) {
                            out.add("自检出错：${e.message}")
                        } finally {
                            bmp.recycle()
                        }
                        handler.post {
                            ocrBusy = false
                            onResult(out.joinToString("\n"))
                        }
                    }.start()
                },
                onFail = {
                    ocrBusy = false
                    handler.post { onResult("截图失败，请确认已开启悬浮窗 / 无障碍服务") }
                }
            )
        }
    }

    /** 底部 Tab 目标：先确认已回到微信主界面，再按坐标点 */
    private fun ensureHomeThenClickTab(target: String) {
        if (GuideManager.pendingTarget != target) return
        if (homeTarget != null) return   // 已在“回主界面”流程中，忽略外部重入
        homeTarget = target
        homeStep(target, 0)
    }

    /** 逐步退回主界面：每次先截图 OCR 判断是否已到主界面，没到就按一次返回键 */
    private fun homeStep(target: String, attempt: Int) {
        if (GuideManager.pendingTarget != target) { homeTarget = null; return }
        if (ocrBusy) {
            handler.postDelayed({ homeStep(target, attempt) }, 400)
            return
        }
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    val result = analyzeBitmap(bmp)
                    // 主界面确认的同时，用同一次 OCR 把 Tab 的准确位置找出来（不再靠估算坐标定位偏移）
                    val home = result != null && isHome(result, bmp.height)
                    val tabRect = result?.let { r ->
                        findBestRect(r, target, bitmapHeight = bmp.height)?.let { toScreen(it, bmp) }
                    }
                    bmp.recycle()
                    handler.post {
                        ocrBusy = false
                        if (GuideManager.pendingTarget != target) { homeTarget = null; return@post }
                        if (home) {
                            homeTarget = null
                            clickTab(target, tabRect)
                        } else if (attempt < MAX_BACK_HOME) {
                            Log.d(TAG, "不在主界面，按返回键（第 ${attempt + 1} 次）")
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            handler.postDelayed({ homeStep(target, attempt + 1) }, 900)
                        } else {
                            homeTarget = null
                            giveUpTab(target)
                        }
                    }
                }.start()
            },
            onFail = {
                ocrBusy = false
                if (attempt < MAX_BACK_HOME) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    handler.postDelayed({ homeStep(target, attempt + 1) }, 900)
                } else {
                    homeTarget = null
                    giveUpTab(target)
                }
            }
        )
    }

    /** 判断 OCR 结果是否来自微信主界面：屏幕底部 Tab 栏至少出现 2 个入口文字（只看底部 25%，避免子页面误判） */
    private fun isHome(result: Text, bitmapHeight: Int): Boolean {
        val tabs = setOf("微信", "通讯录", "发现", "我")
        val found = mutableSetOf<String>()
        fun scan(text: String, box: Rect?) {
            if (box == null || box.top < bitmapHeight * 0.75f) return
            for (t in tabs) if (text.contains(t)) found.add(t)
        }
        for (b in result.textBlocks) for (l in b.lines) for (el in l.elements) scan(el.text, el.boundingBox)
        for (b in result.textBlocks) for (l in b.lines) scan(l.text, l.boundingBox)
        for (b in result.textBlocks) scan(b.text, b.boundingBox)
        return found.size >= 2
    }

    /** 在主界面点击底部 Tab。优先用 OCR 定位到的文字框（最准），其次校准坐标，最后屏幕比例估算 */
    private fun clickTab(target: String, ocrRect: Rect? = null) {
        val cal = Calibration.getTab(this, target)
        val rect: Rect
        when {
            // 校准坐标最准（老人亲手点过的真实位置），优先于 OCR 和估算
            cal != null -> {
                val half = dp(24)
                rect = Rect(cal.x - half, cal.y - half, cal.x + half, cal.y + half)
                Log.d(TAG, "使用校准坐标 [$target] (${cal.x},${cal.y})")
            }
            ocrRect != null -> {
                rect = ocrRect
                Log.d(TAG, "OCR 定位 Tab [$target] rect=$rect")
            }
            else -> {
                rect = estimatedTabRect(TAB_FRACTIONS[target] ?: 0.5f)
                Log.d(TAG, "节点为空，坐标兜底 [$target] rect=$rect")
            }
        }
        GuideManager.pendingTarget = null
        performGuide(rect, target)
    }

    /** 退回主界面多次仍失败：放弃并提示，将微信切换至前台兜底 */
    private fun giveUpTab(target: String) {
        if (GuideManager.pendingTarget == target) {
            Log.w(TAG, "回主界面失败，放弃 [$target]")
            GuideManager.openWechat(this)
            GuideManager.abortPlan("请勿点击手机，本次操作已中断，请重新提问")
        }
    }

    /** 同步 OCR 整张图，返回识别结果（调用方负责 recycle 位图）；失败返回 null */
    private fun analyzeBitmap(bitmap: Bitmap): Text? {
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            Tasks.await(textRecognizer.process(image))
        } catch (e: Exception) {
            Log.w(TAG, "OCR 失败：${e.message}")
            null
        }
    }

    /**
     * 在 OCR 结果里用模糊匹配找目标文字框（位图坐标）。
     * bitmapHeight > 0 时只匹配位于屏幕底部 20% 的文字（定位底部 Tab 用，避免误命中顶部标题）。
     */
    private fun findBestRect(
        result: Text,
        target: String,
        bitmapHeight: Int = 0,
        minTopFrac: Float = 0.8f,
        maxTopFrac: Float = 1.0f
    ): Rect? {
        var best: Rect? = null
        var bestScore = 0
        fun consider(text: String, box: Rect?) {
            if (box == null) return
            // 只匹配 [minTopFrac, maxTopFrac] 这段纵向区域里的文字：
            // 底部 Tab 取 0.8~1.0；找搜索结果取 0.15~0.68（避开顶部输入框和底部键盘联想词）
            if (bitmapHeight > 0) {
                if (box.top < bitmapHeight * minTopFrac) return
                if (box.top > bitmapHeight * maxTopFrac) return
            }
            val s = matchScore(text, target)
            if (s > 0 && (s > bestScore || (s == bestScore && smaller(box, best)))) {
                bestScore = s
                best = Rect(box)
            }
        }
        // 元素级 → 行级 → 块级，逐级放宽
        for (block in result.textBlocks) {
            for (line in block.lines) for (el in line.elements) consider(el.text, el.boundingBox)
        }
        for (block in result.textBlocks) {
            for (line in block.lines) consider(line.text, line.boundingBox)
        }
        for (block in result.textBlocks) consider(block.text, block.boundingBox)
        if (best != null) Log.d(TAG, "OCR 匹配 [$target] 相似度=$bestScore")
        return best
    }

    /** 收集区域内所有匹配文字的框，按相似度降序、位置从上到下排序（输入结果页用：要能在多个同名文字里挑对位置） */
    private fun findAllRects(result: Text, target: String, bitmapHeight: Int, minTopFrac: Float, maxTopFrac: Float): List<Rect> {
        val hits = mutableListOf<Pair<Int, Rect>>()
        fun consider(text: String, box: Rect?) {
            if (box == null) return
            if (bitmapHeight > 0 && (box.top < bitmapHeight * minTopFrac || box.top > bitmapHeight * maxTopFrac)) return
            val sc = matchScore(text, target)
            if (sc > 0) hits.add(sc to Rect(box))
        }
        for (block in result.textBlocks) for (line in block.lines) for (el in line.elements) consider(el.text, el.boundingBox)
        for (block in result.textBlocks) for (line in block.lines) consider(line.text, line.boundingBox)
        for (block in result.textBlocks) consider(block.text, block.boundingBox)
        return hits.sortedWith(compareByDescending<Pair<Int, Rect>> { it.first }.thenBy { it.second.top })
            .map { it.second }
    }

    /** 输入法（键盘）窗口在屏幕上的顶部 y；无法获取时返回 null */
    private fun imeTopScreen(): Int? {
        return try {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w ->
                val r = Rect()
                w.getBoundsInScreen(r)
                if (r.height() > 0 && r.top > 0) r.top else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 多候选目标（"界面与显示|通用"）逐个试，返回第一个命中的框 */
    private fun findBestRectAny(
        result: Text,
        target: String,
        bitmapHeight: Int = 0,
        minTopFrac: Float = 0.8f,
        maxTopFrac: Float = 1.0f
    ): Rect? {
        for (c in candidates(target)) {
            val r = findBestRect(result, c, bitmapHeight, minTopFrac, maxTopFrac)
            if (r != null) return r
        }
        return null
    }

    /** 位图坐标 -> 屏幕坐标 */
    private fun toScreen(rect: Rect, bitmap: Bitmap): Rect {
        val sx = resources.displayMetrics.widthPixels.toFloat() / bitmap.width
        val sy = resources.displayMetrics.heightPixels.toFloat() / bitmap.height
        return Rect(
            (rect.left * sx).toInt(), (rect.top * sy).toInt(),
            (rect.right * sx).toInt(), (rect.bottom * sy).toInt()
        )
    }

    /**
     * 联系人/搜索结果 位图坐标 -> 屏幕坐标。
     * takeScreenshot 的截图可能不含顶部状态栏，直接按比例缩放会让箭头/点击整体偏上；
     * 这里用已校准的底部「通讯录」Tab 坐标做锚点，算出截图与屏幕之间的平移量来校正。
     */
    private fun contactRectToScreen(bitmap: Bitmap, result: Text, rect: Rect): Rect {
        // 优先复用已缓存的全局偏移（详情页等没有底部 Tab 的页面也能校正，避免点击整体偏上）
        if (hasScreenOffset) return offset(rect, screenOffsetX, screenOffsetY)
        val cal = Calibration.getTab(this, "通讯录")
        if (cal != null) {
            val tabRect = findBestRect(result, "通讯录", bitmap.height, 0.75f)
            if (tabRect != null) {
                screenOffsetX = cal.x - tabRect.exactCenterX().toInt()
                screenOffsetY = cal.y - tabRect.exactCenterY().toInt()
                hasScreenOffset = true
                Log.d(TAG, "坐标标定：通讯录Tab 校准=(${cal.x},${cal.y}) OCR中心=(${tabRect.exactCenterX().toInt()},${tabRect.exactCenterY().toInt()}) 偏移=($screenOffsetX,$screenOffsetY)")
                return offset(rect, screenOffsetX, screenOffsetY)
            }
        }
        return toScreen(rect, bitmap)
    }

    private fun offset(rect: Rect, ox: Int, oy: Int): Rect =
        Rect(rect.left + ox, rect.top + oy, rect.right + ox, rect.bottom + oy)

    /** 在后台线程跑 OCR，结果回主线程 */
    private fun runOcr(bitmap: Bitmap, target: String, attempt: Int) {
        Thread {
            val rect = ocrFind(bitmap, target)
            handler.post {
                ocrBusy = false
                if (GuideManager.pendingTarget != target) return@post
                if (rect != null) {
                    GuideManager.pendingTarget = null
                    Log.d(TAG, "OCR 命中 [$target] 坐标=$rect")
                    performGuide(rect, target)
                } else {
                    Log.d(TAG, "OCR 未找到 [$target]（第 ${attempt + 1} 次）")
                    onOcrMiss(target, attempt)
                }
            }
        }.start()
    }

    /** OCR 识别整张截图，返回目标文字在屏幕上的坐标（未找到返回 null） */
    private fun ocrFind(bitmap: Bitmap, target: String): Rect? {
        return try {
            val result = analyzeBitmap(bitmap) ?: return null
            Log.d(TAG, "OCR 全文=${result.text.take(200)}")
            // click 目标的 OCR 坐标也要做截图→屏幕偏移校正，否则详情页点「发消息」会整体偏上点到视频号
            findBestRectAny(result, target)?.let { contactRectToScreen(bitmap, result, it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** 目标与识别文字的相似度：0=不匹配，3=完全相同，2=包含关系，1=字符重合度≥60% */
    private fun matchScore(ocrText: String, target: String): Int {
        // 先归一化：把识别文本里的繁体字转回简体（如「理財」→「理财」），再比较
        val a = OcrNormalize.normalize(ocrText.trim())
        val t = OcrNormalize.normalize(target)
        if (a.isEmpty() || t.isEmpty()) return 0
        if (a == t) return 3
        if (a.contains(t) || t.contains(a)) {
            // 包含关系要求较短的一侧至少 2 个字，避免单字误命中
            return if (minOf(a.length, t.length) >= 2) 2 else 0
        }
        val short = if (a.length <= t.length) a else t
        val long = if (a.length <= t.length) t else a
        if (short.length < 2) return 0
        val hit = short.count { long.contains(it) }
        // OCR 经常认错一个字（如「钱包」被认成「我包」）：允许最多错 1 个字
        return if (hit >= short.length - 1) 1 else 0
    }

    /** a 是否比 b 面积更小（b 为 null 时返回 true），同相似度时选更贴近按钮的框 */
    private fun smaller(a: Rect, b: Rect?): Boolean {
        if (b == null) return true
        return a.width() * a.height() < b.width() * b.height()
    }

    /** 画箭头 + 语音播报。本应用只做引导，绝不代代替老人点击微信。 */
    private fun performGuide(rect: Rect, target: String) {
        // 命中即代表本次查找成功，清空未命中计数。
        // 此前不清零：同一个按钮第二次再找时，会沿用上一轮的 missCount（可能已到 8），
        // 于是偶尔一两次未命中就直接 giveUp，表现为「第二次用同一个功能就提示中断」。
        if (missTarget == target) {
            missTarget = null
            missCount = 0
        }
        val cx = rect.exactCenterX()
        val cy = rect.exactCenterY()
        val spoken = GuideManager.spokenName(target)
        val level = GuideManager.currentTaskLevel
        // 顶部同步显示文字提示（未开启声音也能看）
        OverlayController.showGuideTip("请点击「$spoken」")

        // 渐进式脚手架：L1 箭头+语音；L2 只语音；L3 只说目标，由老人自行找。
        // 只引导、不代点：App 永远不代替老人点微信，所有点击都由老人本人完成。
        waitArrowShown = level <= 1
        when {
            level <= 1 -> {
                // 箭头画在目标正上方、尖端朝下指向目标（留有空隙）
                OverlayController.showArrow(cx.toInt(), cy.toInt())
                Log.d(TAG, "画箭头 target=$target 尖端=(${cx.toInt()},${cy.toInt()}) 等级=L$level")
                GuideManager.speak("请点击$spoken")
                handler.postDelayed({ OverlayController.hideArrow() }, ARROW_DISMISS_MS)
            }
            else -> {
                // L2 半引导 / L3 放手：都只语音说「请点击X」，不画箭头；不多说别的
                Log.d(TAG, "只语音引导 target=$target 等级=L$level")
                GuideManager.speak("请点击$spoken")
            }
        }
        beginWaitingForAction(target, rect)
    }

    /** 开始等待老人点击这一步 */
    private fun beginWaitingForAction(target: String, rect: Rect) {
        lastGuideRect = Rect(rect)
        waitingTargetName = target
        waitingAction = false
        pendingActed = false
        waitRemindCount = 0
        val gen = ++waitGen
        val timeout = if (waitArrowShown) WAIT_TIMEOUT_MS else WAIT_FALLBACK_MS
        // 800ms 后再开始监听，跳过画箭头/播报自己造成的界面事件
        handler.postDelayed({
            if (gen != waitGen) return@postDelayed
            waitingAction = true
            // 老人在 800ms 内就点了（事件来得早）：补记一次，直接推进
            if (pendingActed) {
                pendingActed = false
                onUserActed()
            } else {
                handler.postDelayed({ onWaitTimeout(gen, target) }, timeout)
            }
        }, 800)
    }

    /** 老人还没点：L2/L3 先降级画箭头；L1 再指一次；提醒够次数就放弃等待（不再往下推进，避免乱跳） */
    private fun onWaitTimeout(gen: Int, target: String) {
        if (gen != waitGen || waitingTargetName != target) return
        val r = lastGuideRect ?: return

        // L2/L3：老人自行未找到 → 给箭头帮忙，并记一次「需要提示」（下次退回 L1）
        if (!waitArrowShown) {
            waitArrowShown = true
            GuideManager.currentTaskLevel = 1
            GuideManager.planHadFallback = true
            LearningProgress.recordFallback(this, GuideManager.currentTaskKey, GuideManager.currentTaskName)
            GuideManager.speak("请点击${GuideManager.spokenName(target)}")
            OverlayController.showGuideTip("请点击「${GuideManager.spokenName(target)}」")
            OverlayController.showArrow(r.exactCenterX().toInt(), r.exactCenterY().toInt())
            handler.postDelayed({ OverlayController.hideArrow() }, ARROW_DISMISS_MS)
            waitRemindCount = 0
            waitingAction = true
            handler.postDelayed({ onWaitTimeout(gen, target) }, WAIT_TIMEOUT_MS)
            return
        }

        if (waitRemindCount >= WAIT_MAX_REMIND) {
            waitingAction = false
            waitingTargetName = null
            lastGuideRect = null
            waitGen++
            return
        }
        waitRemindCount++
        GuideManager.speak("请点击${GuideManager.spokenName(target)}")
        OverlayController.showGuideTip("请点击「${GuideManager.spokenName(target)}」")
        OverlayController.showArrow(r.exactCenterX().toInt(), r.exactCenterY().toInt())
        handler.postDelayed({ OverlayController.hideArrow() }, ARROW_DISMISS_MS)
        waitingAction = true
        handler.postDelayed({ onWaitTimeout(gen, target) }, WAIT_TIMEOUT_MS)
    }

    /** 取消「等老人点击」状态（新任务开始时调用，避免旧定时器干扰新计划） */
    fun cancelWaiting() {
        waitingAction = false
        waitingTargetName = null
        lastGuideRect = null
        pendingActed = false
        waitGen++
    }

    /** 微信界面发生变化 → 认为老人点过了，推进下一步（返回 true 表示已处理，本次事件不用再搜目标） */
    private fun onUserActed(): Boolean {
        if (waitingTargetName == null) return false
        if (!waitingAction) {
            // 还在 800ms 防抖窗口内：先记录，等窗口结束再推进
            pendingActed = true
            return true
        }
        val t = waitingTargetName ?: return false
        waitingAction = false
        pendingActed = false
        waitingTargetName = null
        lastGuideRect = null
        waitGen++
        Log.d(TAG, "界面变化，推进下一步（等待目标=$t）")
        advanceToNext(700)
        return true
    }

    /** 延迟推进下一步，避免上一步的语音/箭头还没结束就跳到下一步 */
    private fun advanceToNext(delayMs: Long) {
        val gen = GuideManager.planGeneration()
        handler.postDelayed({
            // 期间老人又说了新指令 / 退出了：不再推进旧计划
            if (gen != GuideManager.planGeneration()) return@postDelayed
            val hasNext = GuideManager.advance()
            if (hasNext) {
                val target = GuideManager.pendingTarget
                val input = GuideManager.pendingInput
                val find = GuideManager.pendingFind
                when {
                    target != null -> searchAndAct(target, 0)
                    input != null -> startInputWatch()
                    find != null -> startFindWatch()
                }
            } else {
                // 最后一步点完后，计划结束，播报收尾提示；并记录本次学习进步
                OverlayController.hideExitButton()
                OverlayController.hideGuideTip()
                GuideManager.finishHint?.let { GuideManager.speak(it) }
                LearningProgress.recordComplete(
                    this, GuideManager.currentTaskKey, GuideManager.currentTaskName,
                    advanced = !GuideManager.planHadFallback
                )
                GuideManager.notifyPlanDone(this)
            }
        }, delayMs)
    }

    /** 按屏幕比例估算微信底部 Tab 的点击区域 */
    private fun estimatedTabRect(fraction: Float): Rect {
        val dm = resources.displayMetrics
        val cx = (dm.widthPixels * fraction).toInt()
        // 微信底部 Tab 是「贴底」绘制的（edge-to-edge），中心距物理屏幕底边约 28dp。
        // 系统上报的 navigationBars 只是手势区/导航区高度，不能再减，否则会点到 Tab 上方的空白。
        val cy = dm.heightPixels - dp(TAB_CENTER_FROM_BOTTOM_DP)
        Log.d(TAG, "坐标兜底：屏高=${dm.heightPixels} 导航栏=${navBarHeight()} 目标中心=($cx,$cy)")
        val half = dp(16)   // 只作箭头锚点，不画框
        return Rect(cx - half, cy - half, cx + half, cy + half)
    }

    /** 系统底部导航栏高度（px）。手势导航≈0~小，三键导航≈48dp */
    private fun navBarHeight(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                wm.maximumWindowMetrics.windowInsets
                    .getInsets(WindowInsets.Type.navigationBars()).bottom
            } catch (e: Exception) {
                Log.w(TAG, "读取导航栏高度失败：${e.message}")
                0
            }
        } else 0
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun scheduleRetry(target: String, attempt: Int) {
        if (attempt < MAX_RETRY) {
            handler.postDelayed({ searchAndAct(target, attempt + 1) }, 600L)
        } else {
            giveUp(target)
        }
    }

    /**
     * OCR 未找到目标时的处理：先原地重试几次（等微信页面加载完），
     * 再向下滚动几屏把未显示的目标滚出来，最后还未找到才放弃。
     */
    private fun onOcrMiss(target: String, attempt: Int) {
        if (missTarget != target) {
            missTarget = target
            missCount = 0
        }
        missCount++
        when {
            missCount <= PLAIN_RETRY -> scheduleRetry(target, attempt)
            missCount <= PLAIN_RETRY + MAX_SCROLL -> {
                Log.d(TAG, "仍未找到 [$target]，向下滚动找找看（第 ${missCount - PLAIN_RETRY} 次）")
                performScrollDown()
                // 滚动会触发窗口内容变化、自动重新搜索；这里再兜底触发一次，避免无事件时停滞
                handler.postDelayed({ searchAndAct(target, 0) }, 900)
            }
            else -> giveUp(target)
        }
    }

    /** 放弃并清除目标：避免每次微信窗口变化都重新触发、反复播报（停滞） */
    private fun giveUp(target: String) {
        if (GuideManager.pendingTarget == target) {
            Log.w(TAG, "多次未找到 [$target]，放弃。当前窗口文本：${dumpActiveTree()}")
            // 放弃后清零，保证老人重新说同一句话时从头计数，而不是立刻再次放弃
            missTarget = null
            missCount = 0
            GuideManager.abortPlan("这次没找到「$target」，先停一下。请重新说一遍，或叫家人帮忙看看")
        }
    }

    /** 在屏幕中部向上滑动，让列表向下滚一段（把未显示的联系人/入口滚出来） */
    private fun performScrollDown() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val startY = dm.heightPixels * 0.75f
        val endY = dm.heightPixels * 0.30f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 450))
            .build()
        val ok = dispatchGesture(gesture, null, null)
        Log.d(TAG, "向下滚动手势 dispatchGesture=$ok")
    }

    /** find 动作：先在通讯录列表里直接 OCR 找目标，未找到滚动，再未找到降级到「搜索 + 输入」 */
    private fun startFindWatch() {
        val target = GuideManager.pendingFind ?: return
        GuideManager.speak("正在为您查找 $target，请稍等，请勿自行操作")
        OverlayController.showGuideTip("正在帮你查找「$target」，请稍等")
        findWatchStep(target, 0, 0)
    }

    private fun findWatchStep(target: String, scrollCount: Int, plainCount: Int) {
        if (GuideManager.pendingFind != target) return
        if (ocrBusy) {
            handler.postDelayed({ findWatchStep(target, scrollCount, plainCount) }, 400)
            return
        }
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    val result = analyzeBitmap(bmp)
                    // 全屏找目标（只排除顶部状态栏/标题区），联系人可能在列表任意位置；用底部 Tab 校准坐标标定偏移，避免整体偏上
                    val rect = result?.let { r ->
                        findBestRectAny(r, target, bmp.height, 0.06f, 0.86f)?.let { contactRectToScreen(bmp, r, it) }
                    }
                    bmp.recycle()
                    handler.post {
                        ocrBusy = false
                        if (GuideManager.pendingFind != target) return@post
                        if (rect != null) {
                            GuideManager.pendingFind = null
                            Log.d(TAG, "查找命中 [$target] 坐标=$rect")
                            performGuide(rect, target)
                        } else {
                            when {
                                plainCount < PLAIN_RETRY ->
                                    handler.postDelayed({ findWatchStep(target, scrollCount, plainCount + 1) }, 800)
                                scrollCount < MAX_SCROLL -> {
                                    Log.d(TAG, "通讯录未找到 [$target]，向下滚动第 ${scrollCount + 1} 次")
                                    performScrollDown()
                                    handler.postDelayed({ findWatchStep(target, scrollCount + 1, 0) }, 1000)
                                }
                                else -> {
                                    GuideManager.pendingFind = null
                                    GuideManager.fallbackFindToInput(target)
                                    GuideManager.pendingTarget?.let { searchAndAct(it, 0) }
                                }
                            }
                        }
                    }
                }.start()
            },
            onFail = {
                ocrBusy = false
                handler.postDelayed({ findWatchStep(target, scrollCount, plainCount + 1) }, 800)
            }
        )
    }

    /** 引导老人输入文字后，轮询截图 OCR 等结果出来（input 动作） */
    private fun startInputWatch() {
        val target = GuideManager.pendingInput ?: return
        GuideManager.speak("请在搜索框里输入 $target，输好后稍等一下")
        OverlayController.showGuideTip("请在搜索框里输入「$target」，输好后稍等")
        inputWatchStep(target, 0)
    }

    /** 每隔一段时间截一次图，看输入框下方的结果区有没有出现目标；出现就点击该项并继续 */
    private fun inputWatchStep(target: String, count: Int) {
        if (GuideManager.pendingInput != target) return  // 已被取消或完成
        if (count >= INPUT_MAX_WAIT) {
            GuideManager.pendingInput = null
            GuideManager.speak("没看到 $target 的结果，请确认输入好了，或换个说法再试")
            return
        }
        if (ocrBusy) {
            handler.postDelayed({ inputWatchStep(target, count + 1) }, INPUT_INTERVAL_MS)
            return
        }
        ocrBusy = true
        captureScreen(
            onBitmap = { bmp ->
                Thread {
                    val result = analyzeBitmap(bmp)
                    // 只找输入框下方（结果列表区）的目标。要注意两个边界情况：
                    //   ① 搜索框里可能有老人刚打进去的字（顶部）→ 用 0.15 下限排除；
                    //   ② 输入法键盘的「候选词」也会出现同名文字（中下部）→ 用输入法窗口顶部排除。
                    val imeTop = imeTopScreen()
                    val rect = result?.let { r ->
                        // 无法获取输入法窗口时，默认将屏幕下 50% 视为键盘区域（搜索结果位于上半屏）
                        val kbdLine = imeTop ?: (resources.displayMetrics.heightPixels * 0.50f).toInt()
                        findAllRects(r, target, bmp.height, 0.15f, 0.94f)
                            .asSequence()
                            .map { contactRectToScreen(bmp, r, it) }
                            .firstOrNull { it.centerY() < kbdLine - dp(12) }
                    }
                    bmp.recycle()
                    handler.post {
                        ocrBusy = false
                        if (GuideManager.pendingInput != target) return@post
                        if (rect != null) {
                            GuideManager.pendingInput = null
                            Log.d(TAG, "输入结果命中 [$target] 坐标=$rect")
                            performGuide(rect, target)
                        } else {
                            handler.postDelayed({ inputWatchStep(target, count + 1) }, INPUT_INTERVAL_MS)
                        }
                    }
                }.start()
            },
            onFail = {
                ocrBusy = false
                handler.postDelayed({ inputWatchStep(target, count + 1) }, INPUT_INTERVAL_MS)
            }
        )
    }

    /** 判断节点是否真的在屏幕上（有非零尺寸），比 isVisibleToUser 更可靠 */
    private fun isOnScreen(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        return r.width() > 0 && r.height() > 0
    }

    /** 深度优先，按文字/描述精确匹配目标节点 */
    private fun findTarget(node: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val text = node.text?.toString() ?: ""
        val desc = node.contentDescription?.toString() ?: ""
        if ((text == target || desc == target) && isOnScreen(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findTarget(child, target)
            if (found != null) return found
        }
        return null
    }

    /** 模糊匹配（能命中“朋友圈/浏览朋友的动态”这类子串），取在屏幕上且面积最小的节点 */
    private fun findByText(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val list = root.findAccessibilityNodeInfosByText(target) ?: return null
        return list.filter { isOnScreen(it) }
            .minByOrNull { n ->
                val r = Rect(); n.getBoundsInScreen(r); r.width() * r.height()
            }
    }

    private fun typeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "窗口切换"
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "内容变化"
        else -> "其他($type)"
    }

    /** 把控件树里所有带文字/描述的节点打出来（含类型），用于排查“未找到按钮” */
    private fun dumpTree(node: AccessibilityNodeInfo, limit: Int): String {
        val out = mutableListOf<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(node)
        while (stack.isNotEmpty() && out.size < limit) {
            val n = stack.removeLast()
            val cls = n.className?.toString()?.substringAfterLast('.') ?: "?"
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            when {
                !t.isNullOrBlank() -> out.add("$cls:\"$t\"")
                !d.isNullOrBlank() -> out.add("$cls:($d)")
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return out.joinToString(", ")
    }

    /** 把控件树完整结构打出来（类名+子节点数+viewId+文字），用于判断微信到底有没有暴露节点 */
    private fun dumpTreeAll(node: AccessibilityNodeInfo, limit: Int): String {
        val out = mutableListOf<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(node)
        while (stack.isNotEmpty() && out.size < limit) {
            val n = stack.removeLast()
            val cls = n.className?.toString()?.substringAfterLast('.') ?: "?"
            val cc = n.childCount
            val t = n.text?.toString() ?: ""
            val d = n.contentDescription?.toString() ?: ""
            val id = n.viewIdResourceName?.substringAfterLast('/') ?: ""
            out.add("$cls(cc=$cc,id=$id,t=$t,d=$d)")
            for (i in 0 until cc) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return out.joinToString(" ")
    }

    /** 窗口摘要：根节点类名/子节点数 + 文字；微信窗口额外打印完整结构 */
    private fun describeWindow(r: AccessibilityNodeInfo): String {
        val cls = r.className?.toString()?.substringAfterLast('.') ?: "?"
        val head = "root=$cls childCount=${r.childCount}"
        return if (r.packageName?.toString() == "com.tencent.mm") {
            "$head | ${dumpTreeAll(r, 25)}"
        } else {
            "$head 文本=[${dumpTree(r, 12)}]"
        }
    }

    /** 全屏所有窗口的控件树摘要（用于排查“未找到按钮”） */
    private fun dumpActiveTree(): String {
        val parts = mutableListOf<String>()
        try {
            rootInActiveWindow?.let {
                parts.add("活动:${dumpTree(it, 30)}")
                it.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "读活动窗口失败：${e.message}")
        }
        try {
            for (w in windows) {
                val r = w.root ?: continue
                parts.add("窗口${w.type}:${dumpTree(r, 30)}")
                r.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "读所有窗口失败：${e.message}")
        }
        return if (parts.isEmpty()) "(无窗口)" else parts.joinToString(" | ")
    }
}
