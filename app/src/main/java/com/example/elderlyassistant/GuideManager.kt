package com.example.elderlyassistant

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * 引导流程管理器（单例）。
 * 维护一个"步骤计划"队列，逐步引导老人完成操作：
 * 老人输入语句后，由大模型解析为步骤列表；本类按顺序执行每一步，无障碍服务负责定位并绘制箭头。
 */
object GuideManager {

    /** 当前待引导的目标按钮文字，由无障碍服务消费 */
    var pendingTarget: String? = null

    /** 当前"输入"动作要引导老人输入的文字（如联系人名字），由无障碍服务消费 */
    var pendingInput: String? = null

    /** 当前"查找联系人"动作要定位的名字（先在通讯录列表直接找，未找到再降级到搜索+输入） */
    var pendingFind: String? = null

    /** 计划完成后的收尾提示语（如“发消息”进入聊天后提醒老人自行输入发送）；null 用引擎默认完成语 */
    var finishHint: String? = null

    /** 当前计划对应的任务（学习进度用）：唯一 key + 供子女查看的中文名 */
    var currentTaskKey: String = ""
        private set
    var currentTaskName: String = ""
        private set
    /** 本次计划开始时老人所处的脚手架等级（1 全引导 / 2 半引导 / 3 独立） */
    var currentTaskLevel: Int = 1
    /** 本计划中是否出现过"需要画箭头提示"（有则本次不升级，退回 L1） */
    var planHadFallback: Boolean = false

    /** 上一个计划（用于老人说出「我还是不会」时从初始 L1 重新引导） */
    private var lastPlanSteps: List<LlmClient.Step> = emptyList()
    private var lastFinishHint: String? = null
    private var planGen = 0
    private var calibGen = 0

    /** 当前计划代号：用于让延迟回调确认「还是同一个计划」 */
    fun planGeneration(): Int = planGen

    /** 最近一次播报的文本，供「再说一遍」按钮重播 */
    var lastSpoken: String? = null
        private set

    /** TTS 语速（0.5~1.5），默认偏慢 0.9 */
    var speechRate: Float = 0.9f
        private set

    /** 自学习：当前计划来自大模型时的原句与步骤，流程真正跑通后写入 LearnedPaths 并上传云端 */
    private var learnSentence: String? = null
    private var learnSteps: List<LlmClient.Step>? = null

    /** 正在追问某称谓的微信名（如老人输入「给儿子打视频」但实际微信名并非「儿子」） */
    private var pendingRelation: String? = null

    /** 追问前的原始语句，回答称谓后重新解析 */
    private var pendingRelationSentence: String? = null

    private var tts: TextToSpeech? = null
    /** 顶部提示框的代数：说话时递增，读完 1 秒后隐藏时校验，避免旧回调隐藏新提示 */
    private var tipGen = 0

    /** 中文语音包是否就绪：null=尚未初始化完成，true=可用，false=缺失或引擎不支持 */
    var chineseReady: Boolean? = null
        private set

    private val plan = mutableListOf<LlmClient.Step>()
    private var planIndex = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private var calibrationStart: (() -> Unit)? = null

    fun initTts(context: Context) {
        if (tts != null) return
        speechRate = context.getSharedPreferences("tts_pref", Context.MODE_PRIVATE)
            .getFloat("rate", 0.9f)
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                // setLanguage 返回值 <0 表示中文语音包缺失或不支持（不能当静默成功）
                val result = tts?.setLanguage(Locale.CHINESE) ?: TextToSpeech.LANG_NOT_SUPPORTED
                chineseReady = result >= 0
                tts?.setSpeechRate(speechRate)
                if (result < 0) {
                    Log.w("ElderlyAssistant", "中文语音不可用 setLanguage=$result")
                }
            } else {
                chineseReady = false
                Log.w("ElderlyAssistant", "TTS 初始化失败 status=$status")
            }
        }
        // 播报结束后再保留 1 秒顶部提示，然后隐藏，避免遮挡按键
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                val gen = utteranceId?.substringAfterLast('-')?.toIntOrNull() ?: return
                if (gen == tipGen) {
                    mainHandler.postDelayed({ if (gen == tipGen) OverlayController.hideGuideTip() }, 1000L)
                }
            }
            override fun onError(utteranceId: String?) { onDone(utteranceId) }
        })
    }

    /** 调整播报语速（老人听不清或认为语速过慢时可调整） */
    fun setSpeechRate(context: Context, rate: Float) {
        speechRate = rate.coerceIn(0.5f, 1.5f)
        context.getSharedPreferences("tts_pref", Context.MODE_PRIVATE).edit().putFloat("rate", speechRate).apply()
        initTts(context)
        tts?.setSpeechRate(speechRate)
    }

    fun speak(text: String) {
        if (text.isNotBlank()) lastSpoken = text
        tipGen++
        val gen = tipGen
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "guide-$gen")
        // 兜底：TTS 不可用 / 没有回调时，按字数估算朗读时长，播报结束后保留 1 秒再隐藏顶部提示
        mainHandler.postDelayed({ if (gen == tipGen) OverlayController.hideGuideTip() },
            1500L + text.length * 280L)
    }

    /** 「再说一遍」：重播最近一句播报 */
    fun repeatLast() {
        lastSpoken?.let { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "repeat") }
    }

    /** 开始一个计划（单步或多步），按顺序执行 steps。fromLlm=true 表示步骤来自大模型，跑通后自学习回写知识库 */
    fun startPlan(
        context: Context,
        steps: List<LlmClient.Step>,
        finishHint: String? = null,
        fromLlm: Boolean = false,
        sentence: String? = null,
        taskKey: String = "",
        taskName: String = "",
        announce: Boolean = true
    ) {
        initTts(context)
        this.finishHint = finishHint
        val key = taskKey.ifBlank { "s:" + (sentence ?: "").replace(" ", "").trim().hashCode() }
        currentTaskKey = key
        currentTaskName = taskName.ifBlank { sentence?.take(12) ?: "操作" }
        currentTaskLevel = LearningProgress.levelFor(context, key)
        planHadFallback = false
        // 只有「来自大模型」的计划才参与自学习；本地命中/预设引导不重复记录
        if (fromLlm && sentence != null && steps.isNotEmpty()) {
            learnSentence = sentence
            learnSteps = steps
        } else {
            learnSentence = null
            learnSteps = null
        }
        val normalized = normalizeSteps(steps)
        plan.clear()
        plan.addAll(normalized.filter { it.target.isNotBlank() })
        planIndex = 0
        lastPlanSteps = plan.toList()
        lastFinishHint = finishHint
        val gen = ++planGen
        // 新任务开始：取消上一步“等老人点击”的状态，避免旧状态把新计划提前推进
        MyAccessibilityService.instance?.cancelWaiting()
        // 打开引导时在右侧显示「退出本次引导」按钮，老人操作受阻或不想继续时可一键退出
        OverlayController.showExitButton("✕ 退出本次引导") { exitCurrent(context) }
        // 关闭聊天对话框：否则截图 OCR 会误识别到对话框里的文字（如历史消息里的「发现」）
        OverlayController.hideChatPanel()
        // 对话里只写一条简化进度，后续每一步的语音播报不再进聊天
        ChatLog.addAssistant(briefFor(plan))
        launchWechat(context)
        if (currentTaskLevel == 2) {
            // L1→L2：提示老人本次仅语音提示、无箭头
            speak("这次只有语音，没有箭头，您听我说着点")
            mainHandler.postDelayed({ if (gen == planGen) nextStep(announce = true) }, 3000)
        } else {
            nextStep(announce = announce)
        }
    }

    /** 退出当前引导/校准，回到 App 主界面（悬浮窗「退出」按钮调用） */
    fun exitCurrent(context: Context) {
        plan.clear()
        planIndex = 0
        pendingTarget = null
        pendingInput = null
        pendingFind = null
        finishHint = null
        pendingRelation = null
        pendingRelationSentence = null
        calibrationStart = null
        calibGen++
        planGen++
        MyAccessibilityService.instance?.cancelWaiting()
        OverlayController.hideArrow()
        OverlayController.hideConfirmButton()
        OverlayController.hideTapCapturer()
        OverlayController.hideChatPanel()
        OverlayController.hideExitButton()
        OverlayController.hideGuideTip()
        // 校准开始时隐藏了悬浮球，退出后恢复显示
        OverlayController.showBall(context)
        speak("已退出，回到主页面")
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        context.startActivity(i)
    }

    /**
     * 把计划里的 find（遍历通讯录列表找人）统一改成「搜索 + 输入」，
     * 保证任何来源的步骤（旧的云端学习库、大模型）都不会再滚动屏幕遍历联系人。
     */
    private fun normalizeSteps(steps: List<LlmClient.Step>): List<LlmClient.Step> {
        val out = mutableListOf<LlmClient.Step>()
        for (st in steps) {
            if (st.action == "find") {
                val prevIsSearch = out.lastOrNull()?.let { it.action == "click" && it.target.contains("搜索") } == true
                if (!prevIsSearch) out.add(LlmClient.Step("click", "搜索"))
                out.add(LlmClient.Step("input", st.target))
            } else {
                out.add(st)
            }
        }
        return out
    }

    /** 单步引导（预设按钮用） */
    fun startGuide(context: Context, target: String) {
        startPlan(context, listOf(LlmClient.Step("click", target)))
    }

    /**
     * 老人输入语句后，由大模型解析意图，并按步骤引导。
     * 未配置大模型 Key 时，先用本地关键词兜底。
     */
    fun startGuideBySentence(context: Context, sentence: String, onError: (String) -> Unit) {
        initTts(context)
        OverlayController.hideGuideTip()

        // -1. 老人升级到半引导/放手后仍说「我还是不会/看不懂」：重置至初始 L1 并重新引导
        val resetWords = listOf("不会", "不懂", "看不懂", "不知道", "教教我", "学不会", "弄不好", "怎么弄")
        val isNewTask = WechatPaths.resolveFeature(sentence) != null || WechatPaths.resolveCall(sentence) != null
        if (!isNewTask && currentTaskKey.isNotBlank() && currentTaskLevel > 1 && sentence.trim().length <= 12 &&
            resetWords.any { sentence.contains(it) }
        ) {
            LearningProgress.resetToStart(context, currentTaskKey, currentTaskName)
            currentTaskLevel = 1
            speak("没关系，我们从最简单的开始，我再教您一遍")
            val steps = lastPlanSteps
            if (steps.isNotEmpty()) {
                // announce=false：不再播「正在帮你找 X」，否则会把上面那句安慰话覆盖
                startPlan(context, steps, lastFinishHint, taskKey = currentTaskKey, taskName = currentTaskName, announce = false)
            }
            return
        }

        // 0. 如果正在追问某个称谓的微信名，把本次输入当作回答
        val relation = pendingRelation
        if (relation != null) {
            pendingRelation = null
            val orig = pendingRelationSentence
            pendingRelationSentence = null
            val name = sentence.trim()
            if (name.isEmpty() || orig == null) return

            RelationMap.save(context, relation, name)
            Backend.pushRelation(relation, name)   // 反向同步到云端，子女端能看到、重启不丢
            speak("好的，我记住了，${relation}叫$name")
            OverlayController.showMessage("已记住：$relation → $name")
            // 用真实微信名重新解析原始语句
            val retry = WechatPaths.resolveCall(orig)
            if (retry != null && retry.askRelation == null) {
                startPlan(context, retry.steps, retry.finishHint,
                    taskKey = retry.taskKey, taskName = retry.taskName)
            } else {
                continueParse(context, orig, onError)
            }
            return
        }

        continueParse(context, sentence, onError)
    }

    private fun continueParse(context: Context, sentence: String, onError: (String) -> Unit) {
        speak("好的")

        // 0. 先将语句中的称谓（儿子/女朋友/老伴等）替换为子女配置的真实微信名。
        //    否则「给女朋友发消息」会直接以「女朋友」在通讯录中查找，未找到时可能匹配到其他联系人。
        val s = substituteRelations(context, sentence)

        // 1. 先查本地微信操作流程知识库（快、免费、准）
        val feature = WechatPaths.resolveFeature(s)
        if (feature != null) {
            val steps = applyFindOnly(feature.path.map { LlmClient.Step("click", it) }, sentence)
            startPlan(context, steps, findOnlyHint(sentence),
                taskKey = "feature:" + feature.path.joinToString(">"),
                taskName = feature.keys.first())
            return
        }

        // 1.5 本地识别“给某人打视频/语音电话/发消息/聊天”（提得出名字就用本地）
        val call = WechatPaths.resolveCall(s)
        if (call != null) {
            // 名字是关系称谓（儿子/老伴等）：首次需询问并记录真实微信名
            val relation = call.askRelation
            if (relation != null) {
                val mapped = RelationMap.get(context, relation)
                if (mapped != null) {
                    // 已经知道这个称谓对应谁：用真实名字替换后重新解析
                    val retry = WechatPaths.resolveCall(s.replace(relation, mapped))
                    if (retry != null) {
                        startPlan(context, applyFindOnly(retry.steps, sentence),
                            retry.finishHint ?: findOnlyHint(sentence),
                            taskKey = retry.taskKey, taskName = retry.taskName)
                    } else {
                        continueLlm(context, s, onError)
                    }
                } else {
                    // 本地尚无映射时，先向云端拉取一次（可获取子女刚在网页端保存的配置），云端无记录时再追问
                    ensureRelation(context, relation, sentence, onError) {
                        pendingRelation = relation
                        pendingRelationSentence = sentence
                        val q = "请问您${relation}的微信名是？"
                        speak(q)
                        OverlayController.showMessage(q)
                    }
                }
                return
            }
            startPlan(context, applyFindOnly(call.steps, sentence),
                call.finishHint ?: findOnlyHint(sentence),
                taskKey = call.taskKey, taskName = call.taskName)
            return
        }

        // 2. 本地自学习库命中（老人此前说过同样的话且流程已跑通）：直接复用，无需联网
        // 学习库存的可能是替换称谓后的句子（如「给小美发消息」），所以两个都试
        val learned = LearnedPaths.resolve(context, s) ?: LearnedPaths.resolve(context, sentence)
        if (learned != null) {
            startPlan(context, applyFindOnly(learned, sentence), findOnlyHint(sentence),
                sentence = sentence, taskName = sentence.take(12))
            return
        }

        continueLlm(context, s, onError)
    }

    /**
     * 把一句话里的称谓替换成子女配的微信名（长称谓优先，避免部分替换）。
     * 例：关系表里有 女朋友→小美，「给女朋友发消息」→「给小美发消息」。
     */
    private fun substituteRelations(context: Context, sentence: String): String {
        val map = RelationMap.all(context)
        if (map.isEmpty()) return sentence
        var s = sentence
        for ((alias, name) in map.entries.sortedByDescending { it.key.length }) {
            if (alias.length >= 2 && s.contains(alias)) s = s.replace(alias, name)
        }
        return s
    }

    /** 「帮我找到提现」「提现在哪」这类仅需了解位置的说法 */
    private val FIND_ONLY_WORDS = listOf("找到", "在哪", "哪里", "找一下", "看看", "看一下", "给我看", "指一下", "在哪儿")

    private fun isFindOnly(sentence: String): Boolean = FIND_ONLY_WORDS.any { sentence.contains(it) }

    /**
     * 「帮我找到提现」这类只是查看在哪的说法。
     * 现在全流程都是只引导（App 不代替点击），步骤本身不用改，
     * 只靠 findOnlyHint 在最后播一句「找到啦，就是这里」。
     */
    private fun applyFindOnly(steps: List<LlmClient.Step>, sentence: String): List<LlmClient.Step> = steps

    private fun findOnlyHint(sentence: String): String? =
        if (isFindOnly(sentence)) "找到啦，就是这里，您自己点一下" else null

    /**
     * 本地没有某称谓映射时，先向云端拉取一次最新关系映射（覆盖「子女刚在网页端保存、App 还没重启」的场景），
     * 拉取成功则继续原计划；云端无记录时再执行 onMiss 追问。
     */
    private fun ensureRelation(
        context: Context,
        relation: String,
        sentence: String,
        onError: (String) -> Unit,
        onMiss: () -> Unit
    ) {
        if (!Backend.isBound) { onMiss(); return }
        Backend.syncRelations { _ ->
            val mapped = RelationMap.get(context, relation)
            if (mapped != null) {
                val retry = WechatPaths.resolveCall(sentence.replace(relation, mapped))
                if (retry != null) {
                    startPlan(context, retry.steps, retry.finishHint,
                        taskKey = retry.taskKey, taskName = retry.taskName)
                } else {
                    continueLlm(context, sentence, onError)
                }
            } else {
                onMiss()
            }
        }
    }

    /** 本地不认识，再问大模型（例如“找张三”“给妈妈发红包”这类要具体对象的说法） */
    private fun continueLlm(context: Context, sentence: String, onError: (String) -> Unit) {
        if (LlmClient.configured) {
            LlmClient.parseIntent(
                sentence,
                onResult = { steps ->
                    val valid = steps.filter { (it.action == "click" || it.action == "input") && it.target.isNotBlank() }
                    if (valid.isEmpty()) {
                        speak("我还不太明白你的意思")
                        onError("没有解析出可执行步骤")
                    } else {
                        startPlan(context, applyFindOnly(valid, sentence),
                            findOnlyHint(sentence), fromLlm = true, sentence = sentence)
                    }
                },
                onError = { err ->
                    Log.w("ElderlyAssistant", "大模型解析失败：$err")
                    speak("解析出错了，请检查网络后重试")
                    onError(err)
                }
            )
        } else {
            speak("我还不太明白，请换个说法试试")
            onError("本地知识库未命中且未配置大模型")
        }
    }

    /** 是否还有下一步（供服务端判断播报完成或继续） */
    fun hasNext(): Boolean = planIndex < plan.size

    /** 计划真正执行完成时调用（无障碍服务点完最后一步）：若来自大模型，把「原句→步骤」写入本地学习库并上传云端 */
    fun notifyPlanDone(context: Context) {
        val s = learnSentence
        val steps = learnSteps
        learnSentence = null
        learnSteps = null
        if (s != null && steps != null && steps.isNotEmpty()) {
            LearnedPaths.save(context, s, steps)
            Backend.pushLearnedPath(s, steps)
        }
    }

    /** 中断整个引导：清空计划与所有待办目标，播报提示提示老人重新提问（老人误触导致页面错乱时的兜底处理） */
    fun abortPlan(message: String) {
        OverlayController.hideExitButton()
        OverlayController.hideGuideTip()
        planGen++
        plan.clear()
        planIndex = 0
        pendingTarget = null
        pendingInput = null
        pendingFind = null
        finishHint = null
        pendingRelation = null
        pendingRelationSentence = null
        learnSentence = null
        learnSteps = null
        speak(message)
    }

    /** 推进到下一步；返回 true 表示还有下一步，false 表示全部完成 */
    fun advance(): Boolean {
        nextStep(announce = false)
        return pendingTarget != null || pendingInput != null || pendingFind != null
    }

    /** find 步骤在通讯录列表里未找到时降级：把当前步骤替换成「搜索 → 输入」，由老人自行搜索 */
    fun fallbackFindToInput(name: String) {
        speak("通讯录里没找到 $name，我来打开搜索，请稍等")
        plan.add(planIndex, LlmClient.Step("input", name))
        plan.add(planIndex, LlmClient.Step("click", "搜索"))
        nextStep(announce = false)
    }

    /** 设置下一个目标；announce=true 时先播报"正在帮你找" */
    private fun nextStep(announce: Boolean) {
        pendingTarget = null
        pendingInput = null
        pendingFind = null
        if (planIndex >= plan.size) return
        val step = plan[planIndex++]
        when (step.action) {
            "click" -> {
                pendingTarget = step.target
                if (announce) {
                    speak("正在帮你找 ${spokenName(step.target)}")
                    OverlayController.showGuideTip("正在帮你找「${spokenName(step.target)}」")
                }
            }
            "input" -> {
                pendingInput = step.target
                if (announce) {
                    speak("请在搜索框里输入 ${step.target}，输好后稍等一下")
                    OverlayController.showGuideTip("请在搜索框里输入「${step.target}」，输好后稍等")
                }
            }
            "find" -> {
                pendingFind = step.target
                if (announce) {
                    speak("正在为你查找 ${step.target}，请稍等，请勿自行操作")
                    OverlayController.showGuideTip("正在帮你查找「${step.target}」，请稍等")
                }
            }
            else -> nextStep(announce)   // 暂不支持的动作，跳过
        }
    }

    /** 对话里只显示一条简化进度（如「正在帮你找 朋友圈」），不把每一步播报都写入聊天记录 */
    private fun briefFor(steps: List<LlmClient.Step>): String {
        val target = steps.lastOrNull { it.action == "click" }?.target
            ?: steps.lastOrNull()?.target
            ?: return "好的，我来帮你"
        return "正在帮你找 $target"
    }

    /**
     * 校准底部按钮：跳转至微信，由老人依次点击「微信/通讯录/发现/我」，
     * 记录真实坐标，之后引导都用这些坐标，不再依赖屏幕比例估算。
     */
    fun startCalibration(context: Context, onDone: () -> Unit) {
        initTts(context)
        pendingTarget = null          // 校准期间暂停任何正在进行的引导
        pendingInput = null
        pendingFind = null
        plan.clear()
        planIndex = 0
        planGen++
        val gen = ++calibGen
        OverlayController.hideBall()
        // 校准时也在右侧显示退出按钮（如付款后页面异常时可立即退出）
        OverlayController.showExitButton("✕ 退出本次校准") { exitCurrent(context) }
        speak("开始校准，正在打开微信，请稍等")
        launchWechat(context)

        // 先返回微信主界面（微信可能停留在上次的子页面，底部无 Tab 会导致误点），再开始校准第一项
        var started = false
        val begin = {
            if (gen == calibGen && !started) {
                started = true
                calibrationStart = null
                captureTab(context, 0, onDone, gen)
            }
        }
        // 统一走 settle：先等微信冷启动并回到主界面，再开始第一步。
        // 此前 onWechatForeground 直接 begin、800ms 又 ensureHome，两条路并发，
        // 冷启动未完成时 ensureHome 连续触发返回键，导致微信或本应用退出。
        var settling = false
        val settle = {
            if (gen == calibGen && !settling && !started) {
                settling = true
                val svc = MyAccessibilityService.instance
                if (svc != null) svc.ensureHome(begin) else begin()
            }
        }
        calibrationStart = settle   // onWechatForeground 兜底

        // 等微信冷启动一会儿再 settle（冷启动比热启动慢，800ms 太短）
        mainHandler.postDelayed(settle, 2500)

        // 超时兜底（15 秒内未 settle 成功则直接开始，避免流程停滞）
        mainHandler.postDelayed({
            if (gen == calibGen && calibrationStart != null) {
                calibrationStart = null
                begin()
            }
        }, 15000)
    }

    /** 无障碍服务检测到微信窗口切换（到前台）时调用，触发校准第一步 */
    fun onWechatForeground() {
        val f = calibrationStart ?: return
        calibrationStart = null
        mainHandler.post(f)
    }

    /** 校准项：底部四个入口 + 通讯录顶部搜索框 + 右上角加号（加号是纯图标，必须校准坐标） */
    // 搜索与加号位于微信首页顶部：完成「微信」校准后随即校准，无需切换通讯录页
    private val calibItems = listOf(
        "微信" to "请点击底部第一个按钮「微信」",
        "搜索" to "请点击屏幕最上方的「搜索」框",
        "加号" to "请点击屏幕右上角的「加号」",
        "通讯录" to "请点击底部第二个按钮「通讯录」",
        "发现" to "请点击底部第三个按钮「发现」",
        "我" to "请点击底部第四个按钮「我」",
        "相机" to "请先打开朋友圈页面，相机在屏幕右上角",
        // 聊天页右上角「···」是纯图标，OCR 无法识别，必须校准；
        // 通话与红包流程均从此进入，可对任意好友复现。
        "聊天更多" to "请先打开和任意好友的聊天界面",
        // 聊天输入框旁的「+」，用于展开红包/转账菜单
        "聊天加号" to "请先打开和任意好友的聊天界面",
        // 「聊天信息」页里的好友头像：头像为图片且因好友而异，无法使用模板匹配，仅记录坐标
        "聊天头像" to "请先打开和任意好友的聊天界面，点右上角三个点进入聊天信息",
    )

    /** 校准项里需要截图裁剪像素模板的图标（纯图标 OCR 无法识别） */
    private val iconItems = setOf("相机", "聊天更多", "聊天加号")

    /** 只需记坐标、不需要模板的项（图标/头像位置固定，但每个好友头像内容不同） */
    private val navItems = setOf("聊天头像")

    /** 播报名称映射（校准项/步骤目标 → 老人易理解的名称） */
    fun spokenName(target: String): String = when (target) {
        "聊天更多" -> "右上角的三个点"
        "聊天加号" -> "聊天框右边的加号"
        "聊天头像" -> "好友头像"
        else -> target.split('|').first()
    }

    private fun captureTab(context: Context, index: Int, onDone: () -> Unit, gen: Int) {
        if (gen != calibGen) return
        if (index >= calibItems.size) {
            OverlayController.hideExitButton()
            OverlayController.hideGuideTip()
            OverlayController.showBall(context)
            speak("校准完成啦")
            onDone()
            return
        }
        val (name, guide) = calibItems[index]
        // 图标项需在同一句中完整说明（speak 使用 QUEUE_FLUSH，连续播报会覆盖前一句）：
        // 先说明校准项，再引导老人进入对应页面并点击「我到了」
        val line = if (name in iconItems || name in navItems) "下一步要校准${spokenName(name)}。$guide，到达后请点击上方的红色按钮「我到了」" else guide
        speak(line)
        OverlayController.showGuideTip(line)
        var first: Point? = null
        fun capture(again: Boolean) {
            OverlayController.showTapCapturer { x, y ->
                if (gen != calibGen) return@showTapCapturer
                val p = first
                if (p == null) {
                    first = Point(x, y)
                    speak("请再次点击${spokenName(name)}")
                    OverlayController.showGuideTip("请再次点击「${spokenName(name)}」")
                    mainHandler.postDelayed({ if (gen == calibGen) capture(true) }, 300)
                } else {
                    // 同一按钮点击两次取平均值，以减小手抖误差
                    val cx = (p.x + x) / 2
                    val cy = (p.y + y) / 2
                    Calibration.saveTab(context, name, cx, cy)
                    speak("已记录")
                    val advance = { captureTab(context, index + 1, onDone, gen) }
                    if (gen != calibGen) return@showTapCapturer
                    if (name in iconItems) {
                        // 图标项：同时截图裁剪像素模板，后续使用模板匹配定位（对位置微调更稳定）
                        val svc = MyAccessibilityService.instance
                        if (svc != null) {
                            svc.captureIconTemplate(name, cx, cy) {
                                mainHandler.postDelayed(advance, 800)
                            }
                        } else {
                            mainHandler.postDelayed(advance, 800)
                        }
                    } else {
                        mainHandler.postDelayed(advance, 800)
                    }
                }
            }
        }
        if (name in iconItems || name in navItems) {
            // 需要先导航到别的页面（朋友圈/聊天页/聊天信息页）的项：
            // 全屏拾取层会遮挡操作，因此由老人先进入目标页面，再点击「我到了」开始拾取坐标。
            OverlayController.showConfirmButton("我到了，开始点") {
                // 点击「我到了」后再次提示校准目标
                speak("请点击${spokenName(name)}")
                OverlayController.showGuideTip("请点击「${spokenName(name)}」")
                capture(false)
            }
        } else {
            capture(false)
        }
    }

    /** 重新打开微信（供无障碍服务兜底：回主界面失败时将微信切换至前台） */
    fun openWechat(context: Context) = launchWechat(context)

    /** 打开微信 */
    private fun launchWechat(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage("com.tencent.mm")
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            Log.w("ElderlyAssistant", "未找到微信包名 com.tencent.mm")
            speak("没有找到微信，请先安装微信")
        }
    }

    // 本地关键词 → 完整路径 的匹配已统一移到 WechatPaths（单一知识库），
    // 这里不再维护硬编码兜底；startGuideBySentence 直接调用 WechatPaths.resolve。
}
