#!/usr/bin/env bash
set -euo pipefail

# Helper script to fetch ONNX Runtime Android (Maven Central) and verify YOLOv8n-Pose ONNX model.
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_DIR="$ROOT_DIR/app"
ORT_VERSION="${ORT_VERSION:-1.19.2}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "[1/2] Downloading onnxruntime-android-${ORT_VERSION}.aar from Maven Central..."
AAR_URL="https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.aar"
curl -fL "$AAR_URL" -o "$TMP_DIR/ort.aar"

unzip -q "$TMP_DIR/ort.aar" -d "$TMP_DIR/ort"
mkdir -p "$APP_DIR/libs" "$APP_DIR/jniLibs/armeabi-v7a"
cp "$TMP_DIR/ort/classes.jar" "$APP_DIR/libs/onnxruntime-android.jar"
cp "$TMP_DIR/ort/jni/armeabi-v7a/libonnxruntime.so" "$APP_DIR/jniLibs/armeabi-v7a/"
cp "$TMP_DIR/ort/jni/armeabi-v7a/libonnxruntime4j_jni.so" "$APP_DIR/jniLibs/armeabi-v7a/"

if [ "${INCLUDE_ARM64:-0}" = "1" ] && [ -d "$TMP_DIR/ort/jni/arm64-v8a" ]; then
  mkdir -p "$APP_DIR/jniLibs/arm64-v8a"
  cp "$TMP_DIR/ort/jni/arm64-v8a/libonnxruntime.so" "$APP_DIR/jniLibs/arm64-v8a/"
  cp "$TMP_DIR/ort/jni/arm64-v8a/libonnxruntime4j_jni.so" "$APP_DIR/jniLibs/arm64-v8a/"
  echo "Also copied arm64-v8a ONNX Runtime libs."
fi

echo "[2/2] Checking YOLO11n-Pose ONNX model..."
if [ -f "$APP_DIR/assets/yolo11n-pose.onnx" ]; then
  echo "Found existing model: $APP_DIR/assets/yolo11n-pose.onnx"
else
  echo "Please export yolo11n-pose.onnx (imgsz=320, opset=12, simplify=True) using ultralytics:"
  echo "  pip install ultralytics onnx onnxslim"
  echo "  yolo export model=yolo11n-pose.pt format=onnx imgsz=320 opset=12 simplify=True"
  echo "  mv yolo11n-pose.onnx $APP_DIR/assets/yolo11n-pose.onnx"
fi
echo "Done."
