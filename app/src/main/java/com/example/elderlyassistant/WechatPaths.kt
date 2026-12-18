package com.example.elderlyassistant

/**
 * 微信基本操作流程「知识库」（单一数据源）。
 *
 * 每个功能 = 若干触发关键词 + 从主界面开始的完整点击路径（每一步都是屏幕上可用 OCR 识别的文字）。
 * GuideManager 的本地兜底和 LlmClient 的大模型提示词都从这里生成，保证两边路径一致、一处修改全局生效。
 *
 * 路径已按 2024+ 微信（8.0）界面核对，参考公开资料：
 *  - 微信官方帮助中心 cs.help.wechat.com（通话 / 收付款 / 位置）
 *  - 百度经验、知乎教程、《中老年人轻松玩转智能手机》等（钱包/零钱/银行卡/服务页）
 *  - 今日头条等整理的微信功能入口大全（发现页 / 我页功能列表）
 *
 * 版本差异注意：
 *  - 「摇一摇」已于 2024 年下线，现为「听一听」
 *  - 发现页「附近的人」部分版本已并入「附近」
 *  - 「卡包」新版部分叫「小店与卡包」，用「卡包」作点击目标可同时命中两者
 *
 * 说明：发朋友圈的相机、通话图标这类“纯图标入口”没有文字，OCR 识别不到，已改用「截图校准
 * 模板 + 像素模板匹配」定位（MyAccessibilityService.ICON_TARGETS / IconMatcher），路径里出现
 * 「相机」这类图标名时靠模板匹配兜底；其余无文字入口（如聊天输入框旁的「+」）仍交给大模型 + 联系人场景处理。
 */
object WechatPaths {

    /** 一个功能的完整路径 */
    data class Feature(
        val keys: List<String>,   // 触发关键词（按优先级排列）
        val path: List<String>    // 点击路径（从主界面开始）
    )

    /** 底部四个入口（点击该项们前会先自动回到主界面） */
    val TABS = listOf("微信", "通讯录", "发现", "我")

    /**
     * 全部功能路径，按“最具体 → 最宽泛”排序；匹配时命中第一个包含关键词的功能。
     * 深路径（如钱包/零钱/账单/充值）必须排在宽泛词（如“服务”）此前，否则会被抢先命中。
     */
    val FEATURES: List<Feature> = listOf(
        // —— 我 → 服务 → 钱包 分支 ——
        // 「零钱通」「零钱提现」都含“零钱”，必须排在「零钱」此前，否则会被抢先命中
        Feature(listOf("零钱通"), listOf("我", "服务", "钱包", "零钱通")),
        Feature(listOf("提现", "零钱提现", "转到银行卡", "零钱转银行卡"), listOf("我", "服务", "钱包", "零钱", "提现")),
        Feature(listOf("零钱"), listOf("我", "服务", "钱包", "零钱")),
        Feature(listOf("亲属卡", "亲情卡"), listOf("我", "服务", "钱包", "亲属卡")),
        Feature(listOf("钱包"), listOf("我", "服务", "钱包")),
        Feature(listOf("账单", "交易记录", "支付记录"), listOf("我", "服务", "钱包", "账单")),
        Feature(listOf("收付款", "付款码", "收款码", "付款", "收款"), listOf("我", "服务", "收付款")),
        Feature(listOf("群收款", "AA收款", "AA制收款", "收大家的钱"), listOf("我", "服务", "收付款", "群收款")),
        Feature(listOf("银行卡"), listOf("我", "服务", "钱包", "银行卡")),

        // —— 我 → 服务 里的生活服务 ——
        Feature(listOf("手机充值", "话费", "充话费", "充值", "充流量"), listOf("我", "服务", "手机充值")),
        Feature(listOf("生活缴费", "缴费", "电费", "水费", "燃气费"), listOf("我", "服务", "生活缴费")),
        Feature(listOf("保险服务", "保险", "保单"), listOf("我", "服务", "保险服务")),
        Feature(listOf("医疗健康", "健康", "挂号"), listOf("我", "服务", "医疗健康")),
        Feature(listOf("信用卡还款", "还款", "信用卡"), listOf("我", "服务", "信用卡还款")),
        Feature(listOf("出行服务", "出行", "打车", "公交"), listOf("我", "服务", "出行服务")),
        Feature(listOf("理财通", "理财", "基金"), listOf("我", "服务", "理财通")),
        Feature(listOf("公益", "捐款", "捐赠", "腾讯公益"), listOf("我", "服务", "腾讯公益")),
        Feature(listOf("服务"), listOf("我", "服务")),

        // —— 发现 页 ——
        // 发朋友圈：相机是右上角纯图标，靠模板匹配定位（ICON_TARGETS 含「相机」）；须排在「朋友圈」前
        Feature(listOf("发朋友圈", "发个朋友圈", "写朋友圈", "发表朋友圈"), listOf("发现", "朋友圈", "相机")),
        Feature(listOf("朋友圈"), listOf("发现", "朋友圈")),
        Feature(listOf("视频号"), listOf("发现", "视频号")),
        Feature(listOf("直播"), listOf("发现", "直播")),
        Feature(listOf("扫一扫", "扫码", "扫二维码"), listOf("发现", "扫一扫")),
        Feature(listOf("听一听", "听歌"), listOf("发现", "听一听")),
        Feature(listOf("看一看"), listOf("发现", "看一看")),
        Feature(listOf("搜一搜"), listOf("发现", "搜一搜")),
        Feature(listOf("附近的人", "附近"), listOf("发现", "附近")),
        Feature(listOf("游戏"), listOf("发现", "游戏")),
        Feature(listOf("小程序"), listOf("发现", "小程序")),

        // —— 我 页其它入口 ——
        Feature(listOf("收藏"), listOf("我", "收藏")),
        Feature(listOf("小店与卡包", "卡包", "小店"), listOf("我", "小店与卡包")),
        Feature(listOf("表情", "表情包"), listOf("我", "表情")),
        // 相册 = 自己发的朋友圈（我页里的“朋友圈”入口）
        Feature(listOf("相册"), listOf("我", "朋友圈")),

        // —— 我 → 设置 子项（关怀模式对老人尤其有用）——
        // 新版微信（8.0.6x+）把 关怀模式/未成年人模式/声音清晰度增强/系统权限/表情/设备 收进了「设置 → 更多」；
        // 字体大小、深色模式等在「设置 → 界面与显示」（旧版叫「通用」），用 A|B 表示两个候选名，命中哪个点哪个。
        Feature(listOf("关怀模式", "老人模式", "大字模式", "适老化"), listOf("我", "设置", "更多", "关怀模式")),
        Feature(listOf("未成年人模式", "青少年模式", "儿童模式"), listOf("我", "设置", "更多", "未成年人模式")),
        Feature(listOf("声音清晰", "听不清", "语音增强"), listOf("我", "设置", "更多", "声音清晰度增强")),
        Feature(listOf("系统权限", "权限管理"), listOf("我", "设置", "更多", "系统权限")),
        Feature(listOf("设备管理", "登录设备", "设备"), listOf("我", "设置", "更多", "设备")),
        Feature(listOf("表情管理", "管理表情", "表情设置"), listOf("我", "设置", "更多", "表情")),
        Feature(listOf("账号安全", "账号与安全"), listOf("我", "设置", "账号安全")),
        Feature(listOf("字体大小", "字体", "字太小", "字太大", "调大字体"), listOf("我", "设置", "界面与显示", "字体大小")),
        Feature(listOf("深色模式", "夜间模式", "深色"), listOf("我", "设置", "界面与显示", "深色模式")),
        Feature(listOf("帮助与反馈", "帮助", "反馈", "客服"), listOf("我", "设置", "帮助与反馈")),
        Feature(listOf("切换账号", "切换帐号", "换账号"), listOf("我", "设置", "切换账号")),
        Feature(listOf("界面与显示", "显示与字体"), listOf("我", "设置", "界面与显示")),
        Feature(listOf("设置"), listOf("我", "设置")),

        // —— 通讯录 子项 ——
        Feature(listOf("新的朋友", "新朋友", "好友申请"), listOf("通讯录", "新的朋友")),
        Feature(listOf("群聊"), listOf("通讯录", "群聊")),
        Feature(listOf("标签"), listOf("通讯录", "标签")),
        Feature(listOf("公众号"), listOf("通讯录", "公众号")),
        Feature(listOf("通讯录", "联系人", "好友"), listOf("通讯录")),

        // —— 底部四个入口 ——
        Feature(listOf("发现"), listOf("发现")),
        // 「微信」tab 只匹配明确的“打开/回到微信”等说法，不放裸「微信」——否则“给妈妈发微信”会被误判成“点微信”
        Feature(listOf("打开微信", "回到微信", "进微信", "微信首页", "微信主界面"), listOf("微信")),
        // 「我」只在明确指向入口时命中，避免「帮我打开xxx」里的“我”被误判
        Feature(listOf("打开我", "进入我", "我的", "个人"), listOf("我")),
    )

    /** 按关键词解析一句话 → 命中的功能（含路径 + 名字）；知识库里没有返回 null */
    fun resolveFeature(sentence: String): Feature? {
        for (f in FEATURES) {
            if (f.keys.any { sentence.contains(it) }) return f
        }
        return null
    }

    /** 按关键词解析一句话 → 完整点击路径；知识库里没有返回 null */
    fun resolve(sentence: String): List<String>? = resolveFeature(sentence)?.path

    /** 联系人场景的解析结果：操作步骤 + 全程走完后的收尾提示（可空）+ 需要追问的关系称谓（可空） */
    data class ContactPlan(
        val steps: List<LlmClient.Step>,
        val finishHint: String? = null,
        val askRelation: String? = null,
        val taskKey: String = "",
        val taskName: String = ""
    )

    /** 关系称谓：微信备注名通常不直接叫这个，第一次需要问出真实微信名并记住 */
    val RELATIONS = setOf(
        "儿子", "女儿", "闺女", "姑娘", "孙子", "孙女", "外孙", "外孙女",
        "女婿", "儿媳", "老伴", "老婆", "老公", "丈夫", "妻子", "爱人",
        "对象", "女朋友", "男朋友", "媳妇", "老太婆", "老头子",
        "爷爷", "奶奶", "外公", "外婆", "妈妈", "爸爸", "母亲", "父亲",
        "哥哥", "姐姐", "弟弟", "妹妹", "舅舅", "姑姑", "叔叔", "阿姨",
        "侄子", "侄女", "朋友", "同事",
    )

    /**
     * 识别需要联系人的说法，返回操作步骤（含 input 步骤）与收尾提示。
     * 覆盖：给X打视频/语音电话、给X发消息/发微信/留言、和X聊天/看X聊天记录。
     * 联系人名字靠简单规则从句子里提取，无法确定（提不出名字/是代词）就返回 null 交给大模型。
     * 放在 resolve() 之后调用：resolve 命中不了才会走到这里。
     */
    fun resolveCall(sentence: String): ContactPlan? {
        val s = sentence.trim()

        // 判断顺序：显式的“发消息/发语音”（消息）→ 视频/语音通话（通话优先于“聊天”，
        // 否则「给X发视频聊天」会被当成普通的“聊天”）；再判红包/转账。
        val message = listOf("发消息", "发微信", "发短信", "留言", "发语音", "发条", "发一条")
        val chat = listOf("聊天记录", "聊天", "聊一聊", "聊")
        val video = listOf("视频通话", "视频电话", "打视频", "视频")
        val voice = listOf("语音通话", "语音电话", "打电话", "电话", "语音")
        val isMessage = message.any { s.contains(it) }
        val isVideo = !isMessage && video.any { s.contains(it) }
        val isVoice = !isMessage && !isVideo && voice.any { s.contains(it) }
        val isChat = !isMessage && !isVideo && !isVoice && chat.any { s.contains(it) }
        val redpacket = listOf("红包", "压岁钱", "包个红包")
        val transfer = listOf("转账", "转钱", "汇款", "打钱")
        val isRedPacket = !isMessage && !isChat && !isVideo && !isVoice && redpacket.any { s.contains(it) }
        val isTransfer = !isMessage && !isChat && !isVideo && !isVoice && transfer.any { s.contains(it) }
        if (!isMessage && !isChat && !isVideo && !isVoice && !isRedPacket && !isTransfer) return null

        // 提取「给/和/跟/向/找/看 X 打/视频/语音/电话/发/聊/说/留/消息/看」里的 X
        val m = Regex("(?:给|和|跟|向|找|看)(.{1,6}?)(?:打|视频|语音|电话|发|聊|说|留|消息|看|转|包)").find(s)
        // 「给我女朋友…」「我的女儿…」：去掉前面的“我的/我”，只留称谓或名字
        val rawName = m?.groupValues?.get(1)?.trim().orEmpty()
        val name = rawName.removePrefix("我的").removePrefix("我").ifEmpty { rawName }
        if (name.isEmpty() || name.length > 6) return null
        // 排除代词/泛称当名字
        if (name in setOf("我", "他", "她", "你", "你们", "他们", "我们", "大家", "谁", "某人")) return null

        // 名字是关系称谓（儿子/老伴等）：返回「需要先问出真实微信名」，由 GuideManager 追问并记住
        if (name in RELATIONS) {
            return ContactPlan(emptyList(), askRelation = name)
        }

        // 统一走「通讯录 → 搜索 → 由老人输入名字」：
        //   - 不再滚动通讯录列表一屏屏找（慢、容易误触，自动化痕迹也更重）
        //   - 搜索结果点进去就是聊天页，后续步骤都从聊天页出发（右上角··· → 音视频通话）
        val contact = listOf(
            LlmClient.Step("click", "通讯录"),
            LlmClient.Step("click", "搜索"),
            LlmClient.Step("input", name),
        )

        return when {
            isMessage -> ContactPlan(
                contact,
                "已经到和${name}的聊天界面啦，点一下下面的输入框，说出你想发的话，再点发送",
                taskKey = "contact:message", taskName = "给联系人发消息"
            )
            isChat -> ContactPlan(
                contact,
                "已经打开和${name}的聊天啦，往上滑就能看之前的消息",
                taskKey = "contact:chat", taskName = "查看聊天记录"
            )
            isRedPacket -> ContactPlan(contact + listOf(
                LlmClient.Step("click", "聊天加号"),
                LlmClient.Step("click", "红包", noAutoClick = true),
            ), "点红包后请自己输入金额再发送，金额一定看仔细，别多发",
                taskKey = "contact:redpacket", taskName = "给联系人发红包")
            isTransfer -> ContactPlan(contact + listOf(
                LlmClient.Step("click", "聊天加号"),
                LlmClient.Step("click", "转账", noAutoClick = true),
            ), "点转账后请自己输入金额再确认，金额一定看仔细，别转错",
                taskKey = "contact:transfer", taskName = "给联系人转账")
            // 通话走「聊天页 → 右上角···（聊天信息）→ 音视频通话 → 视频/语音通话」，
            // 不依赖某个具体好友的资料页，任何联系人路径都一样
            isVideo -> ContactPlan(contact + listOf(
                LlmClient.Step("click", "聊天更多"),
                LlmClient.Step("click", "聊天头像"),
                LlmClient.Step("click", "音视频通话"),
                LlmClient.Step("click", "视频通话"),
            ), taskKey = "contact:video", taskName = "给联系人打视频")
            else -> ContactPlan(contact + listOf(
                LlmClient.Step("click", "聊天更多"),
                LlmClient.Step("click", "聊天头像"),
                LlmClient.Step("click", "音视频通话"),
                LlmClient.Step("click", "语音通话"),
            ), taskKey = "contact:voice", taskName = "给联系人打电话")
        }
    }

    /** 生成给大模型的提示词片段：把所有已知路径列出来，让它对未知说法也能按正确路径拆解 */
    fun promptSection(): String =
        FEATURES.joinToString("；") { f -> "${f.keys.first()}→${f.path.joinToString("→") { it.replace('|', '/') }}" }
}
