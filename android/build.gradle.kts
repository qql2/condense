// 根构建脚本：只声明插件，不 apply（各 module 自己 apply）
plugins {
    alias(libs.plugins.android.application) apply false
    // kotlin.android 不声明：AGP 9 自带（见 app/build.gradle.kts 的注释）
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
