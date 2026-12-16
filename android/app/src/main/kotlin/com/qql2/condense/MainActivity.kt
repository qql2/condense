package com.qql2.condense

import com.qql2.condense.ui.UndoHost
import com.qql2.condense.ui.rememberUndoController
import com.qql2.condense.ui.LocalUndo
import androidx.compose.runtime.CompositionLocalProvider
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.navigationBarsPadding
import com.qql2.condense.ui.Motion
import android.content.Intent
import android.os.Bundle
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.qql2.condense.chat.AgentLimits
import com.qql2.condense.chat.ExtractCheckpointStore
import com.qql2.condense.data.A11yKeeper
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.Baseline
import com.qql2.condense.data.ConflictResolver
import com.qql2.condense.data.Diagnostics
import com.qql2.condense.data.KnowledgeSnapshot
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.LibraryRoot
import com.qql2.condense.data.FsUtil
import com.qql2.condense.data.ReviewItem
import com.qql2.condense.data.migratePrivateToPublic
import com.qql2.condense.ui.BrainScreen
import com.qql2.condense.ui.AgentScreen
import com.qql2.condense.ui.CondenseTheme
import com.qql2.condense.ui.Handedness
import com.qql2.condense.ui.LocalHandedness
import com.qql2.condense.ui.navOrderFor
import com.qql2.condense.ui.ConflictActionBarHeight
import com.qql2.condense.ui.ConflictScreen
import com.qql2.condense.ui.DataScreen
import com.qql2.condense.ui.ExtractRunner
import com.qql2.condense.ui.GoalsSheet
import com.qql2.condense.ui.HapticsLab
import com.qql2.condense.ui.LoadingBlock
import com.qql2.condense.ui.NodeSheet
import com.qql2.condense.ui.NodeSheetActions
import com.qql2.condense.ui.QualityScreen
import com.qql2.condense.ui.Rd
import com.qql2.condense.ui.ReviewScreen
import com.qql2.condense.ui.Sp
import com.qql2.condense.ui.Surface2
import com.qql2.condense.ui.ThemeMode
import com.qql2.condense.ui.Ty
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 入口。三屏，顶部分段切换：
 *
 * - **脑图**（S2）：主视图。一圈邻居 + 点节点飞过去 + 触感。
 * - **知识库**（S1）：验收工具。节点数 / 陈述数 / 解析耗时 / 失败清单。
 * - **手感**（S0）：触感与跟手的基准台。调手势时回来对照。
 *
 * 知识库只加载一次，脑图和数据页共享同一份解析结果——两边各读一遍既慢，
 * 又会出现「数据页说 537、脑图里只有 500」这种一眼看不出原因的分歧。
 */
class MainActivity : ComponentActivity() {

    /**
     * S140：结果通知里写了「点开看过程」，就真的把提取面板展开。
     * 状态在进程级 `ExtractRunner` 里，冷启动先设好，DataScreen 组合时读到的就是 true。
     */
    /**
     * 兜底：当前页不可输入时，不允许键盘停在那儿（S155）。
     *
     * 为什么不用 `onWindowFocusChanged` 收：输入法是在窗口获焦**之后**才请求显示的，
     * 那一刻 hide 会被它紧接着的 show 覆盖（真机实测：hide 调了，键盘照样出来）。
     * 改成盯 IME 的 insets——它只要真的占了高度，就把这次误弹收掉，和时序无关。
     *
     * 只认 `InputPageState.hasInput`：知识库搜索、Agent 输入、抽屉开着时是 true。
     */
    private fun installImeGuard() {
        var lastHideAt = 0L
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            val imeShown = insets.isVisible(WindowInsetsCompat.Type.ime())
            val now = SystemClock.elapsedRealtime()
            if (imeShown && !InputPageState.hasInput && now - lastHideAt > 700) {
                lastHideAt = now
                Diagnostics.append("imeGuard hide")
                v.post {
                    currentFocus?.clearFocus()
                    getSystemService(InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(window.decorView)
    }

    private fun handleOpenExtract(i: Intent?) {
        if (i?.getBooleanExtra(ExtractService.EXTRA_OPEN_EXTRACT, false) == true) {
            ExtractRunner.showState.value = true
            // S169：进程被杀后旧连接必然已断，续不了那条流；能从盘上断点接着来。
            // 只是请求恢复，不在这里新建请求——页面组合后按断点状态决定要不要续。
            ExtractRunner.resumeRequested.value = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOpenExtract(intent)
    }

    /**
     * 前后台是**提取的调度信号**，不是 UI 细节（S164）。
     *
     * 真机上切后台 → 系统会掐断那条 TCP（实测 35s / 107s 两次都断在思考阶段）。
     * 断了之后如果立刻重发，发一次掐一次，钱照扣、进度还是 0。
     * 所以 [ExtractRunner] 要知道现在在不在前台：不在就等，回来再发。
     *
     * 用 onStart/onStop 而不是 onResume/onPause：后者在弹权限框、下拉通知栏时
     * 也会触发，那些时刻人还在用 App——不该被当成「走了」。
     */
    override fun onStart() {
        super.onStart()
        ExtractRunner.appInForeground = true
    }

    override fun onStop() {
        ExtractRunner.appInForeground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 诊断流水账落在私有目录：vivo 那类 ROM 会把第三方应用的 logcat 全部吞掉，
        // 没有它就只能靠「感觉慢不慢」。放在 setContent 之前，越早开始记越好。
        Diagnostics.init(filesDir)
        // S229：升级包、被系统「强制停止」之后，无障碍那条绑定会掉——掉了就回到
        // 「切后台约 15 秒被冻结」，用户只会觉得「昨天还好好的」。
        // 冷启动是「用户亲手打开了 App」的时刻，趁这会儿补回去，不算跟用户抢开关。
        // 没授过 WRITE_SECURE_SETTINGS 就什么都不做（A11yKeeper 里自己判）。
        A11yKeeper.healAsync(this, force = true)
        AgentLimits.load(this)
        installImeGuard()
        handleOpenExtract(intent)
        // S169：进程被杀后前台服务通知也会被系统清掉，用户只能从桌面图标进。
        // 所以冷启动也扫一次盘上断点：有就切到数据页并发起续跑，不再只依赖通知 Intent。
        // 用户主动停止的断点带 paused，不会被这里自动续（见 ExtractCheckpointStore.pending）。
        if (runCatching { ExtractCheckpointStore.pending(filesDir).isNotEmpty() }.getOrDefault(false)) {
            runCatching { AppPrefs.setLastScreen(this, "DATA") }
            ExtractRunner.resumeRequested.value = true
        }
        enableEdgeToEdge()
        // 全面屏（S69）：把窗口铺进挖孔/刘海区域。
        //
        // 默认的 cutout 模式（DEFAULT）下，系统**不**允许内容进入摄像头那块，
        // 于是顶部留一条纯黑的带子——用户看到的就是「顶上多了一条黑边」。
        // API 30+ 用 ALWAYS（最彻底，横竖屏都铺满）；28–29 只有 SHORT_EDGES
        // （竖屏铺满顶部/底部那条窄边，正好是需要的）。
        // 内容不会被摄像头挡住：顶部安全区的留白现在由各页的滚动容器自己加
        // （见 UI 里的 topSafeInset()，S73）。这里只负责让窗口**画进**挖孔区。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        setContent {
            // 外观在这里读一次：**首帧就要对**。放到 AppRoot 里异步读的话，
            // 深色用户会先看到一帧白屏再跳黑，比不做还糟。
            var mode by remember {
                mutableStateOf(
                    runCatching { ThemeMode.valueOf(AppPrefs.themeName(this)) }
                        .getOrDefault(ThemeMode.SYSTEM),
                )
            }
            // 手别（S119）：与外观同理，**首帧就要对**。真读一次而不是异步补，
            // 否则左手用户每次冷启动都会先看到右手版镜像、再跳一下。
            var hand by remember { mutableStateOf(Handedness.of(AppPrefs.handedness(this))) }
            CompositionLocalProvider(LocalHandedness provides hand) {
                CondenseTheme(mode) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        AppRoot(
                            themeMode = mode,
                            onCycleTheme = { next ->
                                mode = next
                                AppPrefs.setThemeName(this, next.name)
                            },
                            handedness = hand,
                            onCycleHandedness = { next ->
                                hand = next
                                AppPrefs.setHandedness(this, next.wire)
                            },
                        )
                    }
                }
            }

        }
    }
}

/**
 * 底部导航的图标。
 *
 * 以前这六个图标是 Canvas 手绘的（S65 时的理由是「能不引就不引」）。M3 规范里图标是**标准件**：
 * 手绘的代价是读屏听不到名字、尺寸不跟规范走，而 `material-icons-extended` 已经引入。
 * 换成语义贴切的标准图标：脑图=Hub、复习=Autorenew（循环）、质检=FactCheck、
 * 知识库=MenuBook、Agent=AutoAwesome（它在替你动手）、手感=Vibration。
 *
 * 颜色仍由调用方给（S74 起不靠 `LocalContentColor`：那条线是 `NavigationBarItem` 承诺的，
 * 我们把导航栏自己接管了，颜色就得自己传，否则永远画成默认灰）。
 */
private fun Screen.tabIcon(): androidx.compose.ui.graphics.vector.ImageVector = when (this) {
    Screen.BRAIN -> Icons.Filled.Hub
    Screen.REVIEW -> Icons.Filled.Autorenew
    Screen.QUALITY -> Icons.AutoMirrored.Filled.FactCheck
    Screen.DATA -> Icons.AutoMirrored.Filled.MenuBook
    Screen.AGENT -> Icons.Filled.AutoAwesome
    Screen.HAPTICS -> Icons.Filled.Vibration
}

/**
 * 当前页到底有没有输入框（S155）。
 *
 * 只回答一件事：从别的 App 切回来时，要不要让输入法恢复上次那条输入连接。
 * 有输入框的页（知识库搜索、Agent 输入）和抽屉打开时（里面能对话）才允许；
 * 其余页面弹键盘，用户看到的是「屏幕上没有任何输入框，键盘自己出来了」。
 *
 * 放文件级而不是 MainActivity 字段：读写两端分别在 `AppRoot`（顶层 @Composable）
 * 与 Activity 回调里，跨这两个作用域只有单例最省事。
 */
internal object InputPageState {
    @Volatile
    var hasInput: Boolean = false
}

private enum class Screen(val label: String) {
    BRAIN("脑图"),
    REVIEW("复习"),
    QUALITY("质检"),
    DATA("知识库"),

    /**
     * Agent 工作台（S120）。放在知识库与手感之间：
     * 左边三个是"看/背/审"，Agent 是"让它替我做"，和它们属于同一条主链路；
     * 手感是开发者页，永远在最后。
     */
    AGENT("Agent"),
    HAPTICS("手感"),
}

/**
 * 底部导航栏的高度（S74）现在是 [Sp.navBar]。
 *
 * **为什么不用 M3 的 `NavigationBar`**：它是写死的 80dp——图标容器 32 + 标签 16 + 上下留白 32。
 * 真机（1440×3168 @640dpi）量出来正好 320px = 80dp，等于屏高的 **1/10** 常年给一排图标。
 * 用户的原话是「占用的高度太高了，浪费了太多空间」。
 *
 * 52dp 的分配：图标药丸 24 + 间距 2 + 标签 13 + 上下各 6.5。
 * 仍然高于 48dp 的最小点击目标，手指不用瞄。撤销条与退出提示条的偏移都从这一条算。
 */

/**
 * 底部导航（S74 自绘）。系统 `NavigationBar` 的 80dp 高度是它的规格，不是我们的，
 * 而且它内部的 32dp 图标容器 + 16dp 标签行都是写死的，套 `Modifier.height()` 只会把
 * 内容裁掉。所以这一版自己排：**一行、等分、图标在上标签在下**，高度只有我们说了算。
 *
 * 一条纪律：它仍然只是**导航**。键盘弹起时整条收起（S69），不收就等于把键盘顶上去一截。
 */
@Composable
private fun CondenseNavBar(
    tabs: List<Screen>,
    /**
     * **传 lambda，不传值**（S182）。传值等于在 AppRoot 的组合作用域里读 `screen`：
     * 每切一次页，AppRoot 整块重组，pager 的内容 lambda 也跟着重建 —— 五个页面
     * 全部重组一遍（实测每切一次 pager 的 measure 里 subcompose 就要 0.5~1s）。
     * 传 lambda 之后，读发生在导航栏自己的组合作用域里，只有这一排会重组。
     */
    current: () -> Screen,
    onSelect: (Screen) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            // 背景先铺、内边距后加：手势力条那块地方也要是导航栏的底色，
            // 否则底下漏出一条页面底色，看起来像导航栏被削掉一截。
            // 底色用 M3 的 surfaceContainer 实色（Surface2.bar()）：以前是 surfaceVariant 叠 0.7 透明度，
            // 脑图抽屉从半透明导航栏底下透出来，层次就乱了
            .background(Surface2.bar())
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().height(Sp.navBar),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 顺序**不跟手别走**（S126b）：左手时也保持 脑图/复习/质检/知识库/Agent/手感。
            // 曾经左手会整排反序（想讨好拇指），结果是换手就把整排位置换掉——
            // 用户点的是位置不是名字，每次换手都得重学。手别只管贴边控件站哪一侧。
            val cur = current()
            tabs.navOrderFor(LocalHandedness.current).forEach { tab ->
                NavItem(
                    tab = tab,
                    selected = tab == cur,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelect(tab) },
                )
            }
        }
    }
}

@Composable
private fun NavItem(
    tab: Screen,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        // 图标色 / 药丸底色都是效果量 → effects 档，不回弹。
        Motion.fastEffects(),
        label = "navTint",
    )
    // 选中的药丸只包图标、不包标签：整块高亮会让"当前页"和"按钮"变成同一个形状，
    // 而这一排东西既是按钮又是状态，两个语义得分开画
    val pill by animateColorAsState(
        if (selected) Surface2.accent() else Color.Transparent,
        Motion.fastEffects(),
        label = "navPill",
    )
    Column(
        modifier
            // 高度吃满整条导航栏，点击区就是整格——不留死角，也不靠"点到字上才算"
            .fillMaxHeight()
            .clip(Rd.inner)
            .clickable(onClick = onClick)
            // 自己排的导航就没有 NavigationBarItem 给的语义了，这两条得补上：
            // 读屏用户听到的应该是「知识库，标签页，已选中」，而不是一串无名按钮
            .semantics {
                role = Role.Tab
                this.selected = selected
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .width(40.dp)
                .height(24.dp)
                .background(pill, Rd.pill),
            contentAlignment = Alignment.Center,
        ) {
            // contentDescription 故意给 null：整格可点、下面那行标签已经把名字说出来了，
            // 再给图标一个名字，读屏会念两遍「知识库」
            Icon(
                tab.tabIcon(),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(tab.label, style = Ty.navLabel(), color = tint)
    }
}

/**
 * 自动重扫的节流窗。真机一次全量扫 111ms + 解析 215ms，1.5 秒足够挡住
 * 「进数据页」和「回前台」这对同时发生的触发，又不至于让人等。
 */
private const val RELOAD_THROTTLE_MS = 1500L

@Composable
private fun AppRoot(
    themeMode: ThemeMode,
    onCycleTheme: (ThemeMode) -> Unit,
    /** 手别（S119）。状态在 setContent 那一层持有：[LocalHandedness] 也从那儿提供。 */
    handedness: Handedness,
    onCycleHandedness: (Handedness) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 恢复上次停留的 Tab。枚举名存的是字符串；万一是旧版本留下的、或者这个名字
    // 已经不存在了，就回落到脑图——不要让一个坏值把 App 打开成空白。
    var screen by remember {
        mutableStateOf(
            AppPrefs.lastScreen(context)
                ?.let { n -> Screen.entries.firstOrNull { it.name == n } }
                ?: Screen.BRAIN,
        )
    }
    // 调试模式：控制「手感」这类开发者页面要不要出现在 Tab 里。
    // 普通用户看到的应该只有三个正经入口。
    // 当前目标：**一处持有，两处使用**（复习页 + 数据页）。
    // 之前只有复习页自己有 state，数据页切了它不知道——同一个偏好在两个 remember 里各存一份，
    // 必然对不上。这是「引擎开关不刷新」那个 bug 的同一类问题。
    var goalId by remember { mutableStateOf(AppPrefs.reviewGoal(context)) }
    var debug by remember { mutableStateOf(AppPrefs.debug(context)) }

    // TEMP S182：主线程卡顿自诊断。主线程 >400ms 没响应就把它的栈打进诊断日志。
    // 只能靠这个定位：真机不让读 /data/tombstones，SIGQUIT 的 trace 拿不到。
    LaunchedEffect(Unit) {
        // **必须在后台线程量**：LaunchedEffect 本身就跑在主线程，
        // 在主线程里 withContext(Main) 是空转，测出来的永远是 0。
        withContext(Dispatchers.Default) {
            while (true) {
                val t0 = SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main.immediate) { }
                val dt = SystemClock.elapsedRealtime() - t0
                if (dt >= 250) {
                    val st = Looper.getMainLooper().thread.stackTrace.take(20)
                        .joinToString("\n") { "    at $it" }
                    Diagnostics.append("main 卡 ${dt}ms\n$st")
                }
                delay(250)
            }
        }
    }
    // 脑图图层开关（S20）：**由这一层持有**。它跨页面重开、跨进程都要在，
    // 存进 AppPrefs；BrainScreen 只负责按它画。
    var brainLayers by remember { mutableStateOf(AppPrefs.brainLayers(context)) }
    // 缩放档位（S21）：同样存本机，重开还是同一档
    var brainZoom by remember { mutableStateOf(AppPrefs.brainZoom(context)) }
    // 动画速度（S97）：慢/标准/快，同样是本机手感
    var animSpeed by remember { mutableStateOf(AppPrefs.animSpeed(context)) }
    val visibleScreens = remember(debug) {
        // 质检台不是开发者页：AI 给的裁决建议，普通用户也该看得到。
        // Agent（S120）同理：它是"让它替我做"的主入口，不进调试开关。
        Screen.entries.filter {
            it == Screen.BRAIN || it == Screen.REVIEW || it == Screen.QUALITY ||
                it == Screen.DATA || it == Screen.AGENT || debug
        }
    }
    /**
     * 节点对话 → Agent 的交接（S125）。只传**一句预填任务**，不传整份节点快照：
     * 上下文该由 Agent 自己用 node.read 取（纪律：先看再说），
     * 而且快照会过期，塞进来反而是份会骗人的旧数据。
     */
    var agentPrefill by remember { mutableStateOf<String?>(null) }
    var agentPrefillSeq by remember { mutableStateOf(0) }
    // 这次交接要不要**当场开跑**（S203）：质检台的「让 Agent 补别名」是一次点击，
    // 停成「输入框里有一句话，请再按发送」就白点了。节点对话那条交接仍然只预填。
    var agentPrefillSend by remember { mutableStateOf(false) }
    // 这次交接是不是「一键补全别名」（S238）：是的话 alias.set 直接写盘、不挂确认卡。
    // 只由质检台那颗按钮置 true——「一次点击补完整个库」是用户在那个动作里给的授权，
    // 不能顺着状态残留给下一次随意发起的对话。
    var agentPrefillAutoAlias by remember { mutableStateOf(false) }
    // 左右滑动切 Tab：和顶部胶囊是**同一份状态**的两个入口。
    // 用 Pager 而不是自己写手势：跟手位移、边缘阻尼、快速滑动翻页这些都是它替我们做的。
    //
    // **初值必须是恢复出来的那一页**。第一版是「先开在第 0 页，再 animateScrollToPage 过去」，
    // 真机上冷启动永远回到脑图：反向同步那一刻读到 currentPage=0，把 screen 改回 BRAIN，
    // 于是「跳过去」和「改回来」互相打架，最后停在 0。
    val pager = rememberPagerState(
        initialPage = visibleScreens.indexOf(screen).coerceAtLeast(0),
        pageCount = { visibleScreens.size },
    )
    // 程序滚动期间不许反向回写：点胶囊触发的动画会逐帧经过中间页，
    // 每一帧都回写的话，屏幕会被钉在路过的那一页上。
    var scrollingByCode by remember { mutableStateOf(false) }
    // 脑图抽屉是否开着。开着的时候顶部分页的**手指滑动**要关掉：
    // 抽屉占了大半屏，在抽屉里左右划是「切抽屉自己的三屏」，
    // 但落在抽屉的非 Pager 区域（标题行、标签行）时，位移会冒泡到这一层，
    // 结果整个页面被翻走、抽屉跟着消失。锁住之后这条链路就断了。
    // 只锁手指滑动，代码里的 animateScrollToPage（点胶囊）照旧可用。
    var brainSheetOpen by remember { mutableStateOf(false) }
    val brainIndex = visibleScreens.indexOf(Screen.BRAIN)
    val pagerScrollEnabled = !(brainSheetOpen && pager.currentPage == brainIndex)
    /**
     * 「管理目标」回到独立面板（S247）：切换 / 新建 / 改名 / 删除都是本机配置，
     * 跟 AI 无关，不该由模型在对话里发一张卡。三个页面（脑图 / 知识库 / 复习）
     * 的入口都直接弹同一份 [GoalsSheet]，不再跳 Agent、不再预填消息。
     */
    var showGoals by remember { mutableStateOf(false) }
    val askManageGoals: () -> Unit = { showGoals = true }
    // 点胶囊 / 底部导航 / 代码里改 screen → 滚到对应页。
    //
    // **跨多页用跳，不用滚**（S182）。原来一律 animateScrollToPage：
    // 从脑图点到 Agent 会逐页滑过复习、质检、知识库，**每一页都在动画里被组合一次**——
    // 真机 p99 900ms、看起来就是"卡了一下"。中间页用户根本来不及看清，
    // 却要付它们的构图成本。相邻页仍然用动画（那才是"翻过去"的语义）。
    LaunchedEffect(visibleScreens.size) {
        // 用 snapshotFlow 读 screen（S182）：`LaunchedEffect(screen)` 会在组合期
        // 订阅这个状态，切页必然重组 AppRoot —— 那正是所有页面一起振的原因。
        snapshotFlow { screen }.collect { s ->
            val idx = visibleScreens.indexOf(s)
            if (idx >= 0 && pager.currentPage != idx) {
                scrollingByCode = true
                pager.animateScrollToPage(idx)
                scrollingByCode = false
            }
        }
    }
    // 手指滑到某页 → 更新 screen（否则顶部胶囊不会跟着亮）
    LaunchedEffect(pager, visibleScreens) {
        snapshotFlow { pager.currentPage }.collect { i ->
            if (scrollingByCode) return@collect
            visibleScreens.getOrNull(i)?.let { if (it != screen) screen = it }
        }
    }
    // 切页的触感（S32）：点胶囊和手指横滑走**同一条出口**。
    //
    // 挂在 `settledPage` 而不是 `currentPage`：后者在 animateScrollToPage 路过中间页时
    // 会连续变，一次点击能震两三下。settledPage 只在真正停稳时变一次。
    // `drop(1)` 丢掉首帧那个初值——否则每次冷启动都会先震一下，像点到了什么。
    val hapticView = LocalView.current
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect {
            Haptics.segmentTick(hapticView)
        }
    }

    // 切页时主动放掉输入焦点（S155）。
    //
    // 以前只改 `screen`，焦点留在原来那页：HorizontalPager 会把相邻页留在组合里，
    // 那个输入框的 input connection 一直连着输入法。之后从别的 App 切回来，
    // 系统恢复这条连接 —— **脑图页上弹出键盘，屏幕上却一个输入框都没有**。
    // 真机复现：脑图 → 切到设置 → 切回，键盘自己弹出来（豆包输入法那条语音栏都出来了）。
    //
    // 用 settledPage 而不是 currentPage：滑动路过中间页时清焦点会让键盘闪一下。
    val focusManager = LocalFocusManager.current
    val imeView = LocalView.current
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect {
            focusManager.clearFocus()
            // clearFocus 只让 Compose 侧失焦，输入法不一定会跟着收（实测豆包不收回）。
            // 补一刀：切页就等于结束输入，键盘该走了。
            imeView.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(imeView.windowToken, 0)
        }
    }
    // 把「当前页有没有输入框」告诉 Activity：窗口重新获焦时要用它决定收不收键盘
    LaunchedEffect(Unit) {
        snapshotFlow { pager.currentPage to brainSheetOpen }.collect { (page, sheet) ->
            InputPageState.hasInput = when (visibleScreens.getOrNull(page)) {
                Screen.DATA, Screen.AGENT -> true
                else -> sheet
            }
        }
    }

    // 「从知识库点了一行，要去脑图看它」。单独一个状态，不复用 screen：
    // 它是**一次跳转请求**，用完置空——否则第二次点同一个节点就没有变化了。
    var brainFocus by remember { mutableStateOf<String?>(null) }
    /** 要去**那个节点的对话**（S184）：与 brainFocus 分开，一个只定位，一个还要把抽屉开到第三屏。 */
    var brainOpenChat by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<KnowledgeSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }

    /** 上次扫描完成的时刻。自动重扫的节流用，见 [reloadIfStale]。 */
    var lastReloadAt by remember { mutableLongStateOf(0L) }

    /**
     * [silent] = 后台重扫：不显示「读取中…」，扫完直接换画面。
     * 手动点「重新读取」那种才需要遮罩——用户动手了，得看见有反应。
     */
    fun reload(silent: Boolean = false) {
        if (!silent) loading = true
        // **在开扫时就把时刻记下来**，不是扫完才记：记在末尾的话，一个还没扫完的
        // 慢扫描期间来的触发会绕过节流再起一轮。启动时实测过一次：ON_RESUME 抢在
        // 首页加载完成之前插队，537 个节点白白扫了两遍（35+379ms 和 79+363ms）。
        lastReloadAt = System.currentTimeMillis()
        scope.launch {
            val s = KnowledgeStore.load(context)
            // 缓存命中 = 内容和磁盘上一模一样（目录指纹没变），**不换 state**（S181）。
            // 换的话 BrainScreen 会拿到一个「新对象」，重算边、重排布局、重绘 1000 个节点——
            // 而画面上的内容一个字都没变。切 Tab / 回前台触发的自动重扫都会走到这里。
            //
            // S194 补一个例外：`goals.json` 在**库根**、不在 nodes 目录里，
            // 所以「补完目标 / 删了目标」不改 nodes 指纹，缓存照样命中——但 goals 变了。
            // 只看 `cached` 就会把新 goals 连同旧目标列表一起丢掉，界面停在
            // 「15 个节点 · 41 条」（实际已经是 25 个 · 77 条）。节点部分仍是缓存，
            // 只有 goals 换成新的：多付的代价只是那一次 goals.json 的读取，已经在 load 里付过。
            val unchanged = s.cached && snapshot != null && snapshot?.goals == s.goals
            if (!unchanged) snapshot = s
            loading = false
            // 刷新基线，但**跳过有未处理冲突副本的节点**：Syncthing 只在「两边都改过」
            // 时造副本，所以没有副本的文件当前内容迟早两端一致，可以当新基线；
            // 有副本的要保持旧基线不动，那正是合并要用的东西。
            // 跳过而不是整个不刷：一个遗留副本会让整库基线永远建不起来（踩过）。
            // texts 是 load 时已经读过的原文，不额外付 IO。
            // 「哪些主文件正处于冲突中」由内核的 base_name_of 算——前端不再自带一份命名规则
            // 缓存命中 = 这一轮没读盘、内容也没变：基线在上一次真解析时已经刷过。
            // 再刷一遍等于把「读 1037 个文件」重新付一次——那正是 S181 要消掉的开销。
            if (!s.cached) {
                val conflicted = CoreOps.conflictMap(s.root).values.toSet()
                withContext(Dispatchers.IO) {
                    // texts 为空 = 走的内核引擎（它不返回原文），基线自己读盘
                    if (s.texts.isEmpty()) {
                        Baseline.refreshFromDir(context, File(s.root, "nodes"), conflicted)
                    } else {
                        Baseline.refresh(context, s.texts, conflicted)
                    }
                }
            }
            // 扫描/解析耗时也进流水账：vivo 那类 ROM 看不到 logcat，但不代表不想知道
            // 「进去要等多久」。这两个数字就是数据页上那行小字。
            Diagnostics.append(
                "reload(silent=$silent) 扫描 ${s.scanMs}ms · 解析 ${s.parseMs}ms" +
                    if (s.cached) "（缓存命中）"
                    else "（内核 ${s.parseNativeMs}ms · Rust ${s.parseCoreMs}ms = 读 ${s.parseCoreReadMs} + 解析 ${s.parseCoreParseMs}）",
            )
            Diagnostics.append(
                "  · ${s.nodes.size} 节点 · ${s.conflicts.size} 副本",
            )
        }
    }

    // ── 目标的三个动作：**一份实现，两处使用**（复习页 / 知识库页）──
    //
    // 原来只有知识库页接了增删、复习页只接了切换，逻辑散在各自的调用点里。
    // 现在统一在这里，两个页面的入口都指向同一份，不会再出现
    // 「一处能建、另一处看不见」这种分裂。
    val switchGoal: (String?) -> Unit = { id ->
        AppPrefs.setReviewGoal(context, id)
        goalId = id
        // S239 修的分叉，S247 照样需要：Agent 补节点认的是 goals.json 的 active，
        // 不是这个本地偏好。只写偏好会留下「用户切到 A、AI 还在按 B 补」——
        // 面板里点哪行、AI 就按哪行，靠的就是这里把两份状态一起写。
        runCatching { CoreOps.setGoalActive(KnowledgeStore.nodesDir(context), id) }
    }

    // 同步执行：读-改-写一份几十 KB 的 goals.json，为它开协程反而拿不到异常
    val createGoal: (String) -> Unit = { title ->
        CoreOps.goalCreate(KnowledgeStore.nodesDir(context), title)
        reload()
    }

    val deleteGoal: (String) -> Unit = { id ->
        CoreOps.goalDelete(KnowledgeStore.nodesDir(context), id)
        // 删掉的正好是当前目标：本地偏好也得清，否则复习页会指向一个不存在的 id
        if (goalId == id) {
            AppPrefs.setReviewGoal(context, null)
            goalId = null
        }
        reload()
    }

    // 改名只动 goals.json 里的 title：active 按 id 引用、本地偏好存的也是 id，
    // 不用清、不用重选。reload 之后脑图 / 复习 / 知识库三处显示的名字一起更新。
    val renameGoal: (String, String) -> Unit = { id, title ->
        CoreOps.goalRename(KnowledgeStore.nodesDir(context), id, title)
        reload()
    }

    /**
     * 自动重扫：进知识库页、以及 App 回到前台时各来一次。
     *
     * **为什么必须有**：微力同步是在 App 之外往 `nodes/` 里塞文件的，我们**没有文件监听**。
     * 真机实测踩到——副本已经躺在磁盘上了，收件箱还是空的，必须手动点一次「重新读取」；
     * 而用户从界面上看不出「该点一下」。同一个缺口在电脑端 Web 数据页也一样。
     *
     * 代价可控：真机 537 个节点一次全量扫是 **111ms 扫描 + 215ms 解析**，
     * 且是后台静默的。1.5 秒节流挡住「进页面」与「回前台」同时触发的那一次重复。
     */
    fun reloadIfStale() {
        // 首次加载还没完成（`snapshot` 为 null）就别插队——首页那一次会把它填上。
        // 否则启动时会扫两遍，同一份 537 个节点付两次解析。
        if (snapshot == null) return
        if (System.currentTimeMillis() - lastReloadAt < RELOAD_THROTTLE_MS) return
        reload(silent = true)
    }

    var migrateMsg by remember { mutableStateOf<String?>(null) }
    var showConflicts by remember { mutableStateOf(false) }
    // S247：目标面板重新由入口直接弹出（showGoals 声明在 askManageGoals 那一块）。

    /* ── 退出前确认（S33） ── */
    //
    // 不做成弹窗/抽屉，而是「再按一次」：从首页退出是**高频且低后果意图**的动作，
    // 用一个要点按钮才能消掉的面板去拦它，等于每次退出都多一次点击 + 一次视觉打断。
    // 「再按一次」本身就是二次确认，而且不占屏幕、不需要被关掉。
    //
    // 这一层是**最外层**的 BackHandler：抽屉/冲突页先注册、后注册的优先，
    // 所以它们开着时返回键仍然是「关掉它」，落不到这里。
    // 全局撤销（S41）：任何页面都能 offer 一个可撤销动作，条子挂在这一层。
    // M3 重构后它是一个真 SnackbarHostState：带 action 的条子留到用户点「撤销」或关掉
    // （M3 规定带 action 的不该自动消失），无 action 的 4 秒自己走。两条共用一个 host，
    // 所以不再需要手写偏移把两条错开——M3 本来就规定一次只一条。
    val undo = rememberUndoController()

    var exitConfirm by remember { mutableStateOf(AppPrefs.exitConfirm(context)) }
    // 上一次「架起来」的时刻。**故意用普通数组而不是 State**：
    // 返回键可能连按两下而中间没有一次重组（真机上少见，但连点/长按自动重复会出现），
    // 读 State 会读到旧值，于是两次都被当成「第一次」。这里要的是立即生效的读写。
    val lastBackAt = remember { longArrayOf(0L) }
    val act = remember(context) { context.findActivity() }
    BackHandler(enabled = exitConfirm) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackAt[0] in 1..2_000) {
            act?.finish()
        } else {
            lastBackAt[0] = now
            // M3 重构：「再按一次退出」从自绘 Surface 换成真 snackbar（undo.notify）。
            // 好处是它和撤销条共用一个 host，天然满足 M3「一次只一条、连续的排队」——
            // 原来两条同时出现要靠手写偏移错开叠放，用户得分开读，还各自占一截屏幕。
            undo.notify("再按一次退出")
            Haptics.tick(context)
        }
    }

    /**
     * 拿到「所有文件访问」权限后，把旧数据搬到公共目录（只复制不删除）。
     *
     * 放在 `reload()` **之前**：搬完再扫，一次就扫到正确位置，不会先显示私有目录那份。
     * 这是唯一会「因为换目录而重新扫描」的地方。
     */
    suspend fun migrateIfNeeded() {
        // S24：先把目录结构摆正（老布局 → repos/default）。公共/私有都适用，
        // 所以放在权限判断**之前**——私有目录里的老数据同样需要整理。
        val layoutMsg = withContext(Dispatchers.IO) { LibraryRoot.ensureLayout(context) }
        if (layoutMsg != null) migrateMsg = layoutMsg
        if (!LibraryRoot.hasAccess(context)) return
        // 先给一句话再动手：模拟器上写 /sdcard 是 0.5 秒/文件，537 个要三分钟多
        // （真机快得多，但也没理由让人对着「读取中…」猜）。
        // 不给精确进度是刻意的：537 次回调会频繁触发重组，换来的信息量很小。
        val pending = LibraryRoot.privateNodeCount(context)
        if (pending > 0) migrateMsg = "正在把 $pending 个节点搬到公共目录，别退出…"
        val r = withContext(Dispatchers.IO) { migratePrivateToPublic(context) }
        migrateMsg = when {
            r.failed != null -> "搬运失败：${r.failed}"
            r.copied > 0 -> "已把 ${r.copied} 个节点搬到 ${LibraryRoot.publicRoot()}（旧目录留着当退路）"
            else -> null
        }
    }

    /**
     * 目标粒度迁移（S75）：旧目标（节点档）→ 条目档。
     *
     * **放在搬目录之后**：迁移要读 nodes/ 来知道每个节点有哪些条目，
     * 目录还没定下来就迁，读的是旧位置的文件。
     *
     * 幂等，所以挂在每次启动上（内核那边没东西可迁就直接返回 null，零提示）。
     */
    suspend fun migrateGoalsIfNeeded() {
        val msg = withContext(Dispatchers.IO) {
            runCatching { CoreOps.goalExpandLegacy(KnowledgeStore.nodesDir(context)) }.getOrNull()
        } ?: return
        migrateMsg = listOfNotNull(migrateMsg, msg).joinToString("\n")
    }

    LaunchedEffect(Unit) {
        migrateIfNeeded()
        migrateGoalsIfNeeded()
        reload()
    }

    // 切到知识库页时自动重扫：微力是**在 App 之外**往 nodes/ 里塞文件的，
    // 不主动扫一次，用户看到的就是进页面那一刻的旧快照。
    // 顺手把当前 Tab 记下来——下次打开接着看，不回到脑图。
    LaunchedEffect(Unit) {
        snapshotFlow { screen }.collect { s ->
            AppPrefs.setLastScreen(context, s.name)
            if (s == Screen.DATA) reloadIfStale()
        }
    }

    // 关掉调试模式时如果正停在「手感」页，得退回脑图：那个 Tab 已经不存在了。
    // 单独一个 effect：它跟的是 debug 的变化，不是 screen 的变化。
    LaunchedEffect(debug) {
        if (!debug && screen == Screen.HAPTICS) screen = Screen.BRAIN
    }

    // 回到前台也扫一次：切出去等同步跑完、再切回来，收件箱应该自己长出东西来。
    // 不写在 AppRoot 的 LaunchedEffect 里，是因为「回前台」不是重组事件。
    val view = LocalView.current
    DisposableEffect(view) {
        val owner = view.findViewTreeLifecycleOwner()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reloadIfStale()
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }

    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalUndo provides undo) {
    // 键盘是否弹起：底部导航据此收起（S69）
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(Modifier.fillMaxSize()) {
        // 顶部不再放 tab（S65）：底部导航栏是移动端的通用约定，
        // 而且 5 个 pill 挤在顶部状态栏下面，拇指够不着。
        //
        // **顶部不再在这里留白（S73）**。S69 在这里放了一条固定高度的
        // `Spacer(windowInsetsTopHeight(safeDrawing))`：它解决了「标题别压到摄像头」，
        // 却把内容区整块往下推——滚动时内容最多走到这条线的下边缘，再往上就被裁掉，
        // 用户看到的就是「被通知栏挡住、滚不上去」。
        //
        // 现在改成：内容铺到 y=0，**顶部安全区由各页自己的滚动容器用内边距留**
        // （`contentPadding` / 把 `padding` 放在 `verticalScroll` 之后）。内边距属于
        // 滚动内容，滚上去时会跟着走——静止时第一屏仍在状态栏下方，滚动时能穿过去。
        //
        // 要不要在这里补一层顶部渐隐遮罩？先不补：底色本来就是深的，白色状态栏图标
        // 压在深色内容上仍然读得清；真读不清再加，别一上来就把全屏效果吃掉一半。

        // 内容区自己避让键盘：底部导航栏不动（被键盘盖住是系统行为，不用管）。
        // 输入框在页面里（搜索、对话），不避让就会被键盘吃到底下。
        Box(Modifier.weight(1f).imePadding()) {
            if (showConflicts) {
                ConflictScreen(
                    conflicts = snapshot?.conflicts.orEmpty(),
                    onResolve = { p, d ->
                        // 合并会写盘，必须在 IO 线程
                        withContext(Dispatchers.IO) {
                            ConflictResolver.resolve(context, KnowledgeStore.nodesDir(context), p, d)
                        }
                    },
                    // 关掉冲突页时重扫一次（S253）：这一页里已经合掉的副本在磁盘上没了，
                    // 不重扫的话数据页还挂着旧的「30 份冲突」，再点进去会拿已删除的文件名
                    // 去分析，冒出一排「打不开」。静默刷新，不闪「读取中」。
                    onClose = {
                        showConflicts = false
                        reload(silent = true)
                    },
                    onDone = {
                        showConflicts = false
                        reload()
                    },
                )
            } else HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = pagerScrollEnabled,
            ) { page ->
                when (visibleScreens[page]) {
                Screen.BRAIN -> {
                    val s = snapshot
                    if (s == null) {
                        LoadingBlock(migrateMsg, Modifier.fillMaxSize())
                    } else if (s.nodes.isEmpty()) {
                        Empty()
                    } else {
                        val dir = KnowledgeStore.nodesDir(context)
                        BrainScreen(
                            nodes = s.nodes,
                            // 调试模式解锁「全部」档（4 层 + 微缩字，不裁交叉）
                            debug = debug,
                            // 上次看到的那个节点：关掉再打开应该回到同一张图。
                            // 只在进入时喂一次初值，之后由 BrainScreen 自己维护。
                            goalId = goalId,
                            // 脑图上的目标切换入口（S77）：目标模式改的是这张图的画法，
                            // 入口就得在图上。切换逻辑与复习页/知识库页共用 switchGoal 这一份。
                            goals = snapshot?.goals?.goals.orEmpty(),
                            onSelectGoal = switchGoal,
                            onManageGoals = askManageGoals,
                            startCenter = AppPrefs.lastCenter(context),
                            onCenterChange = { title ->
                                AppPrefs.setLastCenter(context, title)
                                // 最近访问（S173）：脑图中心的每一次变化都是一次「到达」。
                                // 记在这里而不是散在搜索/邻居点击各一处——入口会越加越多，
                                // 只有中心这一个状态是所有入口的共同终点。
                                AppPrefs.recordVisit(context, title)
                            },
                            focus = brainFocus,
                            onFocusConsumed = { brainFocus = null },
                            focusOpenChat = brainOpenChat,
                            onFocusChatConsumed = { brainOpenChat = null },
                            // 抽屉开着 → 锁住顶部分页的手指滑动（见 pagerScrollEnabled）
                            onSheetOpenChange = { brainSheetOpen = it },
                            layers = brainLayers,
                            onLayersChange = { l ->
                                brainLayers = l
                                AppPrefs.setBrainLayers(context, l)
                            },
                            zoom = brainZoom,
                            onZoom = { z ->
                                brainZoom = z
                                AppPrefs.setBrainZoom(context, z)
                            },
                            animSpeed = animSpeed,
                            onAnimSpeedChange = { v ->
                                animSpeed = v
                                AppPrefs.setAnimSpeed(context, v)
                            },
                            active = pager.currentPage == brainIndex,
                            onHandoffToAgent = { title ->
                                agentPrefill = "帮我管理节点「$title」：先用 node.read 读它，" +
                                    "再看有没有结构问题或和别的节点重复。"
                                agentPrefillSend = false
                                // 节点交接不是批量补别名：仍然逐张卡确认
                                agentPrefillAutoAlias = false
                                agentPrefillSeq++
                                scope.launch {
                                    pager.animateScrollToPage(
                                        visibleScreens.indexOf(Screen.AGENT).coerceAtLeast(0),
                                    )
                                }
                            },
                            // 写盘一律切到 IO：主线程做文件 IO 会卡帧，而抽屉正开着动画。
                            // actions 每次重组都重建，代价是几个 lambda 对象——可以忽略。
                            actions = NodeSheetActions(
                                approve = { node ->
                                    // 走 CoreOps：引擎是 rust 就走内核，否则回落 Kotlin。
                                    // 判断只在 CoreOps 里一处，UI 不需要知道有两条路。
                                    val outcome = withContext(Dispatchers.IO) {
                                        CoreOps.approve(dir, node.title)
                                    }
                                    reload()
                                    outcome
                                },
                                replace = { node, footnoteId, text ->
                                    // 与认可同一条门面：引擎是 rust 走内核，否则回落 Kotlin
                                    val outcome = withContext(Dispatchers.IO) {
                                        CoreOps.replace(dir, node.title, footnoteId, text)
                                    }
                                    // 改陈述会动 status（→「你的」）和历史，必须刷新快照，
                                    // 否则脑图上这个节点还是旧颜色
                                    reload()
                                    outcome
                                },
                                listBackups = { node ->
                                    withContext(Dispatchers.IO) { FsUtil.listBackups(dir, node.title) }
                                },
                                restore = { node, b ->
                                    withContext(Dispatchers.IO) { FsUtil.restoreBackup(dir, node.title, b) }
                                    reload()
                                },
                                addEdge = { node, to, type, note ->
                                    val r = withContext(Dispatchers.IO) {
                                        CoreOps.addEdge(dir, node.title, to, type, note)
                                    }
                                    // 加边会改变脑图的连线 → 必须刷新
                                    reload()
                                    r
                                },
                                removeEdge = { node, noteId ->
                                    val r = withContext(Dispatchers.IO) {
                                        CoreOps.removeEdge(dir, node.title, noteId)
                                    }
                                    reload()
                                    r
                                },
                                editEdge = { node, noteId, type, note ->
                                    val r = withContext(Dispatchers.IO) {
                                        CoreOps.editEdge(dir, node.title, noteId, type, note)
                                    }
                                    reload()
                                    r
                                },
                                setGoalWeight = { node, weight ->
                                    // 权重写进 goals.json（内核 goals::set_weight，与 Web 同一份），
                                    // 然后 reload：抽屉里的 chip 和复习队列都跟着快照走
                                    val gid = goalId
                                    if (gid == null) {
                                        ""
                                    } else {
                                        val what = withContext(Dispatchers.IO) {
                                            val w = CoreOps.goalSetWeight(dir, gid, node.title, weight)
                                            // S254：整节点加入先记成待展开（legacy_nodes），
                                            // 写完立刻展开成条目——否则 reload 回来的目标里
                                            // 看不到刚加的节点，chip 又变回「+ 目标」（真机踩过）。
                                            if (weight >= 2) CoreOps.goalExpandLegacy(dir)
                                            w
                                        }
                                        reload()
                                        what
                                    }
                                },
                                setGoalItem = { node, itemId, inGoal ->
                                    // 单条目的目标归属（S75b）。这是粒度下沉后主要的写入路径：
                                    // 抽屉里每一句 / 每条关系说明后面那枚 chip 都走它。
                                    // 写完 reload——chip、脑图淡出、复习队列都跟快照走。
                                    val gid = goalId
                                    if (gid == null) {
                                        ""
                                    } else {
                                        val what = withContext(Dispatchers.IO) {
                                            CoreOps.goalSetItemIn(dir, gid, node.title, itemId, inGoal)
                                        }
                                        reload()
                                        what
                                    }
                                },
                                speak = { node, text, absorbs, question ->
                                    // 口述入正文：与 Web 端 /api/speak 同一个内核实现。
                                    // 问句跟陈述一起落盘（S74）——复习卡折叠态读的就是脚注第一行，
                                    // 事后再补根本补不上（那时已经写完了）。
                                    val r = withContext(Dispatchers.IO) {
                                        CoreOps.speak(dir, node.title, text, absorbs, question)
                                    }
                                    reload()
                                    r
                                },
                                rename = { node, newName ->
                                    val r = withContext(Dispatchers.IO) {
                                        CoreOps.rename(dir, node.title, newName)
                                    }
                                    // 改名会动很多文件（新文件 + 所有指向它的节点），必须重读
                                    reload()
                                    r
                                },
                                // S168：节点对话里执行 Agent 提案后要刷新快照，
                                // 与上面几个写操作同一条规矩（写盘的人负责通知界面）。
                                reload = { reload() },
                            ),
                        )
                    }
                }
                Screen.REVIEW -> {
                    val s = snapshot
                    if (s == null) {
                        LoadingBlock(migrateMsg, Modifier.fillMaxSize())
                    } else ReviewScreen(
                        nodes = s.nodes,
                        onReview = { title, item, rating ->
                            val dir = KnowledgeStore.nodesDir(context)
                            withContext(Dispatchers.IO) { CoreOps.reviewItem(dir, title, item, rating) }
                        },
                        onSnooze = { title, item ->
                            val dir = KnowledgeStore.nodesDir(context)
                            withContext(Dispatchers.IO) { CoreOps.snooze(dir, title, item) }
                        },
                        // 会话结束（完成/中途退出）刷一次：评分写的 srs 要反映到快照。
                        // 会话中途不刷——逐条评分记在本地，磁盘是真相源，中途杀掉也不丢一致性。
                        onSessionEnd = ::reload,
                        goals = s.goals,
                        goalId = goalId,
                        onSwitchGoal = switchGoal,
                        onManageGoals = askManageGoals,
                        // 复习时就地改目标归属（S75）：写盘但**不在这里重扫**——
                        // 重扫会让队列重算、手里的卡可能当场消失。复习页自己先记本地账，
                        // 会话结束（onSessionEnd）才 reload。
                        onSetItemInGoal = { title, itemId, inGoal ->
                            val gid = goalId
                            if (gid == null) "" else withContext(Dispatchers.IO) {
                                CoreOps.goalSetItemIn(
                                    KnowledgeStore.nodesDir(context), gid, title, itemId, inGoal,
                                )
                            }
                        },
                    )
                }
                Screen.DATA -> DataScreen(
                    snapshot = snapshot,
                    loading = loading,
                    onReload = ::reload,
                    migrateMsg = migrateMsg,
                    themeMode = themeMode,
                    onCycleTheme = onCycleTheme,
                    handedness = handedness,
                    onCycleHandedness = onCycleHandedness,
                    debug = debug,
                    onToggleDebug = { on ->
                        debug = on
                        AppPrefs.setDebug(context, on)
                    },
                    exitConfirm = exitConfirm,
                    onToggleExitConfirm = { on ->
                        AppPrefs.setExitConfirm(context, on)
                        exitConfirm = on
                        // 关掉时立刻撤回已经架着的那次「再按一次」，否则要等它自己走才失效
                        if (!on) undo.dismiss()
                    },
                    // 用户去系统设置开完权限切回来：搬一次再重扫，不然界面还停在旧路径
                    onAccessGranted = {
                        scope.launch {
                            migrateIfNeeded()
                            reload()
                        }
                    },
                    onOpenConflicts = { showConflicts = true },
                    // S256：提取搬进 Agent。按钮还在这里（用户习惯在这儿找），
                    // 点下去开**一段新会话**并当场开跑——不占用正在跑的那一段。
                    onExtractViaAgent = { names ->
                        if (names.isEmpty()) return@DataScreen
                        com.qql2.condense.chat.AgentChat.newSession()
                        agentPrefill = buildString {
                            append("把下面这几篇材料用 extract 技能提取进库：")
                            append(names.joinToString("、")).append("\n")
                            append("做法：先 extract.list 核对材料名（逐字复制，不要自己编），")
                            append("每篇 extract.read(material=…, from=0) 读完 → extract.stage 暂存 → ")
                            append("读完调 extract.apply 提交。落盘之后会自动跑一次比对。")
                        }
                        agentPrefillSend = true
                        agentPrefillAutoAlias = false
                        agentPrefillSeq++
                        scope.launch {
                            pager.animateScrollToPage(
                                visibleScreens.indexOf(Screen.AGENT).coerceAtLeast(0),
                            )
                        }
                    },
                    // 多库切换：切完立刻重扫（快照、目标、冲突都跟着换库）
                    libraries = LibraryRoot.libraries(context),
                    currentLibrary = LibraryRoot.root(context),
                    onCreateLibrary = { name ->
                        // 建目录 + 切过去 + 重扫。名字校验在 LibraryRoot.create 里（抛异常给弹窗显示）。
                        // 同步执行：建一个空目录是毫秒级，为它开协程反而拿不到异常。
                        val root = LibraryRoot.create(context, name)
                        AppPrefs.setLibraryPath(context, root.absolutePath)
                        reload()
                    },
                    goals = snapshot?.goals ?: com.qql2.condense.data.GoalsFile.EMPTY,
                    currentGoalId = goalId,
                    onManageGoals = askManageGoals,
                    onSwitchLibrary = { dir ->
                        // 换库前把正在跑的提取停掉：那一炉读的是**旧库**的原材料，
                        // 结果会写进新库，是「串库」——比停掉糟得多。
                        // 这是 S59 之后唯一还需要主动停提取的地方（另一处是用户点停止）。
                        if (ExtractRunner.running()) ExtractRunner.stop()
                        AppPrefs.setLibraryPath(context, dir.absolutePath)
                        reload()
                    },
                    // 改名改的是**目录名**（库的身份就是目录）：改完重扫，列表与路径一起更新
                    onRenameLibrary = { dir, newName ->
                        LibraryRoot.rename(context, dir, newName)
                        reload()
                    },
                    onOpenNode = { title ->
                        // 先记请求再切页：切过去那一刻 BrainScreen 可能还没重组，
                        // 反过来的话请求会在「还没有 BrainScreen」的时候被丢掉。
                        brainFocus = title
                        screen = Screen.BRAIN
                    },
                )
                Screen.QUALITY -> QualityScreen(
                    nodesDir = KnowledgeStore.nodesDir(context),
                    nodes = snapshot?.nodes.orEmpty(),
                    // 与数据页同一个跳法：先记请求再切页，否则切过去时 BrainScreen
                    // 还没重组，请求会被丢掉。
                    onOpenNode = { title ->
                        brainFocus = title
                        screen = Screen.BRAIN
                    },
                    // 质检台 → Agent（S203）：带任务过去并当场开跑。
                    // 先写请求再切页，和上面两条交接同一条纪律。
                    onAskAgent = { task ->
                        agentPrefill = task
                        agentPrefillSend = true
                        // S238：这一路就是「一键补全」——用户点这一下等于授权整库补别名，
                        // 别再让他对着每一批 60 个点一次确认。
                        agentPrefillAutoAlias = true
                        agentPrefillSeq++
                        scope.launch {
                            pager.animateScrollToPage(
                                visibleScreens.indexOf(Screen.AGENT).coerceAtLeast(0),
                            )
                        }
                    },
                )
                // Agent 工作台（S120）。它拿的是**同一份内存快照**：
                // 让 Agent 自己重扫一遍库既慢，又会出现"它看到的和屏幕上的不是一份"。
                // 写完之后 reload()，两边一起更新。
                Screen.AGENT -> AgentScreen(
                    nodes = snapshot?.nodes.orEmpty(),
                    libraryRoot = LibraryRoot.root(context),
                    nodesDir = KnowledgeStore.nodesDir(context),
                    libraryLabel = LibraryRoot.libraries(context)
                        .firstOrNull { it.root == LibraryRoot.root(context) }?.label ?: "默认",
                    onReload = { reload() },
                    prefill = agentPrefill,
                    prefillSeq = agentPrefillSeq,
                    prefillSend = agentPrefillSend,
                    prefillAutoAlias = agentPrefillAutoAlias,
                    onPrefillSent = {
                        agentPrefillSend = false
                        // S238：授权只对这一次交接有效，跑完就清——否则下一次随便发起的
                        // 对话会继承「alias.set 可以不确认」这条豁免。
                        agentPrefillAutoAlias = false
                        // S241：交接内容也清掉。只清 send 不清内容的话，页面被回收重建时
                        // 同一个 prefillSeq 会重放，把用户已经删掉的输入框文字又填回去。
                        agentPrefill = null
                    },
                    // 历史里的节点对话 → 回脑图，**并把抽屉开到「对话」屏**。
                    // 只定位不开抽屉的话，用户点了一段对话却只看到一个选中的节点，会以为点错了。
                    onOpenNodeChat = { title ->
                        brainOpenChat = title
                        screen = Screen.BRAIN
                    },
                    // 起草的目标建出来了（S248）：内核已把它设成 active，这里把手机侧
                    // 的 prefs 与快照一起切过去——只写内核的话，界面还停在旧目标上。
                    onGoalCreated = { id -> switchGoal(id) },
                )
                Screen.HAPTICS -> HapticsLab(onReload = { reload() })
                }
            }
        }

        // 目标管理（S247）：三个入口共用这一份面板，渲染在页面之外——
        // 从知识库 / 复习 / 脑图哪一页点「管理」，弹出来的都是同一个 GoalsSheet。
        // 不放进 Agent 对话：这是纯本机配置，没有模型判断参与。
        val goalsSnap = snapshot
        if (showGoals && goalsSnap != null) {
            GoalsSheet(
                goals = goalsSnap.goals.goals,
                // 细粒度起草要读正文（S158）；粗起草只认标题
                nodes = goalsSnap.nodes,
                currentGoalId = goalId,
                onSwitch = switchGoal,
                onCreate = createGoal,
                onRename = renameGoal,
                onDelete = deleteGoal,
                onReload = { reload() },
                onDismiss = { showGoals = false },
            )
        }

        // 底部导航（S65 / S74 自绘）。
        // 顶部那排 pill 的问题是——它挤在状态栏下面，单手拿手机时拇指根本够不着，
        // 而切页恰恰是最高频的动作。
        // 键盘弹起时收起底部导航（S69）。
        //
        // 它是**导航**，不是输入的一部分：打字时它既用不上，又会被系统顶到键盘上方
        // 变成一条空黑带（不同 ROM 表现不一致，用户在自己的机器上就看到了这条）。
        // 收起之后输入区直接贴住键盘，屏幕也省下一整条给正文。
        AnimatedVisibility(
            visible = !imeVisible,
            // 透明度走 effects（不回弹），位移走 spatial（有回弹）——M3 的分工。
            enter = fadeIn(Motion.fastEffects()) +
                slideInVertically(Motion.baseSpatial()) { it },
            exit = fadeOut(Motion.fastEffects()) +
                slideOutVertically(Motion.baseSpatial()) { it },
        ) {
            CondenseNavBar(
                tabs = visibleScreens,
                current = { screen },
                onSelect = { tab ->
                    // 只改 screen：滚动统一由上面那个 LaunchedEffect 做。
                    // 两个入口各自 animate 会互相打断，而且都绕过 scrollingByCode。
                    if (tab != screen) screen = tab
                },
            )
        }
    }

    // 全局反馈条（S41 / 改到顶部）：撤销与「再按一次退出」共用这一个 SnackbarHost。
    //
    // 2026-12-16 实测（真机 RMX3357）：底部是全屏**操作最密**的一条——脑图页的
    // 「下一个候选」主按钮、底部导航、冲突页的「取消/合并」条都贴底；提示条放底部
    // 不是挡住主按钮就是被抬到半空。顶部只有一排目标筛选/标题，误触成本低得多。
    // 贴顶但让出状态栏 + 一排标题/筛选胶囊的高度（56dp，M3 top app bar 同高）——
    // 实测直接贴状态栏会压住脑图顶上的「全部 / 了解即可 / 管理」那排按钮。
    UndoHost(
        controller = undo,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 56.dp),
    )

    }
    }
}

@Composable
private fun Empty() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "还没有数据，去「知识库」页看看怎么推进来",
            style = Ty.caption(),
            modifier = Modifier.padding(Sp.xl),
        )
    }
}

/**
 * 从 Compose 拿到的 Context 往上找 Activity（S33）。
 *
 * 不能直接 `context as? Activity`：Activity 里套了主题包装时拿到的是
 * `ContextThemeWrapper`，那个转换会静默失败——表现就是「点了没反应」，
 * 而日志里什么都没有。退出一类动作最怕这种静默失败。
 */
private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
