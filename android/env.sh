# 安卓开发环境（本机专用路径，换机器要改）
#
# 为什么需要这个文件：这台机器上 brew 装不上 JDK/SDK（写不进 /usr/local），
# JDK 是手动解压到 ~/.jdks、SDK 是手动下载 zip 解压的。
# 所以 JAVA_HOME / ANDROID_HOME 必须显式设——gradle 的启动脚本会先找 JVM，
# 找不到就直接退出，连 gradle.properties 都还没读。
#
# 用法：source android/env.sh && ./gradlew assembleDebug

export JAVA_HOME="$HOME/.jdks/jdk-21.0.13+9/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"

# gradle 本体也是手动解压的（wrapper 生成之后就只用 ./gradlew）
export GRADLE_BIN="$HOME/.gradle-dist/gradle-9.8.2/bin/gradle"
