# 安卓原生客户端：技术方案

> 2026-10-28 立项。用户要求：「很强的原生能力、很强的原生交互能力（触感、马达调用）、
> 丰富的动效、丝滑的动画，并且没有层层转译带来的性能和内存消耗」。
>
> 这份文档回答三件事：**用什么做、数据从哪来、先做什么**。

## 一、硬约束拆解

用户的原话拆成四条可执行的要求：

| 原话 | 落地含义 | 反面（不能选的） |
|---|---|---|
| 「很强的原生能力」 | 能直接调系统 API（振动、传感器、通知、后台） | 跑在 WebView / 壳里 |
| 「触感、马达调用」 | `Vibrator` / `HapticFeedbackConstants` 直接用 | 靠 H5 的 `navigator.vibrate`（iOS 还不支持，安卓只有开关式振动） |
| 「丰富动效、丝滑动画」 | 每帧 16.6ms（120Hz 机 8.3ms）内完成，掉帧要能压住 | CSS transition + JS 主线程争抢 |
| 「没有层层转译」 | 源码编译为机器码，无 JS/Dart 运行时、无跨语言桥 | RN（JS 引擎+桥）、WebView、任何「一层壳」 |

## 二、技术选型：Kotlin + Jetpack Compose

**版本基线（2026-10 现状）**：Compose BOM `2026.08.00`（Compose 1.12）、
AGP **≥ 9.1.1**、compileSdk **37**、Kotlin **2.4.x**、targetSdk **36**（Play 2026-08-31 起的硬要求）。

### 为什么不是别的

| 方案 | 为什么不用 |
|---|---|
| **React Native / Expo** | 有 JS 运行时 + 新架构仍有 JSI 边界；手势和动画的每一帧都要跨语言；内存比原生高一个量级。直接违反「无转译」 |
| **Flutter** | Dart AOT 编译确实是机器码（这一条不比 Compose 差），但**引擎自带渲染管线 + 独立 UI 体系**，触感/系统能力要写 platform channel，等于多一层胶水；而且和现有 Web 前端的视觉语言要重新对齐 |
| **WebView 套壳** | 最差：多一个 Chromium 实例（常驻 ~100–200MB），滚动/手势是 JS 主线程驱动。用户要的正是摆脱这个 |
| **原生 View + XML** | 真正的「原生控件」，但动画能力弱、代码量约为 Compose 的 2–3 倍，且布局/状态管理更繁琐。除非要做系统级深度定制（通知栏、桌面小部件），没有理由 |

### Compose 的诚实说明

Compose **是自绘**（走 Skia/硬件层），不是系统原生控件。所以「原生」在它这里指的是：
- Kotlin 编译成机器码，**没有 JS/Dart 运行时**
- 手势事件、动画帧、布局在同一套 `Choreographer` 帧循环里，**没有跨语言边界**
- 系统能力（Vibrator、通知、文件）就是直接调 Android API，不需要 channel

这三条正好覆盖用户说的「没有层层转译」。如果哪天要做通知栏常驻、桌面小部件这类
深度系统集成，那部分单独用 View/RemoteViews 实现，不冲突。

## 三、数据从哪来（三种，推荐第二种）

| 方案 | 代价 | 值得吗 |
|---|---|---|
| **A 纯瘦客户端**：每次请求打后端 | 离线完全不能用；1.5MB 快照每次冷启重下 | 只适合当遥控器 |
| **B 连后端 + 本地缓存快照**（推荐） | 首启拉一次 `graph.json`（1.5MB）落盘，之后读缓存；写操作（认可/对话）需在线 | ✅ 复用现有 Rust 的全部逻辑，不用重写 md 解析与图谱构建 |
| **C 本地优先**：手机自己存 md + 索引 | 要用 Kotlin 重写解析器、图谱、索引、复习调度；**两份逻辑必然分叉** | ❌ 除非目标是「手机独立可用」，否则投入产出比极差 |

> **裁决（2026-10-28）**：用户选了 **C 本地优先**。下面 B 的讨论保留作为对照，
> 真正的落地设计见「三·补」。

B 的边界很清楚：
- **在线**：全功能（对话、认可、编辑、复习）
- **离线**：能看脑图、能看陈述、能复习（读缓存的快照），写操作排队或禁用并明确提示

## 三·补 本地优先的落地设计（这是真正的路线）

选了 C 就得认它的两个代价，先把它们变成设计，而不是等做到一半才发现。

### 手机里存什么

**存的就是同一套 md，一个字节都不改**——`nodes/*.md` 原样放进 App 私有目录
（`filesDir/knowledge/nodes/`）。不引入数据库、不转格式。理由：格式一致意味着
「导入/导出/同步」都退化成文件搬运，而不是数据迁移。

三层结构（对应 PC 端的三层）：

| 层 | 位置 | 能否删 |
|---|---|---|
| 真相源 | `knowledge/nodes/*.md` | 不能 |
| 索引 | `knowledge/index.json`（从 md 派生：标题/状态/陈述/边/脚注） | 能，重建即可 |
| 内存模型 | 进程内的节点表（首屏只解析邻域，不全量进内存） | — |

索引的失效判断沿用 PC 端那一套：`(文件名, mtime, size)` 指纹。桌面端已经证明
「537 次 stat 几毫秒 vs 全量解析 0.4 秒」是值得的，手机端同理（存储更慢，更值得）。

### 首次数据怎么进手机（必须先定，否则 App 装好是空的）

| 路径 | 用途 |
|---|---|
| `adb push` 到 `filesDir/knowledge/` | **开发期**，最快，不用做导入界面 |
| PC 端加 `GET /api/bundle`（zip 打包 nodes + raw + goals.json，约 2.5MB） | **产品化**：App 首次启动填地址/扫码，下载解压。这台 PC 上已经有 `/api/*` 的鉴权习惯，加一个只读打包接口成本很低 |
| 文件选择器（导入 .zip） | 备用，方便用户从任何地方搬 |

首版按「开发期 adb push」推进，`/api/bundle` 排在 S1 末尾。

### 两边怎么同步（这是 C 的真正难题，首版只做一半）

| 阶段 | 同步方向 | 说明 |
|---|---|---|
| **首版** | **PC → 手机，单向** | 手机是「带本地副本的学习终端」：拉最新、本地复习（评分写本地）、不回传 |
| 下一步 | 手机 → PC，回传改动 | 手机上的写操作（认可、口述、评分）攒成「待回传」，PC 端接收后按文件合并 |
| 再下一步 | 双向 | 冲突按**陈述粒度**合并：每条陈述有 `footnote_id` + `built` 历史，能判断是「谁新增/谁删除」，比逐文件 diff 准得多。合不了的留成「冲突副本」，不静默覆盖 |

**为什么首版不做双向**：双向同步的复杂度不在传输，在冲突。而冲突要先有「谁改了什么」
的可靠记录——PC 端的 `built` 历史和脚注 id 已经给了这个基础，但手机端还没写回逻辑。
先单向，把「本地读 + 本地复习」跑稳，再碰回传。

### 双份实现怎么不打架（这是 C 最大的风险）

同一套 md 格式，Rust 一份解析器、Kotlin 一份解析器，**迟早会分歧**。三道防线：

1. **共享 fixture**：把 `tests/node_file.rs` 里的用例抽成「输入 md + 期望结构」的
   数据文件（JSON），Rust 和 Kotlin 各跑一遍。任何一边改了规则，另一边立刻红。
2. **字节级往返**：Kotlin 端实现写回时，用 PC 上真实 537 个节点做 `read → write`
   逐字节比对（PC 端已经做过，结论是 536/537 一致 + 1 处既有行尾空格差异）。
3. **端到端对账**：Kotlin 的索引 vs PC 的 `graph.json`，节点数/陈述数/边数必须相等。
   这个检查可以做成 Android 的 instrumentation test，喂真实数据跑。

**先只移植「读」**。写回（序列化 md）排在 S5，且必须过上面三道防线才允许写用户数据。


## 四、触感设计（这是这个 App 的核心差异化）

Android 的触感 API 分三层，按「能不能表达连续感」排序：

| 层 | API | 版本 | 用在哪 |
|---|---|---|---|
| 1. 语义常量 | `View.performHapticFeedback(HapticFeedbackConstants.*)` | 1.5+（各常量不同） | **首选**：认可/拒绝/开关/切档。无权限、全设备兼容、按「发生了什么」命名 |
| 2. 预定义效果 | `VibrationEffect.createPredefined(CLICK/TICK/DOUBLE_CLICK)` | 10+ | 需要一点「纹理」的地方（列表滑过、刻度） |
| 3. 波形包络 | `BasicEnvelopeBuilder` / `WaveformEnvelopeBuilder`（intensity + sharpness + duration） | **16 (API 36)** | **跟手阻尼**：抽屉拖动时随位移给强度，松开时收尾 |
| 4. 原语组合 | `VibrationEffect.startComposition().addPrimitive(PRIMITIVE_*, scale)` | 11+ | 落点、甩动（`SPIN`/`QUICK_RISE`/`THUD`） |

**注意 Android 16 的一个坑**：`VibrationEffect.Builder`（新）取代了 `Composition`（旧），
区别是**新 API 会自动降级**（设备不支持某元素时换一个能播的），旧的组合只要有一个
原语不支持就**完全不响**。所以 API 36+ 用 Builder，36 以下用 Composition + `arePrimitivesSupported` 逐项检查。

### 具体映射（每个交互给什么感觉）

| 交互 | 触感 | 为什么 |
|---|---|---|
| 抽屉从 browse 往下拖过阈值（要收起） | API 36：envelope，intensity 随越界比例 0→0.6；低版本 `SEGMENT_TICK` | 跟手才有「有阻力」的感觉，一次性振动表达不了 |
| 抽屉吸附完成（档位切换落定） | `CONFIRM` | 语义化：动作完成 |
| 横滑切 Tab 落定 | `SEGMENT_TICK`（34+）→ 降级 `CLOCK_TICK` | 区间切换 |
| 脑图点节点飞到中心，落点定住 | `PRIMITIVE_TICK`（scale 0.6） | 轻，落点确认 |
| 认可节点 | `CONFIRM` | |
| 操作失败 / 拒答 | `REJECT` | |
| 目标档位切换（核心/相关/了解） | 三档不同 scale 的 `PRIMITIVE_TICK` | 档位是「量」，用强度区分 |
| 复习卡四档评分 | 四档递增 scale | 同上 |
| 长按（拖拽开始） | `LONG_PRESS` | 系统一致 |

**纪律**：
1. **尊重系统设置**（用户关了触感就不振）+ App 内单独开关。
2. 触感只做「已经在视觉上发生的事」的加强，**不用它传递唯一信息**（有人关掉了）。
3. 同一个动作的触感必须稳定——不能随机、不能依赖时序。

## 五、动效设计（丝滑靠什么，不靠什么）

**三条原则**：

1. **只动 `graphicsLayer` 属性**（translation / scale / alpha / rotation）。
   这类属性走渲染线程，**不触发布局和重组**，是 60/120Hz 的唯一稳妥路径。
   改尺寸/位置（`offset` 改 layout）会触发 measure/layout，帧预算立刻吃紧。
2. **手势期间不让动画引擎接管**，松手才交接。
   Compose 1.12 的 `DeferredAnimatedContent` / `DeferredAnimatedVisibility` 就是为这个做的：
   手势阶段手动写 offset，结束时把**手指速度传给弹簧**（velocity handoff）。
   这正好替掉我们 Web 版手写的那套速度判据——Web 上要自己采样 `event.timeStamp`
   算 px/ms，Compose 里 `VelocityTracker` / `calculateVelocity()` 天然带着正确的时钟。
3. **物理参数按场景分开**，不要一个 `spring()` 走天下：
   - 抽屉吸附：`spring(dampingRatio = 0.85, stiffness = 400)`——快、几乎不弹（它是「归位」不是「玩具」）
   - 脑图飞行：`spring(dampingRatio = 0.9, stiffness = 220)`——稍慢，能看清路径
   - 来路环淡出：`tween(360)`——时间感知一致，不用弹簧
   - 列表插入：`spring(stiffness = 700)` + 淡入

**要复刻的现有手感**（Web 版已经调过的，别丢）：
- 抽屉 `need(v) = clamp(BASE - max(0, |v| - 0.08) * PROJ, 8, BASE)`，BASE=110（竖向）/ 0.5w（横滑）
- 一次手势只走一档（不跨档）
- 反向速度打折 15%（手指抬手前常有回收）
- 最后采样到抬手超过 100ms → 速度归零
这几条在安卓端**重新实现，但要重新标定**——不同设备的触摸采样率（60/120/240Hz）和
`MotionEvent` 时间戳精度不一样，直接搬数字会偏。做法：先按公式实现，再用真机测
同样的「60px / 170ms」「60px / 600ms」用例对结果。

## 六、分期（先做能证明手感的东西）

| 期 | 内容 | 验收 |
|---|---|---|
| **S0 环境与骨架** | JDK + SDK + Gradle + 空 App 能装到设备/模拟器跑起来 | `adb install` 成功，App 能启动 |
| **S1 数据通道** | 拉 `/graph.json` → 解析 → 本地缓存 → 显示节点列表 | 断网重开仍能看到上次的数据 |
| **S2 脑图 + 手势 + 触感** | 布局算法移植、飞行、抽屉三档、触感映射 | 手感能用真机对比 Web 版 |
| **S3 对话** | `/api/chat` + markdown 渲染 + 思考档位 | 能完整聊一轮，渲染与 Web 一致 |
| **S4 复习卡** | 翻转动效 + 四档评分 + `snooze` | 卡片翻转有物理感，评分写入后端 |
| **S5 写操作** | 认可、档位、重命名、边操作 | 与 Web 端行为一致 |

**先做 S0–S2**，因为「原生好在哪」这件事只有脑图能证明（布局密集 + 手势密集 + 动效密集）。
S3–S5 是功能对齐，相对确定。

**明确不做**（继续用 Web）：数据页、质检台、多仓库管理、提取任务。
这些是「管理」类操作，一年点几次，不值得在手机上重做。

## 七、风险

| 风险 | 说明 | 对策 |
|---|---|---|
| 脑图布局移植 | `BrainView.jsx` 1483 行里最重的是布局与裁剪（`fit()`、桶排序、配额） | 先只移植「一圈邻居 + 中心」，够用再补 |
| Markdown 渲染 | Compose 没有官方 markdown；第三方库质量参差 | 参考已写好的 `MiniMd.jsx`（零依赖、只产节点）用 AnnotatedString 实现 |
| 1.5MB JSON | 冷启解析会卡主线程 | `kotlinx.serialization` + `Dispatchers.Default` + 缓存解析结果 |
| 触感设备差异 | 有些机器没有振幅控制（`hasAmplitudeControl=false`），强度会退化成开关 | 启动时探测，降级为语义常量 |
| 手感标定 | 触摸采样率不同，Web 的数字不能直接搬 | 真机跑同一组用例重新标定 |
| 双端维护 | 安卓和 Web 的交互会分叉 | 只移植「手机高频」三块；交互参数写进共享文档 |

## 八、环境状态

**全部手动装好了**（2026-10-28 12:00–13:00）。这台机器上 brew **不可用**，踩了三个坑：

| 项 | 状态 | 怎么装的 |
|---|---|---|
| JDK | ✅ Temurin 21.0.13 LTS | `brew install openjdk@21` 报成功但 `/usr/local/Cellar` 是空的 → 改用官方 tar.gz 解压到 `~/.jdks/` |
| cmdline-tools | ✅ | `brew install --cask` 同样报没装 → 直接下 `commandlinetools-mac-9862592_latest.zip` 解压到 `~/Library/Android/sdk/cmdline-tools/latest` |
| platform-tools / build-tools | ✅ 36.0.0 + 37.0.0 | `sdkmanager`（AGP 首次构建时也自己补了 36） |
| platforms | ✅ android-37.0 | 注意目录名带 minor 版本，AGP 又下一份到 `android-37.0-2` 并警告重复 |
| Gradle | ✅ 9.8.2 | 官方 zip 解压到 `~/.gradle-dist/`；wrapper 已生成，之后用 `./gradlew` |
| 模拟器 | ⏳ 镜像手动下 | `sdkmanager` 下 1.2GB 镜像会卡死（10 分钟 0 进展）→ 直接下 `x86_64-36-ext19_r01.zip` |
| 下载连通性 | ✅ | `dl.google.com` / `services.gradle.org` 直连可用；但**工具默认 2 分钟超时**，大包必须放后台 |
| 磁盘 | 剩 53GB | SDK 约 2GB + Gradle 缓存 |

**关键约定**：所有 gradle/SDK 命令前先 `source android/env.sh`。
`gradle.properties` 里的 `org.gradle.java.home` **帮不上忙**——gradle 启动脚本要先找到 JVM
才开始读配置，所以 `JAVA_HOME` 必须是环境变量。

**分支与目录约定**：安卓开发在 `android-dev` 分支、独立 worktree
`~/code/condense-android`。主目录 `~/code/condense`（`deepseek-dev`，端口 8080）不动，
`~/code/condense-aiagent`（`aiagent-unattended`，无人值守迭代）也不动。
