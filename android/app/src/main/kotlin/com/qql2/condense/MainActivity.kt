package com.qql2.condense

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.qql2.condense.ui.HapticsLab

/**
 * 入口。首版只有一件事：验证这个技术栈的手感（触感 + 动效）是不是我们要的。
 *
 * 为什么第一屏不是脑图：脑图依赖 md 解析、布局算法、邻域裁剪，链路太长，
 * 出问题时分不清是「渲染慢」还是「数据层慢」。先用一个 200 行的手感实验室把
 * 「Compose 能不能做到丝滑 + 触感对不对」这件事单独验掉，后面才有基准。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    HapticsLab()
                }
            }
        }
    }
}
