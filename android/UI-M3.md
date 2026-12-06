# 安卓 UI 重构契约（Material 3）

> 2026-12-05 起执行。**唯一事实源**：改 UI 前先读这份；这里没写的，按 M3 规范办。

## 目标

把界面层整体换成 **Material Design 3（Material 3 Expressive）**：

- 库：Compose BOM **2026.12.00**（Compose 1.13.1）+ `androidx.compose.material3:material3` **1.5.0**（当前稳定最新，1.6.0 还在 alpha02）；
- 组件：能用 M3 真组件就不自绘（Card / ListItem / Button / FilterChip / SegmentedButton /
  ModalBottomSheet / AlertDialog / Snackbar / TopAppBar / NavigationBar / SearchBar /
  LoadingIndicator / PullToRefreshBox / HorizontalDivider …）；
- 颜色：只从 `MaterialTheme.colorScheme` 取（含 surfaceContainer* 五档容器、tertiary、inverse*）；
- 字：只从 `MaterialTheme.typography` 取；形状：只从 `MaterialTheme.shapes` / `Rd` 取；
- 动效：`MaterialTheme.motionScheme`（主题已装 M3 Expressive 动效方案）。

## 不变量（改坏了比没改更糟）

1. **行为不变**：状态机、读写盘、跳转、触感、对话框语义一个都不能变。
2. **对外签名不变**：别的文件在调的 `@Composable fun Xxx(...)` 参数表保持原样。
   要加参数就加带默认值的可选参数。
3. **数据层不动**：`data/`、`brain/`、`chat/`、`haptic/`、`core/` 一律不改。
4. **「为什么」注释留着**：现有注释里记的是踩过的坑（判据、实测数字、用户原话）。
   代码换了实现就把注释改成描述新实现，**不要删掉结论**。
5. **语义色不动**：脑图/来源标签的 `BrainColors` / `ChipColors` 是信息不是装饰，
   不许为了好看改成 M3 通用色。

## 已经建好的地基（直接用，别重复造）

`ui/Theme.kt`
- `CondenseTheme(mode, dynamicColor = true)`：Android 12+ 走 Material You 动态取色，
  语义色调色板（`LocalBrainColors` / `LocalChipColors`）不受影响。
- `relationColor(type)` / `nodeStatusColor(status)`：关系色、状态色的**唯一入口**。
- `LocalIsDark`、`Modifier.pillSurface(color, shape)`。

`ui/Design.kt`（令牌层，取值已全部换成 M3 规范）
- 间距 `Sp.xs/sm/md/lg/xl/xxl` = 4/8/12/16/24/32，`Sp.cardPad` = 16，`Sp.screen` = 16；
- 形状 `Rd.card`(16) / `Rd.inner`(12) / `Rd.small`(8) / `Rd.pill`(999)；
- 字 `Ty.screen() / sheetTitle() / section() / row() / body() / content() / question() / caption() / num()`
  ——每一档已经把颜色捆进来了，**不要**再 `copy(color = ...)` 除非是语义色；
- 表面 `Surface2.card()` / `inset()` / `accent()` = M3 surfaceContainerLow / High / primaryContainer。

`ui/Components.kt`（基元，底层已换成 M3 真组件）
- `SectionCard(title, subtitle, modifier, trailing, content)`
- `RowItem(title, modifier, hint, onClick, trailing)`
- `ActionPill(text, onClick, tone = PillTone.NORMAL|PRIMARY|DANGER, enabled)`
- `ConfirmAction(label, confirmLabel, onConfirm, resetMs, enabled)`
- `StatusStrip(segments: List<Triple<label, value, onClick?>>, modifier)`
- `EmptyState(title, hint, action)`、`Hairline(modifier, color)`、`topSafeInset()`
- `GoalInGoalChip(inGoal, onToggle, modifier)`

## M3 硬规则（评审会按这几条查）

0. **尺度必须来自主题，不许在调用点或令牌层写死**（2026-12-06 用户裁定）。
   组件是 M3 的、尺度是自己的，视觉上就是「像 MD3 又不完全是」——这一条是这轮重构的起因。
   - **形状**：`MaterialTheme.shapes`（`Rd` 只是别名层，`Rd.card/inner/small` 读的就是
     large/medium/small；`Rd.pill` 走 `RoundedCornerShape(percent = 50)`）。
   - **字阶**：用主题的 `Typography`，**不许整表覆盖**。`Ty.*` 是 `typography.X.copy(...)`，
     主题换了它自动跟着换。
   - **动效**：`MaterialTheme.motionScheme`（`Motion` 只是分档映射）。
     **位移/缩放/尺寸走 spatial（有回弹），透明度/颜色/计数走 effects（阻尼 1 不回弹）**。
   - **组件尺寸**：不压 M3 默认值。`ActionPill` 原来把 Button 压到 36dp，现在交回 40dp。
1. **不自绘可点行**：列表行、设置项、卡片点击一律 `ListItem` / `Card(onClick=)` / `Surface(onClick=)`，
   不用 `Row + clickable`。M3 组件自带 48dp 最小点击目标、role、状态层。
2. **不写死颜色**：不许出现 `Color(0xFF…)`（语义色调色板除外）。
   分层用 surface 容器角色，不用 `copy(alpha = 0.3f)` 叠半透明。
3. **不用 M2 思维**：`background(MaterialTheme.colorScheme.surfaceVariant)` 这类直接铺底色改成容器角色。
4. **图标**：`androidx.compose.material.icons.Icons`（已引 `material-icons-extended`），
   常规动作（搜索/关闭/更多/返回/刷新/删除/设置/添加/勾）用标准图标；
   底部导航的 6 个 tab 用语义贴切的标准图标，不再手绘 Canvas。
   **不许用字符当图标**（`＋ ✓ ✗ → ← ～ － ⋯ ▾ ▸`）——字符跟着字阶走、没有 24dp 视觉框，
   读屏也念不出动作名。
5. **对话框/抽屉/提示**：一律 `AlertDialog` / `ModalBottomSheet` / `SnackbarHost`，
   不自己搭半屏遮罩。
   - 例外（**已定案，别改回去**）：`CondenseSheet` 用 `ModalBottomSheet`，但**收起阈值不用规范默认**。
     规范默认是 56dp / 125dp·s⁻¹，产品要求是 80dp / 900px·s⁻¹——用户原话是
     「抽屉比弹窗更容易误触收起来，所以要记得保持状态」。这条只能通过 M3 那个
     **带阈值参数的 `SheetState` 构造器**给（1.5.0 已标 deprecated，新的那个不给阈值）。
   - 节点抽屉（`NodeSheet`）是**多档**抽屉，判据在 `sheet/SheetMath`，不在本轮迁移范围内。
6. **进度**：`LoadingIndicator`（M3 Expressive）/ `LinearProgressIndicator` / `CircularProgressIndicator`。
7. **无障碍**：图标按钮给 `contentDescription`；可点区域不小于 48dp。
8. **深色**：所有颜色都从 scheme 走，深色自然成立；不要写 `if (LocalIsDark.current) 硬编码色`。
9. **抽屉（`CondenseSheet`）的底色是「一层」，不是页面底色**（S179）。
   `containerColor = BottomSheetDefaults.ContainerColor`（= `surfaceContainerLow`）。
   写 `colorScheme.surface` 在深色下与页面同值，抽屉只剩一条分隔线，读起来像页面被裁了一块。
   抽屉里「收起」走中性色（`onSurfaceVariant`）；primary 留给这个抽屉真正的动作（恢复默认、新对话这类）。
10. **带开关的列表行不用 `ListItem` 的 checkable 重载**（S179）。它会给"打开"的行铺一层整行底色
   （深色下是一块发灰的圆角板），列表看起来像一排灰砖。用静态 `ListItem` +
   `Modifier.toggleable(value, role = Role.Switch)`，开关状态由 `Switch` 表达，行只负责命中区和读屏语义。

## 已定案的例外（审计会查到，别再改回去）

这几处**看起来**违反上面的硬规则，但都是定案，改回去等于回退需求：

1. **底部导航自绘**（`MainActivity.CondenseNavBar`）：不用 M3 `NavigationBar`。
   它写死 80dp（真机量出来正好 320px = 屏高 1/10），用户原话是
   「占用的高度太高了，浪费了太多空间」。自绘版 52dp，补齐了 `role = Role.Tab` + `selected` 语义。
2. **保留的 6 处 `clickable` / `combinedClickable`**：都是手势语义 M3 组件给不了的——
   长按引用、单击展开 + 长按选字、发送键长按。`ConflictScreen.OptionRow` 的
   `selectable(role = RadioButton)` 同理：二选一读屏必须念「单选」，`ListItem(onClick=)` 给的是「按钮」。
3. **抽屉收起阈值 80dp / 900px·s⁻¹**（见硬规则 5 的例外）。
4. **节点抽屉的多档手势**（`sheet/SheetMath`）不在迁移范围。
5. **`Motion.settle()` 不套 motionScheme**：节点抽屉换档归位要求「几乎不回弹」，
   而 motionScheme 的三个 spatial 档阻尼都在 0.8 左右（都有回弹），三个 effects 档阻尼是 1
   但语义是给颜色/透明度的。**M3E 没有「不反弹的空间归位」这一档**，
   换成 `baseSpatial` 会给那个三轮调参调出来的抽屉加上回弹——那是手感变更，不是回到规范。
6. **脑图 7 处 tween 保留**（`BrainScreen` 的 `MAP_FAST/MAP_BASE/MAP_SLOW`）：
   `AnimSpeed` 是用户可调的「慢/标准/快」三档，它同时缩放**弹簧刚度**和 **tween 时长**
   （只改一边会出现「节点慢慢挪、光圈已经亮完了」）。motionScheme 没有「倍率」这个概念，
   套上去等于把那个设置删掉。
7. **`slideFade` 保留 tween**：`AnimatedContent` 的 `transitionSpec` 是普通 lambda、不是 Composable，
   读不到 `MaterialTheme.motionScheme`。全库只有这一处，值与 default 档对齐。

## 去 UI 味：少字（2026-12-05 用户裁定，优先级高于「把信息说清楚」）

页面的信息度要**单一**：同一个信息尽量只显示一次，不重复，不在页面里留过多文字。
判断标准只有一条——**删掉之后用户还能不能完成这件事**。能，就删。

1. **同一信息只出现一次**。页头状态条报了「节点 1037」，下面的统计卡就不要再报一遍；
   标题已经写了「不限目标（全部节点）」，副文案就不要再写「现在看全部节点」。
2. **删掉教用户怎么用 UI 的小字**。按钮已经写着「导入」「粘贴」，就不需要再补一段
   「原文 .md / .txt，或者直接粘一段文字」。UI 该自解释，说明文字是设计没做够的补丁。
3. **状态用视觉表达，不用每行重复一句**。20 行材料全是「未提取」时，这 20 句小字就是噪声；
   默认态不写，只标出偏离默认的那一行。
4. **卡片副标题（`SectionCard(subtitle=)`）默认不写**。它和正文说明往往在说同一件事。
5. **失败/异常文案合并成一句**。同一个问题在同屏出现两条解释，删掉解释性那条，
   留能指路的那条。
6. **例外**：不可逆操作的代价、权限范围、会导致数据丢失的警告——这些必须留，
   它们不是「UI 味」，是知情权。

## 协作纪律（多人并行改同一个仓）

- **只改分配给你的文件**。需要共享层（`Theme.kt` / `Design.kt` / `Components.kt` / `Motion.kt`）
  加东西时，**不要自己改**——在汇报里写清「要加什么、为什么」，由主控统一加。
- **编译走串行锁**：`pwsh C:\Users\qql1\lobsterai\project\.tools\gradle-locked.ps1`，
  一次只允许一个 Gradle 进程（这台机只剩 2GB 空闲内存，并行构建会直接崩）。
- 编译报错里**不属于你的文件**：不要去改，等对方改完再编，或在汇报里列出来。
- 改完在汇报里给：改了哪些组件、保留了哪些行为、有没有需要主控加的共享 API、
  以及你自己**没验过**的地方（没验就说没验）。
