#!/usr/bin/env bash
# 通过 Wi-Fi ADB 把 夸夸 TV 装到小米电视（不需要蓝牙，不需要 USB 线）
#
# 电视端准备（只需一次）：
#   设置 → 关于 → 产品型号，连点 7 次打开开发者模式
#   设置 → 账号与安全 → ADB调试 = 允许，安装未知来源应用 = 允许
#   设置 → 网络 → 查看当前 WiFi 的 IPv4 地址
#   注意：小米电视每次待机/重启会关掉 ADB，装不上先去检查这个开关
#
# 用法：
#   ./install.sh                      自动在局域网里找开了 5555 的电视
#   ./install.sh 192.168.1.88        指定电视 IP
#   ./install.sh --pair 192.168.1.88:37531 123456   Android 11+ 无线调试配对
#   ./install.sh --launch 192.168.1.88              只启动已装好的应用
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
# 优先用 PATH 里的 adb，其次用 ANDROID_HOME，最后才是作者开发环境的工具链
if command -v adb >/dev/null 2>&1; then
  ADB="$(command -v adb)"
elif [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/platform-tools/adb" ]; then
  ADB="$ANDROID_HOME/platform-tools/adb"
elif [ -x "$HERE/../.toolchain/android-sdk/platform-tools/adb" ]; then
  ADB="$HERE/../.toolchain/android-sdk/platform-tools/adb"
else
  ADB=""
fi
APK="$HERE/app/build/outputs/apk/debug/app-debug.apk"
PKG="cn.duncan.quarktv"

if [ -z "$ADB" ] || [ ! -x "$ADB" ]; then echo "找不到 adb，请安装 Android platform-tools 或设置 ANDROID_HOME。"; exit 1; fi

port_open() {
  nc -z -G 1 "$1" 5555 >/dev/null 2>&1
}

discover() {
  echo "正在局域网内查找电视..."
  local subnet ips host
  subnet="$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || true)"
  if [ -z "$subnet" ]; then echo "取不到本机 IP，请手动指定电视 IP"; exit 1; fi
  echo "本机 IP: $subnet"
  # 只探测 arp 表里出现过的局域网主机，避免全网段扫端口
  ips="$(arp -a 2>/dev/null | sed -nE 's/.*\(([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+)\).*/\1/p' | sort -u)"
  for host in $ips; do
    [[ "$host" == *.255 || "$host" == "$subnet" ]] && continue
    if port_open "$host"; then echo "找到: $host"; echo "$host"; return 0; fi
  done
  # arp 表不全时，退化为同网段扫描（只探 5555 一个端口）
  local prefix="${subnet%.*}"
  for i in $(seq 1 254); do
    host="$prefix.$i"
    [ "$host" = "$subnet" ] && continue
    if port_open "$host"; then echo "找到: $host"; echo "$host"; return 0; fi
  done
  echo "没找到开了 5555 端口的设备。确认电视 ADB 调试已开、和 Mac 在同一个 WiFi、路由器没开 AP 隔离。";
  exit 1
}

TV_IP=""
LAUNCH_ONLY=0
WAIT=0
if [ "${1:-}" = "--wait" ]; then
  WAIT=1
  shift
  TV_IP="${1:-}"
elif [ "${1:-}" = "--pair" ]; then
  "$ADB" kill-server >/dev/null 2>&1 || true
  "$ADB" start-server >/dev/null 2>&1
  "$ADB" pair "${2:?给配对地址 IP:PORT}" "${3:?给 6 位配对码}"
  shift 3
  TV_IP="${1:-}"
elif [ "${1:-}" = "--launch" ]; then
  LAUNCH_ONLY=1; TV_IP="${2:-}"
else
  TV_IP="${1:-}"
fi
[ -z "$TV_IP" ] && TV_IP="$(discover | tail -1)"

echo "电视 IP: $TV_IP"
if [ "$WAIT" -eq 1 ]; then
  echo "等待 $TV_IP:5555 打开（最多 30 分钟，每 2 秒检查一次）..."
  ready=0
  for i in $(seq 1 900); do
    if port_open "$TV_IP"; then echo "ADB 已就绪"; ready=1; break; fi
    sleep 2
  done
  if [ "$ready" -eq 0 ]; then echo "超时：ADB 仍未打开。检查设置 → 账号与安全 → ADB调试"; exit 1; fi
fi
"$ADB" kill-server >/dev/null 2>&1 || true
"$ADB" start-server >/dev/null 2>&1
"$ADB" connect "$TV_IP:5555"

state="$("$ADB" devices | grep "$TV_IP:5555" | awk '{print $2}' | head -1)"
if [ "$state" != "device" ]; then
  echo "连接状态: ${state:-未找到}。如果是 unauthorized，去看电视屏幕，用遥控器选「允许」并勾「始终允许」。"
  exit 1
fi
"$ADB" devices | grep "$TV_IP" || true

if [ "$LAUNCH_ONLY" -eq 0 ]; then
  if [ ! -f "$APK" ]; then echo "找不到 APK：$APK，先跑 ./build.sh"; exit 1; fi
  # 小米电视可能拦截安装校验，关掉 verifier 再装
  "$ADB" shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true
  "$ADB" shell settings put global package_verifier_enable 0 >/dev/null 2>&1 || true
  # 直接 push 到电视再让系统 pm 安装，比 adb install 的流式安装稳定
  "$ADB" push "$APK" /data/local/tmp/kua-kua-tv.apk >/dev/null
  "$ADB" shell pm install -r /data/local/tmp/kua-kua-tv.apk
fi

"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null
echo "完成。电视上应该已经打开 夸夸 TV。"
