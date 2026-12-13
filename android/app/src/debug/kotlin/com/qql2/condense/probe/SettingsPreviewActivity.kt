package com.qql2.condense.probe

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.ui.CondenseTheme
import com.qql2.condense.ui.SettingsDialog
import com.qql2.condense.ui.ThemeMode

/**
 * 把「模型设置」对话框单独渲染出来（S233，只在 debug 包）。
 *
 * 为什么需要：预设芯片的排版（三个 FilterChip 在 360dp 宽的手机上会不会被裁掉半个、
 * 会不会挤成两行把输入框顶出去）没法靠单测证明。而真实入口要「数据页 → 设置」点两下，
 * 那是在动用户的手机。这里直接渲染**同一个** [SettingsDialog] 组件，
 * `uiautomator dump` 读到的就是真实布局树（含每个节点的 bounds）。
 *
 * 它不能替代真实入口的验证（入口本身是否可点、参数是否传对），
 * 但能把「组件自身排版」这一半钉死。
 *
 *   adb shell am start -n com.qql2.condense/.probe.SettingsPreviewActivity
 *   adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml
 */
class SettingsPreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CondenseTheme(ThemeMode.SYSTEM) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    SettingsDialog(
                        cfg = ChatConfig(
                            endpoint = ChatSettings.DEFAULT_ENDPOINT,
                            apiKey = "",
                            model = ChatSettings.DEFAULT_MODEL,
                        ),
                        onDismiss = { finish() },
                        onSave = { finish() },
                    )
                }
            }
        }
    }
}
