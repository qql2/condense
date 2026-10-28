import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    // AGP 9.0 起内置 Kotlin 支持，不再需要 org.jetbrains.kotlin.android
    // （加了反而报错：The 'org.jetbrains.kotlin.android' plugin is no longer required since AGP 9.0）
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 真实语料对账用的节点目录。不把 500+ 个 md 塞进 git，靠参数传：
//   ./gradlew :app:testDebugUnitTest -Pcorpus.dir=/path/to/data/repos/xreal-dev
// 没传时对账测试会 skip（JUnit 记 skipped，不是 passed——不能假装测过）。
val corpusDir: String? =
    providers.gradleProperty("corpus.dir").orNull
        ?: providers.environmentVariable("CONDENSE_CORPUS").orNull

android {
    namespace = "com.qql2.condense"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.qql2.condense"
        // minSdk 26：Compose 1.12 要求 23+，但 26(Android 8) 以上才覆盖到 95%+ 且有完整
        // 的后台/通知行为。触感的高级能力（envelope）到 API 36 才有，一律运行时分派。
        minSdk = 26
        // targetSdk 36：Google Play 2026-08-31 起新包必须 ≥ 36
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            // 首版不上架，先不折腾混淆；真机验证用 debug 就够
            isMinifyEnabled = false
        }
    }

    testOptions {
        // all 的参数是 (Test) -> Unit，接收者是参数不是 this，所以用 it
        unitTests.all {
            // 把语料目录透传进测试 JVM（gradle 命令行的 -D 到不了测试进程，必须显式设）
            if (!corpusDir.isNullOrBlank()) it.systemProperty("corpus.dir", corpusDir)
            // 共享 fixture：与 Rust 侧 tests/fixtures 是同一批文件（同一份 md，两边都跑往返）
            it.systemProperty(
                "fixtures.dir",
                rootProject.file("../tests/fixtures").absolutePath,
            )
            it.testLogging {
                // 让 println 里的对账统计出现在控制台，不然「绿了」看不出跑了多少
                showStandardStreams = true
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
