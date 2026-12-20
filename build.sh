#!/usr/bin/env bash
# 编译 夸夸 TV APK
# 依赖：JDK 17 + Android SDK（platforms;android-34, build-tools;34.0.0）
# 可通过 ANDROID_HOME / ANDROID_SDK_ROOT 指定 SDK 路径。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"

# 优先使用环境变量指定的 SDK；作者开发环境里同级的 .toolchain 存在则沿用
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$HERE/../.toolchain/android-sdk" ]; then
  export ANDROID_HOME="$HERE/../.toolchain/android-sdk"
  export ANDROID_SDK_ROOT="$ANDROID_HOME"
  export JAVA_HOME="$HERE/../.toolchain/jdk/Contents/Home"
  export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
fi

if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  echo "请设置 ANDROID_HOME 指向 Android SDK，或在 Android Studio 中直接打开本项目编译。"
  exit 1
fi

# Java 不认 http_proxy 环境变量，从当前会话代理动态取端口
if [ -n "${HTTPS_PROXY:-}" ]; then
  _P="${HTTPS_PROXY#*://}"; _PH="${_P%%:*}"; _PP="${_P##*:}"
  export JAVA_TOOL_OPTIONS="-Dhttp.proxyHost=$_PH -Dhttp.proxyPort=$_PP -Dhttps.proxyHost=$_PH -Dhttps.proxyPort=$_PP -Dhttp.nonProxyHosts=localhost|127.0.0.1"
else
  export JAVA_TOOL_OPTIONS=""
fi

# 首次运行：装 SDK 组件并接受许可
SDKM="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager"
if [ -x "$SDKM" ] && { [ ! -d "${ANDROID_HOME:-$ANDROID_SDK_ROOT}/platforms/android-34" ] || [ ! -d "${ANDROID_HOME:-$ANDROID_SDK_ROOT}/build-tools/34.0.0" ]; }; then
  echo "安装 Android SDK 组件..."
  yes | "$SDKM" --sdk_root="${ANDROID_HOME:-$ANDROID_SDK_ROOT}" --licenses >/dev/null 2>&1 || true
  "$SDKM" --sdk_root="${ANDROID_HOME:-$ANDROID_SDK_ROOT}" "platform-tools" "platforms;android-34" "build-tools;34.0.0"
fi

# 选 gradle：系统 gradle > 作者开发环境的工具链
if command -v gradle >/dev/null 2>&1; then
  GRADLE=gradle
elif [ -x "$HERE/../.toolchain/gradle-8.6/bin/gradle" ]; then
  GRADLE="$HERE/../.toolchain/gradle-8.6/bin/gradle"
else
  echo "找不到 gradle。请安装 Gradle 8.6，或用 Android Studio 打开本项目编译。"
  exit 1
fi

echo "开始编译..."
cd "$HERE"
"$GRADLE" --no-daemon assembleDebug "$@"
APK="$HERE/app/build/outputs/apk/debug/app-debug.apk"
echo "产物: $APK"
ls -lh "$APK"
