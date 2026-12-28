# 安卓开发环境（本机专用路径，换机器要改）
#
# 为什么需要这个文件：这台机器上 brew 装不上 JDK/SDK（写不进 /usr/local），
# JDK 是手动解压到 ~/.jdks、SDK 是手动下载 zip 解压的。
# 所以 JAVA_HOME / ANDROID_HOME 必须显式设——gradle 的启动脚本会先找 JVM，
# 找不到就直接退出，连 gradle.properties 都还没读。
#
# 用法：source android/env.sh && ./gradlew assembleDebug

# 本机工具链定位（S272）。已设的优先，没设才按平台猜。
#
# 原来这里写死 macOS 两条路径（$HOME/.jdks/*/Contents/Home、~/Library/Android/sdk）：
# 在 Windows 上 source 完 JAVA_HOME 指向一个不存在的目录，
# check-signature.sh 当场停在「找不到 apksigner」——脚本没写错，是这份环境不认平台。
#
# 只做「没设/不可用才探测」：CI 里 Actions 预设的 JAVA_HOME、ANDROID_HOME 不会被抢，
# 手动 export 过的人也不会被覆盖。要固定用某一套，前置变量即可：
#   JAVA_HOME=... ANDROID_HOME=... source android/env.sh
#
# 判据不是「变量有没有值」，而是「这值能不能用」：JAVA_HOME 要有 bin/keytool，
# ANDROID_HOME 要有 build-tools/——只剩一个空壳变量比没设更难查。

_env_pick() {
    for c in "$@"; do
        [ -n "$c" ] && [ -d "$c" ] && { printf '%s' "$c"; return 0; }
    done
    return 1
}

# Windows 的 JDK 里是 keytool.exe，NTFS 上没有执行位，`-x bin/keytool` 永远为假。
# 判据错了会把一套能用的 JDK 当成没有，然后白跑一遍探测——所以判「文件在不在」。
_env_has_keytool() { [ -x "$1/bin/keytool" ] || [ -f "$1/bin/keytool.exe" ]; }

if ! _env_has_keytool "${JAVA_HOME:-}"; then
    _jdk="$(_env_pick \
        "$HOME/.jdks/jdk-21.0.13+9/Contents/Home" \
        /d/1000software/1100productivity/java17 \
        "/d/1000software/1100productivity/android studio/jbr" \
        /usr/lib/jvm/default-java \
        /usr/lib/jvm/temurin-21-jdk-amd64)"
    [ -n "$_jdk" ] && JAVA_HOME="$_jdk"
    unset _jdk
fi
if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; fi

if [ ! -d "${ANDROID_HOME:-}/build-tools" ]; then
    _sdk="$(_env_pick \
        "$HOME/Library/Android/sdk" \
        /d/1000software/1100productivity/android_sdk \
        "$HOME/Android/Sdk" \
        /usr/local/lib/android/sdk)"
    [ -n "$_sdk" ] && ANDROID_HOME="$_sdk"
    unset _sdk
fi
if [ -n "${ANDROID_HOME:-}" ]; then
    export ANDROID_HOME
    export ANDROID_SDK_ROOT="$ANDROID_HOME"
    export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
fi

# gradle 本体也是手动解压的（wrapper 生成之后就只用 ./gradlew）
export GRADLE_BIN="$HOME/.gradle-dist/gradle-9.8.2/bin/gradle"
