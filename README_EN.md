# 🪑 TV Posture Guard

[![Platform](https://img.shields.io/badge/Platform-Android%20TV%207.0%2B-3DDC84?logo=android&logoColor=white)](docs/HARDWARE_COMPATIBILITY.md)
[![AI Engine](https://img.shields.io/badge/AI-YOLO11n--Pose%20ONNX-005CED?logo=onnx&logoColor=white)](docs/ARCHITECTURE.md)
[![Offline](https://img.shields.io/badge/Privacy-100%25%20Offline%20On--TV-10B981)](#features)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[简体中文](README.md) | English

> **100% on-TV offline AI posture & viewing-distance monitor for Android TV.**  
> Plug in an inexpensive driver-free USB UVC webcam into your smart TV — no external PC, no router Docker, and zero cloud uploads.

![Blackout Prompts Overview](docs/images/blackout_prompts_grid.png)

## Features

- **Pure On-TV Offline Inference**: Runs `YOLO11n-Pose` (`320×320` ONNX, `11.1 MB`, `1.9 GFLOPs`) directly on the TV's CPU via ONNX Runtime Android (2 background threads, ~57 MB PSS on MediaTek MT5879).
- **Native USB Host Direct UVC (`libuvcgrab.so`)**: Bypasses buggy TV `Camera2 / cameraserver` HALs using Linux `usbdevfs` Isochronous URBs with automatic MJPEG DHT injection and **Burst-Grab-Idle** power saving (~85% lower USB power/heat).
- **4 Smart Guard Scenarios**:
  1. **Slouching / Horizontal Lying**: Includes low-light enhancement, sofa-zone zoom fallback, and 90° CCW/CW rotated inference for flat lying.
  2. **Too Close to TV**: Configurable floor/mat proximity red line (`y = 0.85` default) with sofa-adult dangling-feet exemption.
  3. **Both Too Close & Bad Posture**: Combined warning & blackout prompt.
  4. **Nobody Detected**: Optional blackout pause when the child leaves or ducks into the blind spot under the TV.
- **AudioFocus + Auto-Mute Fallback**: Requests transient audio focus, sends `KEYCODE_MEDIA_PAUSE`, and mutes `STREAM_MUSIC` after 350ms if the foreground video player ignores focus loss — cleanly restored on resume.
- **STR (Fast Boot) Safe**: No `AccessibilityService`, no `deviceidle` whitelist; releases USB camera and HTTP server immediately on `ACTION_SCREEN_OFF`.
- **Built-in LAN Mobile Web UI (`:8899`)**: Scan the QR code on the TV to view live skeleton preview, latest blackout snapshot, tune thresholds, and run an on-TV CPU benchmark.

## Verified Real Hardware

- **TV**: FFALCON (雷鸟) Android 11 Smart TV — MediaTek MT5879 (`armeabi-v7a` userland), STR fast boot + far-field voice verified.
- **Webcams**: Hikvision `DS-E12` (`2MP USB Camera`, `0x2BDF:0x02B2`, 95° wide-angle, recommended) and Generic UVC webcam (`GENERAL - UVC`, `0x4A54:0x5231`, `640×360` MJPEG).

## Quick Start

### Option A: One-Prompt Setup with an AI Coding Agent

Enable ADB debugging on your Android TV, then paste this into Claude Code / Cursor / Codex / Antigravity:

> Deploy `https://github.com/lly835/tv-posture-guard` to my Android TV at `<TV_LAN_IP>`: (1) run `adb connect <TV_LAN_IP>:5555` and check `ro.build.version.release` (>= 7.0) and `ro.product.cpu.abi`; (2) clone the repo, run `./scripts/fetch_deps.sh` (set `INCLUDE_ARM64=1` if `arm64-v8a`), and prepare `app/assets/yolo11n-pose.onnx` (320×320); (3) build via `./scripts/build.sh` and install via `./scripts/install.sh <TV_LAN_IP>` (NEVER enable `AccessibilityService` or `deviceidle` whitelist so STR fast boot stays intact); (4) run `POST http://<TV_LAN_IP>:8899/api/posture/benchmark` and a 3-second blackout test, then `adb disconnect` and report results.

### Option B: Manual Build & Install

```bash
# 1. Download ONNX Runtime Android libs
./scripts/fetch_deps.sh

# 2. Export YOLO11n-Pose (320x320) ONNX model into app/assets/yolo11n-pose.onnx
pip install ultralytics onnx onnxslim
yolo export model=yolo11n-pose.pt format=onnx imgsz=320 opset=12 simplify=True
mv yolo11n-pose.onnx app/assets/yolo11n-pose.onnx

# 3. Build native libuvcgrab.so + APK
./scripts/build.sh

# 4. Install to your Android TV via ADB
./scripts/install.sh <TV_LAN_IP>
```

For full documentation, see [README.md](README.md), [docs/INSTALLATION.md](docs/INSTALLATION.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), and [docs/HARDWARE_COMPATIBILITY.md](docs/HARDWARE_COMPATIBILITY.md).

## License

[MIT](LICENSE)
