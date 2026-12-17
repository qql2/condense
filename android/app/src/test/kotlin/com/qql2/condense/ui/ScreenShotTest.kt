package com.qql2.condense.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.NodeStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 截图测试（A 方案）：在 JVM 上把真实 Compose 界面画成 PNG，不需要模拟器/真机。
 *
 * 跑法：
 * ```
 * ./gradlew :app:recordRoborazziDebug          # 重新生成基线图
 * ./gradlew :app:compareRoborazziDebug         # 与基线比，样式漂了就失败
 * ```
 * 产物在 `app/build/outputs/roborazzi/`。
 *
 * 边界（必须说清，否则会误以为"测过了"）：
 *  - Robolectric 里 `System.loadLibrary("condense_android")` 必然失败，[com.qql2.condense.core.CoreBridge]
 *    走 runCatching 降级，内核接口一律返回 null。所以这里只验**布局与样式**，
 *    不验内核数据链路；界面需要的数据全部由本文件喂假数据。
 *  - 真机上的字体度量、动态取色、系统栏 inset 与这里不完全一致，做像素级门禁前先看一眼图。
 *
 * 尺寸取 411×891dp（Pixel 类机型常见视口），与用户日常使用的手机端一致。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenShotTest {

    @get:Rule
    val compose = createComposeRule()

    /** 一份够看的假节点集：三种状态各来一点，边指向已存在的节点（不然布局会画成孤岛）。 */
    private val sampleNodes: List<CondenseNode> = listOf(
        CondenseNode(
            title = "条件收敛",
            status = NodeStatus.FORMAL,
            aliases = listOf("Conditional Convergence"),
            edges = listOf(
                Edge(type = "前置", to = "级数"),
                Edge(type = "对比", to = "绝对收敛"),
            ),
        ),
        CondenseNode(title = "绝对收敛", status = NodeStatus.YOURS),
        CondenseNode(title = "级数", status = NodeStatus.FORMAL),
        CondenseNode(title = "比值判别法", status = NodeStatus.CANDIDATE),
        CondenseNode(title = "交错级数", status = NodeStatus.UNKNOWN),
    )

    @Test
    fun brain_light() {
        compose.setContent {
            CondenseTheme(mode = ThemeMode.LIGHT, dynamicColor = false) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BrainScreen(nodes = sampleNodes)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(filePath = "src/test/screenshots/brain-light.png")
    }

    @Test
    fun brain_dark() {
        compose.setContent {
            CondenseTheme(mode = ThemeMode.DARK, dynamicColor = false) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BrainScreen(nodes = sampleNodes)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(filePath = "src/test/screenshots/brain-dark.png")
    }

    @Test
    fun data_light_empty() {
        compose.setContent {
            CondenseTheme(mode = ThemeMode.LIGHT, dynamicColor = false) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DataScreen(
                        snapshot = null,
                        loading = false,
                        onReload = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(filePath = "src/test/screenshots/data-light.png")
    }
}
