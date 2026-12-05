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

1. **不自绘可点行**：列表行、设置项、卡片点击一律 `ListItem` / `Card(onClick=)` / `Surface(onClick=)`，
   不用 `Row + clickable`。M3 组件自带 48dp 最小点击目标、role、状态层。
2. **不写死颜色**：不许出现 `Color(0xFF…)`（语义色调色板除外）。
   分层用 surface 容器角色，不用 `copy(alpha = 0.3f)` 叠半透明。
3. **不用 M2 思维**：`background(MaterialTheme.colorScheme.surfaceVariant)` 这类直接铺底色改成容器角色。
4. **图标**：`androidx.compose.material.icons.Icons`（已引 `material-icons-extended`），
   常规动作（搜索/关闭/更多/返回/刷新/删除/设置/添加/勾）用标准图标；
   底部导航的 6 个 tab 用语义贴切的标准图标，不再手绘 Canvas。
5. **对话框/抽屉/提示**：一律 `AlertDialog` / `ModalBottomSheet` / `SnackbarHost`，
   不自己搭半屏遮罩。
6. **进度**：`LoadingIndicator`（M3 Expressive）/ `LinearProgressIndicator` / `CircularProgressIndicator`。
7. **无障碍**：图标按钮给 `contentDescription`；可点区域不小于 48dp。
8. **深色**：所有颜色都从 scheme 走，深色自然成立；不要写 `if (LocalIsDark.current) 硬编码色`。

## 协作纪律（多人并行改同一个仓）

- **只改分配给你的文件**。需要共享层（`Theme.kt` / `Design.kt` / `Components.kt` / `Motion.kt`）
  加东西时，**不要自己改**——在汇报里写清「要加什么、为什么」，由主控统一加。
- **编译走串行锁**：`pwsh C:\Users\qql1\lobsterai\project\.tools\gradle-locked.ps1`，
  一次只允许一个 Gradle 进程（这台机只剩 2GB 空闲内存，并行构建会直接崩）。
- 编译报错里**不属于你的文件**：不要去改，等对方改完再编，或在汇报里列出来。
- 改完在汇报里给：改了哪些组件、保留了哪些行为、有没有需要主控加的共享 API、
  以及你自己**没验过**的地方（没验就说没验）。
