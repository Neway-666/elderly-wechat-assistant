# 第九组 · 老年微信助手（老人微信 AI 助手）

面向老年人的微信操作引导系统。老人可通过语音或文字输入操作需求（如「给儿子打视频」「打开朋友圈」），系统将需求解析为操作步骤，并通过红色箭头、语音播报与顶部文字提示，逐步引导老人自行完成操作。子女可通过网页端配置关系映射，查看学习进度、本周总结与前后测问卷。

系统原则：**仅提供引导，不代替点击**。所有点击操作均由老人本人完成，应用不执行任何模拟点击，以此规避平台账号使用规范风险，并以帮助老人「学会」作为核心目标。

## 功能概览

- **语音 / 文字提问**：支持腾讯云实时语音识别（默认普通话，可在设置页切换方言识别实验模式），同时支持文字输入。
- **意图理解**：按「本地知识库（54 条功能路径）→ 联系人规则 → 自学习库 → DeepSeek 大模型」顺序匹配，本地优先、大模型兜底。
- **多级定位**：无障碍节点 → 校准坐标 → 截图 + ML Kit 中文 OCR（繁体归一化、容错匹配）→ 图标模板匹配。
- **渐进式脚手架**：任务分为 L1（箭头 + 语音）、L2（仅语音）、L3（仅提示目标）三个等级；每级连续 3 次无需提示方可升级；8 秒未操作自动补画箭头并退回 L1；老人表示「我还是不会」时重置至 L1 重新引导。
- **学习进度**：记录等级、连续成功次数、成功 / 提示 / 重置次数，并同步至云端供子女端查看。
- **安全边界**：不模拟点击；金额相关页面仅提供箭头与语音提示；引导 / 校准过程中可点击右侧「✕ 退出本次引导」返回主页。
- **AI 陪聊**：独立的暖色浮窗，与助手操作记录分离（`source=chat`）。
- **前后测问卷**：操作信心 5 题 + GSES 一般自我效能感 10 题，使用前 / 使用后各填写一次，子女端可查看前后测对比。
- **子女端网页**：注册登录、一老多子女共享、关系映射、聊天记录（助手 / 陪聊两个标签）、本周总结（AI 小结）、学习进度、问卷、崩溃红点提示、复制总结 / 导出 CSV、管理员后台与运行日志页。
- **校准自检**：静态检查（缺项、越界、顺序、模板、坐标重叠）+ 返回微信首页通过 OCR 核对底部四个 Tab 与搜索框的坐标偏差。

## 技术栈

| 部分 | 技术 |
|---|---|
| 老人端 Android | Kotlin、AccessibilityService、系统截图 `takeScreenshot`（Android 11+）、ML Kit Chinese Text Recognition（本地离线）、TextToSpeech、OkHttp WebSocket、悬浮窗 |
| 云端 | Node.js、Express、better-sqlite3（SQLite WAL）、scrypt 密码哈希、Bearer Token |
| 子女端网页 | 单页 HTML / CSS / 原生 JavaScript（与 API 同端口托管，无跨域） |
| 外部能力 | 腾讯云实时语音识别 ASR、DeepSeek Chat（意图兜底解析、AI 陪聊、周报小结） |

## 目录结构

```
第九组老年微信助手/
├── README.md
├── .gitignore
├── demo/                                 # 运行界面演示截图（首页、设置、引导、陪聊、子女端、管理后台等 10 张）
├── app/                                  # Android 老人端
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/example/elderlyassistant/
│       │   ├── MainActivity.kt           # 首页：按住说话 / 常用功能 / 再说一遍 / 陪聊
│       │   ├── SettingsActivity.kt       # 设置：权限、校准、自检、语速、方言、绑定、问卷、反馈
│       │   ├── MyAccessibilityService.kt # 无障碍服务：截图 OCR、定位、等待老人点击、超时兜底
│       │   ├── GuideManager.kt           # 引导引擎：计划、TTS、语速、校准流程、重置重教
│       │   ├── OverlayController.kt      # 悬浮球、箭头、顶部提示、退出按钮、助手面板
│       │   ├── WechatPaths.kt            # 本地知识库（功能 → 点击路径，单一数据源）
│       │   ├── LlmClient.kt              # DeepSeek 意图解析 / 陪聊
│       │   ├── AsrClient.kt              # 腾讯云实时 ASR（16k PCM，HMAC-SHA1 签名）
│       │   ├── Backend.kt                # 云同步客户端（绑定、关系、聊天、进度、问卷、日志）
│       │   ├── LearningProgress.kt       # 渐进式脚手架（L1/L2/L3、streak、resets）
│       │   ├── Survey.kt                 # 前后测问卷题库与本地存取
│       │   ├── QuestionnaireActivity.kt  # 问卷答题界面
│       │   ├── ChatActivity.kt           # AI 陪聊浮窗
│       │   ├── ChatLog.kt / RelationMap.kt / LearnedPaths.kt
│       │   ├── Calibration.kt / IconMatcher.kt / IconTemplates.kt / OcrNormalize.kt
│       │   ├── PermissionGuideActivity.kt / Permissions.kt / FirstRun.kt
│       │   ├── App.kt / AppLog.kt / Festival.kt / ArrowView.kt
│       │   ├── ApiConfig.kt              # 大模型 Key 占位（需自行填写）
│       │   └── TencentConfig.kt          # 腾讯云 ASR 配置占位（需自行填写）
│       └── res/                          # 布局、drawable、图标、无障碍配置
├── build.gradle.kts / settings.gradle.kts / gradle.properties / gradlew*
├── gradle/                               # Gradle Wrapper 与版本目录
└── server/                               # 云端 API + 子女端网页
    ├── server.js                         # Express 路由（注册登录、绑定、关系、聊天、进度、问卷、日志、反馈、管理后台）
    ├── db.js                             # SQLite 建表与迁移
    ├── package.json / package-lock.json
    ├── config.example.json               # DeepSeek Key 配置示例
    └── public/
        ├── index.html                    # 子女端主站（本周总结 / 学习进度 / 问卷 / 关系映射 / 聊天记录）
        ├── admin.html                    # 管理员后台
        └── logs.html                     # 运行日志页
```

## 快速开始

### 1. 老人端 App

1. 使用较新版本的 Android Studio 打开本仓库根目录（Android SDK 按 `compileSdk 37` 配置，Gradle Wrapper 为 9.5.0，所需 JDK 工具链见 `gradle/gradle-daemon-jvm.properties`；minSdk 24，截图定位需 Android 11 及以上）。
2. 填写本地配置：
   - `ApiConfig.kt`：填入 DeepSeek API Key（`API_KEY`）
   - `TencentConfig.kt`：填入腾讯云语音识别 `APP_ID / SECRET_ID / SECRET_KEY`
3. 安装至手机，按首次启动的权限引导开启悬浮窗、无障碍服务、通知权限与后台运行权限。
4. 在主页「第一次使用」卡片中完成**校准**（10 项：微信 / 搜索 / 加号 / 通讯录 / 发现 / 我 / 相机 / 聊天更多 / 聊天加号 / 聊天头像）与**云同步**（输入子女端生成的 6 位绑定码）。

### 2. 云端与子女端网页

```bash
cd server
npm install
# 配置 DeepSeek Key（二选一）：设置环境变量，或复制 config.example.json 为 config.json 后填写
set DEEPSEEK_API_KEY=sk-xxxx        # Windows
export DEEPSEEK_API_KEY=sk-xxxx     # Linux / macOS
node server.js
```

默认监听 `3000` 端口：

- 子女端主站：`http://localhost:3000/`
- 管理后台：`http://localhost:3000/admin.html`（首次启动自动创建默认管理员 `admin / admin123`，请登录后修改密码）
- 运行日志：`http://localhost:3000/logs.html`

说明：老人端 `Backend.kt` 中的 `BASE_URL` 默认指向已部署的公网服务器，本地联调时请修改为本地地址。

## 数据库表

| 表 | 说明 |
|---|---|
| `users` | 子女 / 管理员账号（scrypt 密码哈希、token、role） |
| `elders` | 老人信息、6 位绑定码、设备 token |
| `elder_members` | 一老多子女成员关系 |
| `relations` | 称谓 → 微信名映射 |
| `messages` | 聊天 / 助手操作记录（`source` 区分 guide / chat） |
| `learned_paths` | 大模型成功执行后自学习的路径 |
| `logs` | 老人端运行 / 崩溃日志 |
| `feedback` | 反馈（App / 网站） |
| `learning_progress` | 学习进度（level、streak、success、fail、resets） |
| `surveys` | 前后测问卷（操作信心 + GSES） |

## 接口分组（`server/server.js`）

- 账号：`POST /api/register`、`POST /api/login`、`POST /api/password`
- 子女端：`/api/elders`（创建 / 列表）、`POST /api/elders/join`、`DELETE /api/elders/:id`、关系映射 `PUT/GET /api/elders/:id/relations`、`GET /api/elders/:id/messages`
- 统计：`GET /api/elders/:id/weekly`（本周总结 + AI 小结）、`GET /api/elders/:id/progress`、`GET /api/elders/:id/surveys`、`GET /api/elders/:id/messages.csv`
- 老人端：`POST /api/bind`、`GET/POST /api/relations`、`POST/GET /api/chat`、`POST/GET /api/learned`、`POST /api/progress`、`POST /api/survey`、`POST /api/logs`、`POST /api/feedback`
- 管理员：`GET /api/admin/users|elders|logs|feedback`

## 安全与隐私

- 仓库中不包含任何真实密钥；`ApiConfig.kt`、`TencentConfig.kt`、`config.json` 均为空占位，真实 Key 仅在本地填写。
- 截图与 OCR 全部在手机本地完成，不上传截图；云端仅同步老人输入语句、助手回复、关系映射、学习进度、问卷分数、运行日志与反馈。
- 应用**不执行任何模拟点击**；金额相关页面仅提供箭头与语音引导。
- 默认管理员账号仅用于首次登录，部署后应立即修改密码。

## 其他说明

- 已按当前微信版本（8.0.x）逐条核对知识库入口；如微信改版，可在 `WechatPaths.kt` 中更新。引擎支持 `A|B` 多候选入口写法。
- 运行环境要求 Android 11 及以上（系统截图 API 限制）。
- 真机全流程验证与用户实验仍在进行中。
