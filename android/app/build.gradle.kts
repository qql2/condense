import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    // AGP 9.0 起内置 Kotlin 支持，不再需要 org.jetbrains.kotlin.android
    // （加了反而报错：The 'org.jetbrains.kotlin.android' plugin is no longer required since AGP 9.0）
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // 截图测试（A 方案）：Roborazzi 提供 recordRoborazziDebug / compareRoborazziDebug 任务
    alias(libs.plugins.roborazzi)
}

// 真实语料对账用的节点目录。不把 500+ 个 md 塞进 git，靠参数传：
//   ./gradlew :app:testDebugUnitTest -Pcorpus.dir=/path/to/data/repos/xreal-dev
// 没传时对账测试会 skip（JUnit 记 skipped，不是 passed——不能假装测过）。
val corpusDir: String? =
    providers.gradleProperty("corpus.dir").orNull
        ?: providers.environmentVariable("CONDENSE_CORPUS").orNull

android {
    namespace = "com.qql2.condense"
    // compileSdk 37.2：Compose 1.13.1（ui-android / foundation 等）硬要求「编译 against ≥ 37.1」，
    // 停在 37.0 会在 mergeDebugJavaResource 直接失败。AGP 9.4.1 用 compileSdkMinor 表达小版本。
    // 这不是 targetSdk 行为变更，只是让编译器看得见新 API。
    compileSdk = 37
    compileSdkMinor = 2

    // ── 签名：仓库内固定一份 **debug** keystore（S180）──
    //
    // 为什么：Android 的覆盖安装要求「同包名 + 同签名」。默认 debug keystore 是
    // 每台机器、每个 CI runner 各自生成的，谁编的包签名都不一样——于是每次换机器
    // 编出来的包装不上去（INSTALL_FAILED_UPDATE_INCOMPATIBLE），只能卸载重装：
    // 私有数据丢、还要手动点安装器。
    //
    // 把开发用的 keystore 放进仓库，任何机器 `assembleDebug` 出来的都是**同一个身份**，
    // `adb install -r` 从此可以静默覆盖（同包同签，系统不再问）。
    //
    // 边界必须写清：
    //  - 这是 **debug 身份**，密码公开；不能拿它给正式分发签名（谁都能签出"你的"更新）。
    //    真正对外发版要另建 release keystore，密码只进密码管理器 + CI Secrets。
    //  - 已装的旧包（换签名之前编的）仍然只能卸载重装一次；换完之后就一直是它。
    signingConfigs {
        create("devFixed") {
            storeFile = rootProject.file("keystore/condense-debug.jks")
            storePassword = "condense-debug"
            keyAlias = "condense-debug"
            keyPassword = "condense-debug"
        }
    }

    defaultConfig {
        // 测试包名后缀：`-PappIdSuffix=m3` → com.qql2.condense.m3
        //
        // S180 之后**默认不带后缀**：开发签名固定成仓库里那一份，和手机上装的包
        // 同包同签，`adb install -r` 直接覆盖、数据保留、不用手点。
        // 后缀只留给"同一台机要同时装两个版本对照"的场合（那时会多一个图标，用完删掉）。
        applicationId = "com.qql2.condense" +
            ((project.findProperty("appIdSuffix") as String?)?.let { ".$it" } ?: "")
        // minSdk 26：Compose 1.12 要求 23+，但 26(Android 8) 以上才覆盖到 95%+ 且有完整
        // 的后台/通知行为。触感的高级能力（envelope）到 API 36 才有，一律运行时分派。
        minSdk = 26
        // targetSdk 36：Google Play 2026-08-31 起新包必须 ≥ 36
        targetSdk = 36
        // 版本号分两件事（S61）：
        //
        // **versionCode 给系统看**：必须是单调递增的正整数，覆盖安装时降级会直接失败。
        // 所以用「分钟级时间戳」而不是提交数——每次构建都必然推进，回退提交也不会变小。
        // （2026 年的分钟数约 2900 万，离 21 亿的上限还远。）
        //
        // **versionName 给人看**：跟着 git 提交数走，一眼能对上「这是第几次提交的构建」。
        // 工作区有未提交改动就带 `+`：那说明代码比这个版本号新，别被它骗了。
        //
        // 也可以用 -PappVersionCode / -PappVersionName 覆盖（发布包要固定版本号时）。
        versionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull()
            ?: ((System.currentTimeMillis() / 60_000L).toInt())
        versionName = (project.findProperty("appVersionName") as String?)
            ?: runCatching {
                // 提交数。这台机器上 `git rev-list --count HEAD` 在 Gradle exec 里
                // 偶尔吐**空串**——不是报错，runCatching 接不住，versionName 就成了
                // "0.1."。更新功能要靠它跟远端比大小（见 update/UpdateCenter），
                // 所以这个坑必须填：空了就换 `git log --format=%H` 数行，
                // 同一条信息的两种问法，一条被吞还有另一条。
                fun gitOutput(vararg cmd: String): String = providers.exec {
                    workingDir = file("../")
                    commandLine(*cmd)
                }.standardOutput.asText.get().trim()
                val count = gitOutput("git", "rev-list", "--count", "HEAD")
                    .takeIf { it.isNotEmpty() }
                    ?: gitOutput("git", "log", "--format=%H")
                        .lines().count { it.isNotBlank() }.toString()
                val dirty = providers.exec {
                    workingDir = file("../")
                    commandLine("git", "status", "--porcelain")
                }.standardOutput.asText.get().trim().isNotEmpty()
                "0.1.$count" + if (dirty) "+" else ""
            }.getOrDefault("0.1.0")
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        // 开发构建统一用仓库里的那份签名：同包同签 → adb install -r 静默覆盖
        debug {
            signingConfig = signingConfigs.getByName("devFixed")
        }
        release {
            // 首版不上架，先不折腾混淆；真机验证用 debug 就够
            isMinifyEnabled = false
            // 但**签名必须同一份**：否则 release 装不上去（覆盖安装只认同包同签）
            signingConfig = signingConfigs.getByName("devFixed")
        }
    }

    testOptions {
        // 截图测试（A 方案）要在 JVM 里读到真实的 res/ 资源（主题、字体、图标），
        // 不开这个 Robolectric 只能拿到空资源，截出来的图跟线上不是一回事。
        unitTests.isIncludeAndroidResources = true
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
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    // 截图测试（A 方案）：Robolectric 跑 Android 运行时 + Roborazzi 出 PNG。
    // 澄清一句：它验证的是**布局与样式**（Compose 画出来的像素），
    // 不验证 native 内核——Robolectric 里 System.loadLibrary 会失败，
    // CoreBridge 走 runCatching 降级路径，所以内核相关数据一律由测试自己喂假数据。
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    // Compose 测试需要宿主 Activity，只在 debug 变体的 manifest 里补一个空的（release 不受影响）
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

/**
 * 内核唯一性守卫（S12-6）。
 *
 * S12 整个过程里，同一件事被写两遍的地方一再重新长出来：三路合并、提示词拼接、
 * 提取解析、冲突副本命名、「已提取」判据。每搬走一块，过几轮又会有人在 Kotlin 里
 * 重写一遍——因为那边调起来更快、不用编 .so。
 *
 * 这条守卫把「已经搬进内核、Kotlin 不许再有」的名单钉在构建里。命中就失败，并打印
 * 命中行。**名单只增不减**：往这里加一条，代表又有一块搬完了。
 *
 * 只看代码、不看注释：搬走的原因往往要写在注释里，注释里出现这些词是正常的。
 * 判据是「有没有声明/调用」，不是「有没有提到」。
 */
val kernelOnlyGuards: List<Pair<String, Regex>> = listOf(
    "三路合并" to Regex("""\b(object|class)\s+ThreeWayMerge\b|fun\s+merge(ThreeWay|Nodes)\s*\("""),
    "提取落盘解析" to Regex("""fun\s+applyExtraction\s*\("""),
    "提示词拼接" to Regex("""fun\s+buildExtractPrompt\s*\("""),
    "「已提取」标记文件" to Regex("""raw/\.extracted"""),
    "冲突副本命名规则" to Regex("""fun\s+baseNameOf\s*\("""),
)

val guardKernelOnly = tasks.register("guardKernelOnly") {
    group = "verification"
    description = "已搬进内核的逻辑不许在 Kotlin 里重新长出来（S12-6）"
    val srcDir = layout.projectDirectory.dir("src/main/kotlin")
    val guards = kernelOnlyGuards
    inputs.dir(srcDir)
    doLast {
        val hits = mutableListOf<String>()
        srcDir.asFile.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sorted()
            .forEach { f ->
                f.readLines().forEachIndexed { idx, raw ->
                    val code = raw.trim()
                    // 整行注释跳过（KDoc 的 * 行、// 行）。块注释中间的代码极少，
                    // 真被误报时把那一行写清楚即可——宁可偶尔误报，不要漏报。
                    if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                        return@forEachIndexed
                    }
                    guards.forEach { (what, re) ->
                        if (re.containsMatchIn(raw)) {
                            hits += "${f.relativeTo(srcDir.asFile)}:${idx + 1}  [$what]  ${code.take(100)}"
                        }
                    }
                }
            }
        if (hits.isNotEmpty()) {
            throw GradleException(
                "发现已搬进内核的实现又在 Kotlin 里出现（S12-6 的判据是一份内核）：\n" +
                    hits.joinToString("\n") +
                    "\n\n要么删掉它改调内核，要么说明为什么内核做不了。",
            )
        }
    }
}

// 挂到 check：编译前先过守卫，不让第二份实现进 APK
tasks.named("check") { dependsOn(guardKernelOnly) }
