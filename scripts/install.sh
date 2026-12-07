#!/usr/bin/env bash
set -euo pipefail

if [ $# -lt 1 ]; then
  echo "Usage: $0 <TV_IP[:5555]>"
  echo "Example: $0 192.168.1.100"
  exit 1
fi

TV_TARGET="$1"
if [[ "$TV_TARGET" != *:* ]]; then
  TV_TARGET="${TV_TARGET}:5555"
fi

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APK_PATH="$ROOT_DIR/build/tv-posture-guard.apk"
PKG="com.tvposture.guard"

if [ ! -f "$APK_PATH" ]; then
  echo "APK not found at $APK_PATH — building first..."
  "$ROOT_DIR/scripts/build.sh"
fi

echo "[1/5] Connecting to Android TV via ADB ($TV_TARGET)..."
adb connect "$TV_TARGET"

echo "[2/5] Installing APK ($APK_PATH)..."
adb -s "$TV_TARGET" install -r "$APK_PATH"

echo "[3/5] Granting overlay & camera permissions..."
adb -s "$TV_TARGET" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
adb -s "$TV_TARGET" shell pm grant "$PKG" android.permission.CAMERA || true

echo "[4/5] Ensuring STR fast-boot safety (never adding to deviceidle whitelist)..."
adb -s "$TV_TARGET" shell dumpsys deviceidle whitelist "-$PKG" >/dev/null 2>&1 || true

echo "[5/5] Launching MainActivity once to activate foreground service..."
adb -s "$TV_TARGET" shell am start -n "$PKG/.MainActivity"

echo "Cleaning up ADB connection..."
adb disconnect "$TV_TARGET" || true

TV_IP="${TV_TARGET%%:*}"
echo ""
echo "======================================================"
echo "安装完成！请使用电视遥控器完成最后一步："
echo "1. 插入免驱 USB UVC 摄像头，在电视弹窗点击「允许」授权"
echo "2. 用手机扫码电视二维码，或浏览器打开：http://${TV_IP}:8899"
echo "======================================================"
