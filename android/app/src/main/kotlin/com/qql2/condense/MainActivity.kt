package com.qql2.condense

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qql2.condense.ui.DataScreen
import com.qql2.condense.ui.HapticsLab

/**
 * 入口。
 *
 * 两屏，切换靠顶部分段控件：
 * - **知识库**（S1）：本地 md → 内存模型。证明「手机能独立读自己的知识库」。
 * - **手感**（S0）：触感 + 跟手 + 回弹的实验室，S2 做脑图前的基准。
 *
 * 为什么现在还留着实验室：脑图的手势（抽屉三档、飞行、来路光晕）全部建立在
 * 「跟手不飘、弹簧不抖、触感能分辨」之上。这两件事一旦混在一起做，出问题就分不清
 * 是布局算法错还是渲染路径错。留着它当基准台，后面每次调手势都能回来对照。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    AppRoot()
                }
            }
        }
    }
}

private enum class Screen(val label: String) {
    DATA("知识库"),
    HAPTICS("手感"),
}

@Composable
private fun AppRoot() {
    var screen by remember { mutableStateOf(Screen.DATA) }
    Column(Modifier.fillMaxSize()) {
        // 状态栏 inset 由这个顶栏负责，各屏只处理导航栏 —— 两处都加会变成双倍留白
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Screen.entries.forEach { s ->
                val on = s == screen
                Box(
                    Modifier
                        .background(
                            if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(999.dp),
                        )
                        .clickable { screen = s }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        s.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (screen) {
                Screen.DATA -> DataScreen()
                Screen.HAPTICS -> HapticsLab()
            }
        }
    }
}
