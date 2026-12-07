#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_DIR="$ROOT_DIR/app"
BUILD_DIR="$ROOT_DIR/build"

# Locate Android SDK
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK_DIR" ]; then
  if [ -d "$HOME/Library/Android/sdk" ]; then
    SDK_DIR="$HOME/Library/Android/sdk"
  elif [ -d "$HOME/Android/Sdk" ]; then
    SDK_DIR="$HOME/Android/Sdk"
  else
    echo "ERROR: ANDROID_HOME is not set and Android SDK was not found." >&2
    exit 1
  fi
fi

# Pick latest available build-tools and platform >= android-30
BUILD_TOOLS="$(ls -1d "$SDK_DIR/build-tools/"* 2>/dev/null | sort -V | tail -n 1 || true)"
ANDROID_JAR="$(ls -1 "$SDK_DIR/platforms/android-"*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)"
if [ -z "$BUILD_TOOLS" ] || [ -z "$ANDROID_JAR" ]; then
  echo "ERROR: Missing Android SDK build-tools or android.jar under $SDK_DIR" >&2
  exit 1
fi

ORT_JAR="$APP_DIR/libs/onnxruntime-android.jar"
if [ ! -f "$ORT_JAR" ] || [ ! -f "$APP_DIR/assets/yolov8n-pose.onnx" ]; then
  echo "ERROR: Missing ONNX Runtime Android JAR or yolov8n-pose.onnx." >&2
  echo "Run ./scripts/fetch_deps.sh first (see docs/INSTALLATION.md)." >&2
  exit 1
fi

GEN_DIR="$BUILD_DIR/gen"
OBJ_DIR="$BUILD_DIR/obj"
DEX_DIR="$BUILD_DIR/dex"
RES_DIR="$BUILD_DIR/compiled_res"
STAGE_DIR="$BUILD_DIR/stage"
KEYSTORE="${KEYSTORE_PATH:-$BUILD_DIR/debug.keystore}"
OUT_APK="$BUILD_DIR/tv-posture-guard.apk"

rm -rf "$GEN_DIR" "$OBJ_DIR" "$DEX_DIR" "$RES_DIR" "$STAGE_DIR" "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$DEX_DIR" "$RES_DIR" "$STAGE_DIR"

echo "Using SDK: $SDK_DIR"
echo "Using Build-Tools: $BUILD_TOOLS"
echo "Using Platform: $ANDROID_JAR"

# [0/6] Compile native libuvcgrab.so (armeabi-v7a, plus arm64-v8a if ONNX arm64 lib exists)
if [ -f "$APP_DIR/jni/uvcgrab.c" ] && [ -d "$SDK_DIR/ndk" ]; then
  CLANG_ARMV7="$(find "$SDK_DIR/ndk" -name "armv7a-linux-androideabi24-clang" 2>/dev/null | sort -V | tail -n 1 || true)"
  if [ -n "$CLANG_ARMV7" ]; then
    echo "[0/6] Compiling native libuvcgrab.so (armeabi-v7a)..."
    mkdir -p "$APP_DIR/jniLibs/armeabi-v7a"
    "$CLANG_ARMV7" -shared -fPIC -O2 -Wall \
      "$APP_DIR/jni/uvcgrab.c" \
      -llog -o "$APP_DIR/jniLibs/armeabi-v7a/libuvcgrab.so"
  fi
  if [ -d "$APP_DIR/jniLibs/arm64-v8a" ]; then
    CLANG_ARM64="$(find "$SDK_DIR/ndk" -name "aarch64-linux-android24-clang" 2>/dev/null | sort -V | tail -n 1 || true)"
    if [ -n "$CLANG_ARM64" ]; then
      echo "[0/6] Compiling native libuvcgrab.so (arm64-v8a)..."
      "$CLANG_ARM64" -shared -fPIC -O2 -Wall \
        "$APP_DIR/jni/uvcgrab.c" \
        -llog -o "$APP_DIR/jniLibs/arm64-v8a/libuvcgrab.so"
    fi
  fi
fi

echo "[1/6] Compiling resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$APP_DIR/res" -o "$RES_DIR/resources.zip"

echo "[2/6] Linking resources, assets, and generating R.java..."
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD_DIR/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  --java "$GEN_DIR" \
  -A "$APP_DIR/assets" \
  "$RES_DIR/resources.zip"

echo "[3/6] Compiling Java sources..."
find "$APP_DIR/src" "$GEN_DIR" -name "*.java" > "$BUILD_DIR/sources.txt"
javac --release 8 \
  -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$ORT_JAR" \
  -d "$OBJ_DIR" \
  @"$BUILD_DIR/sources.txt"

echo "[4/6] Converting bytecode + onnxruntime-android.jar to DEX..."
D8_INPUTS=()
while IFS= read -r f; do
  D8_INPUTS+=("$f")
done < <(find "$OBJ_DIR" -name "*.class")
D8_INPUTS+=("$ORT_JAR")

"$BUILD_TOOLS/d8" \
  --min-api 24 \
  --lib "$ANDROID_JAR" \
  --output "$DEX_DIR" \
  "${D8_INPUTS[@]}"

echo "[5/6] Packaging DEX + native libs and aligning APK..."
(cd "$DEX_DIR" && zip -q -u "$BUILD_DIR/unsigned.apk" classes*.dex)
mkdir -p "$STAGE_DIR/lib"
cp -R "$APP_DIR/jniLibs/"* "$STAGE_DIR/lib/"
(cd "$STAGE_DIR" && zip -q -r -u "$BUILD_DIR/unsigned.apk" lib)
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

echo "[6/6] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=TVPostureGuard, OU=OpenSource, O=Community, L=Local, S=Local, C=CN" >/dev/null 2>&1
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:${KEYSTORE_PASS:-android}" \
  --key-pass "pass:${KEY_PASS:-android}" \
  --ks-key-alias "${KEY_ALIAS:-androiddebugkey}" \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify "$OUT_APK"
ls -lh "$OUT_APK"
echo "BUILD SUCCESS: $OUT_APK"
