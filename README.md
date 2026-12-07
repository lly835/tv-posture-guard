# 🪑 TV Posture Guard（电视 AI 坐姿守护）

[![Platform](https://img.shields.io/badge/Platform-Android%20TV%207.0%2B-3DDC84?logo=android&logoColor=white)](docs/HARDWARE_COMPATIBILITY.md)
[![AI Engine](https://img.shields.io/badge/AI-YOLO11n--Pose%20ONNX-005CED?logo=onnx&logoColor=white)](docs/ARCHITECTURE.md)
[![USB](https://img.shields.io/badge/Camera-Direct%20USB%20Host%20UVC-FF6F00)](docs/ARCHITECTURE.md)
[![Offline](https://img.shields.io/badge/Privacy-100%25%20Offline%20On--TV-10B981)](#核心特性)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[English](README_EN.md) | 简体中文

> **只用智能电视自身算力**，插上一个几十元的普通免驱 USB 摄像头，实现**儿童看电视坐姿监测 + 近距防贴屏 + 无人自动暂停 + 卡通黑屏静音守护**。全程 100% 电视本机离线推理，**无需软路由、无需服务器、零云端上传**。

---

## ✨ 效果展示

当检测到孩子**躺卧趴看、离电视太近、既太近又没坐直、或离开/躲进镜头盲区**时，电视先弹出友好顶部提醒胶囊，持续异常后自动弹出全屏卡通黑屏遮罩并静音背景音；孩子坐回安全区并坐直稳定 `1.5 秒` 后自动解除黑屏、恢复播放并弹出表扬胶囊：

![4 种电视黑屏暂停提示界面](docs/images/blackout_prompts_grid.png)

| 监测场景 | 顶部提前提醒（默认持续 2 秒） | 全屏黑屏暂停提示（默认持续 5 秒） |
| :--- | :--- | :--- |
| 躺卧 / 歪头 / 没坐直 | `🪑 ⬆️ 坐直直哦！ ✨` | `坐直直哦 ✨` |
| 离电视太近（越过近距红线） | `👀 往后坐一点哦！ ⬅️` | `离电视太近啦，往后坐哦 👀` |
| 又靠太近又没坐直 | `🪑 往后坐直直哦！ ✨` | `往后坐直直哦 ✨` |
| 未检测到人（离座 / 钻盲区） | `👀 没看到小朋友哦，坐好来！` | `请坐到沙发前看电视哦 🪑` |
| 恢复端正坐姿（稳定 1.5 秒） | `🌟 坐得真棒！ 👍` | 自动解除黑屏并恢复声音续播 |

---

## 🚀 核心特性

- **100% 电视本机离线算力**：内置 `ONNX Runtime Android` + `YOLO11n-Pose (320×320)`，仅占 2 个后台低优先级线程，实测不卡 4K 视频播放，**不依赖任何外部电脑或软路由**，画面绝不离开电视。
- **原生 USB Host 直连 UVC 引擎（`libuvcgrab.so`）**：直接通过 Linux `usbdevfs` + Isochronous URB 抓取 MJPEG 帧并自动补全缺失的 DHT 哈夫曼表，**彻底绕过 MediaTek 等电视芯片存在死锁隐患的 `Camera2 / cameraserver`**。
- **Burst-Grab-Idle 低功耗间歇抓帧**：每次仅拉取 3 帧（约 `0.3s`）随即切换至 `alt=0` 零带宽休眠 `~2.4s`，相比连续 30fps 推流**降低约 85% USB 功耗与发热**，杜绝 500mA 电视 USB 口掉电重置（`ENODEV`），并具备 `<3s` 断流自愈。
- **客厅暗光 & 复杂坐姿专项优化**：
  - 自动白平衡去偏绿 + 自适应暗光提亮
  - **沙发远距局部放大回退（1.6×~2.0×）**：解决孩子盘腿坐沙发较远时暗光漏检问题
  - **90° 逆/顺时针旋转横躺检测**：专门捕捉完全平躺/趴卧姿态，并带重影去重避免误伤端正坐姿
  - **可调近距红线（`NEAR LINE y=0.85`）**：越过地垫警戒线即黑屏，自带沙发大人垂脚防误判保护
  - **无人/钻盲区黑屏**：防止孩子钻到电视正下方盲区偷看，也避免离开后电视空放
- **无缝音频暂停 + 自动静音兜底**：黑屏时依次请求瞬态媒体音频焦点（`AUDIOFOCUS_GAIN_TRANSIENT`）、发送 `KEYCODE_MEDIA_PAUSE`，若播放器无视焦点则在 350ms 后自动静音 `STREAM_MUSIC`，坐直恢复时立即取消静音。
- **STR 秒开待机零冲突**：不使用 `AccessibilityService`，不加入 `deviceidle` 电池白名单；电视息屏瞬间释放 USB 摄像头、关闭 8899 网页服务并清除遮罩，亮屏延迟 5 秒恢复，完整保留电视秒开与远场语音。
- **内置手机扫码管理页（`:8899`）**：电视主界面自带二维码，同一 Wi-Fi 下手机扫码即可实时看 AI 骨骼画面、最近一次黑屏抓拍、调整倾斜角/红线高度/等待秒数，以及一键压测电视本机算力。

---

## 🧪 本项目实测硬件与性能数据

本项目在以下真实家庭设备上完整开发、压测并长期实跑验证：

| 项目 | 实测配置 / 实测数据 |
| :--- | :--- |
| **测试电视机型** | **雷鸟 FFALCON Android 11 智能电视**（MediaTek **MT5879** 芯片平台，ARMv7-a 32 位 `armeabi-v7a` 用户态，支持 STR 快速待机秒开与「小T小T」远场语音） |
| **测试 USB 摄像头** | ① **海康威视 DS-E12**（`2MP USB Camera`，`0x2BDF:0x02B2`，95° 广角定焦，强烈推荐）<br>② 通用免驱 UVC USB 摄像头（`GENERAL - UVC`，`0x4A54:0x5231`，`640×360` MJPEG） |
| **AI 推理模型** | `YOLO11n-Pose` ONNX（`320×320` 输入，约 `11.1 MB`，`1.9 GFLOPs`，`intraOpThreads=2`） |
| **电视 CPU 推理耗时** | 单通道主推理约 **`345 ms/帧`**（暗光触发放大/90° 横躺回退约 `600~700 ms/帧`） |
| **整机内存占用** | 实测约 **`57 MB PSS`** |
| **抓帧频率** | 默认每 **`3 秒`** 抓取并分析 1 帧（可在手机网页 `1.5s ~ 10s` 自由调节） |
| **STR 待机测试** | 息屏 30 秒及 54 分钟实测均正常**秒开唤醒**，远场语音正常，无死锁 |

> 更多硬件兼容细节与其他电视适配说明，详见 [docs/HARDWARE_COMPATIBILITY.md](docs/HARDWARE_COMPATIBILITY.md)。

---

## 🏗️ 系统架构

```mermaid
flowchart LR
    CAM["USB UVC 摄像头\n(640x360 MJPEG)"]
    UVC["libuvcgrab.so + DirectUvcGrabber\nBurst-Grab-Idle 直连抓取\n绕过 Camera2 / cameraserver"]
    AI["LocalPostureEngine\nTV 本机 ONNX Runtime (2 线程)\nYOLO11n-Pose + ROI 放大 + 90°横躺 + 近距红线"]
    SM["防抖状态机\n2s 顶部提醒 -> 5s 黑屏暂停 -> 1.5s 续播"]
    CTL["PostureController\n卡通黑屏遮罩 + AudioFocus + 自动静音兜底"]
    WEB["WebAdminServer (:8899)\n手机扫码看骨骼预览 / 黑屏抓拍 / 调参"]

    CAM --> UVC --> AI --> SM --> CTL
    AI --> WEB
```

详细技术实现与踩坑记录请参阅 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## ⚡ 快速开始

> 💡 **买摄像头前先做 3 分钟自检**：无需摄像头即可先装 APK 测试你的电视能否开 ADB、能否弹出悬浮黑屏、以及本机 CPU 算力是否够用，详见 [安装与自检指南](docs/INSTALLATION.md#一买摄像头前3-分钟电视兼容性自检无需摄像头也能测)。

### 🤖 方式 A：一句话让 AI Agent 自动帮你安装（推荐）

如果你使用 **Claude Code / Cursor / Codex / Antigravity** 等编程 AI Agent，只需在电视开启 ADB 调试，然后把下面这段话直接发给 AI Agent：

> 请帮我把 `https://github.com/lly835/tv-posture-guard` 部署到我家的安卓智能电视上（电视局域网 IP 为 `<替换成你的电视IP>`）。具体步骤：1）先用 `adb connect <电视IP>:5555` 检查连接，读取 `ro.build.version.release` 和 `ro.product.cpu.abi` 确认 Android 版本（需 ≥ 7.0）和 CPU 架构；2）拉取仓库，按电视架构运行 `./scripts/fetch_deps.sh`（若为 `arm64-v8a` 则加 `INCLUDE_ARM64=1`），准备好 `app/assets/yolo11n-pose.onnx`（320×320）；3）运行 `./scripts/build.sh` 编译并用 `./scripts/install.sh <电视IP>` 安装、授予悬浮窗权限并启动主界面（**严禁**开启无障碍服务或加入 `deviceidle` 白名单，保护 STR 秒开）；4）安装后调用 `POST http://<电视IP>:8899/api/posture/benchmark` 压测本机推理耗时，再测一次 3 秒黑屏遮罩并自动恢复，最后 `adb disconnect` 并汇报结果。

### 🛠️ 方式 B：手动下载预编译 APK 或源码编译

- **直接安装（32 位 `armeabi-v7a` 电视）**：前往本仓库 [Releases](https://github.com/lly835/tv-posture-guard/releases) 下载 `tv-posture-guard.apk`，放到 `build/` 目录后执行 `./scripts/install.sh <电视IP>`。
- **从源码编译**（macOS / Linux，需 JDK 11+、Android SDK + NDK、`adb`）：

### 2. 下载模型与 ONNX Runtime 依赖

```bash
git clone https://github.com/lly835/tv-posture-guard.git
cd tv-posture-guard

# 自动下载 ONNX Runtime Android (armeabi-v7a)
./scripts/fetch_deps.sh
```

导出或放入 `YOLO11n-Pose` 320×320 ONNX 模型到 `app/assets/yolo11n-pose.onnx`：

```bash
pip install ultralytics onnx onnxslim
yolo export model=yolo11n-pose.pt format=onnx imgsz=320 opset=12 simplify=True
mv yolo11n-pose.onnx app/assets/yolo11n-pose.onnx
```

> 若你的电视是 64 位 Android 用户态（`arm64-v8a`），可运行 `INCLUDE_ARM64=1 ./scripts/fetch_deps.sh`。

### 3. 一键编译并安装到电视

```bash
# 编译 libuvcgrab.so 与 APK（输出 build/tv-posture-guard.apk）
./scripts/build.sh

# 通过局域网 ADB 安装、自动授悬浮窗权限并启动（替换为你的电视局域网 IP）
./scripts/install.sh 192.168.1.100
```

### 4. 首次授权与调参

1. 将免驱 USB UVC 摄像头插入电视 USB 接口，用电视遥控器在系统弹窗中勾选并点击 **「允许」**。
2. 手机连上同一 Wi-Fi，扫码电视主界面二维码（或打开 `http://<电视IP>:8899`）。
3. 在手机网页实时查看骨骼与 `NEAR LINE y=0.85` 近距虚线，按客厅地垫位置微调即可！

完整图文步骤与常见问题排查见 [docs/INSTALLATION.md](docs/INSTALLATION.md)。

---

## 📁 目录结构

```text
tv-posture-guard/
├── app/
│   ├── AndroidManifest.xml          # 最小权限清单（无无障碍服务，保障 STR 秒开）
│   ├── jni/uvcgrab.c                # 原生 Linux usbdevfs Direct UVC MJPEG 引擎
│   ├── src/com/tvposture/guard/
│   │   ├── DirectUvcGrabber.java    # Android USB Host 独占与自愈封装
│   │   ├── UsbCameraMonitor.java    # 间歇抓帧调度与息屏释放
│   │   ├── LocalPostureEngine.java  # TV 本机 ONNX 推理 + 坐姿/近距/无人状态机
│   │   ├── PostureController.java   # 卡通黑屏遮罩 + 顶部胶囊 + 音频焦点/自动静音
│   │   ├── PostureCartoonView.java  # 矢量卡通坐姿对比动画视图
│   │   ├── PostureForegroundService.java # STR 零冲突前台服务
│   │   ├── PostureConfigStore.java  # 参数持久化与运行日志
│   │   ├── WebAdminServer.java      # 内置轻量局域网 HTTP 控制台 (:8899)
│   │   ├── MainActivity.java        # 电视大屏看板与二维码
│   │   └── ...
│   └── res/raw/admin.html           # 零外部依赖手机管理页面
├── scripts/
│   ├── fetch_deps.sh                # 拉取 ONNX Runtime Android 依赖
│   ├── build.sh                     # 一键 NDK + Java + APK 编译脚本
│   └── install.sh                   # 一键 ADB 安装与权限初始化脚本
├── docs/
│   ├── INSTALLATION.md              # 详细安装与编译指南
│   ├── ARCHITECTURE.md              # Direct UVC / AI 算法 / STR 架构解析
│   ├── HARDWARE_COMPATIBILITY.md    # 实测硬件与机型适配清单
│   └── images/                      # 电视黑屏界面截图
└── .github/                         # CI 构建工作流与 Issue 模板
```

---

## ❓ 常见问题（FAQ）

**Q：所有安卓电视都能黑屏并暂停视频吗？**  
A：**绝大多数支持 ADB / 悬浮窗（`SYSTEM_ALERT_WINDOW`）的 Android TV 7.0+ 电视和盒子**都能正常弹出全屏卡通黑屏遮罩；至于视频暂停，遵守安卓标准音频焦点/媒体键协议的播放器会**真正定格暂停**，对于忽略音频焦点的第三方 TV 播放器，本项目会在 350ms 后**自动静音背景音**并在坐直恢复时立刻取消静音（详见 [docs/INSTALLATION.md](docs/INSTALLATION.md#二黑屏遮罩与暂停视频--静音的真实兼容性说明)）。

**Q：会拖慢电视播 4K 动画片吗？**  
A：不会。推理线程设为 `THREAD_PRIORITY_BACKGROUND` 且限制 `intraOpThreads=2`，每 3 秒仅计算一帧（约 345ms），实测雷鸟 MT5879 电视播放 4K 片源全程流畅、内存约 57MB PSS。

**Q：为什么电视黑屏遮罩弹出后，某些第三方视频 App 画面被盖住了但还有声音？**  
A：部分 TV 播放器不响应标准 `AUDIOFOCUS_LOSS_TRANSIENT` 和 `KEYCODE_MEDIA_PAUSE`。本项目在黑屏 350ms 后若检测到仍在出声，会自动静音 `STREAM_MUSIC`，孩子坐直解除黑屏时立刻恢复音量。

**Q：会不会破坏电视的快速待机（STR 秒开）或远场语音？**  
A：不会。本项目刻意移除了 `AccessibilityService` 且禁止加入 `deviceidle` 白名单，并在收到 `ACTION_SCREEN_OFF` 时立刻释放 USB 接口与 8899 端口，实测长时间待机后秒开与语音均完全正常。

---

## 🤝 参与贡献与协议

欢迎提交 Issue（特别是补充你实测过的电视机型与 USB 摄像头型号！）或 Pull Request，详见 [CONTRIBUTING.md](CONTRIBUTING.md)。

本项目基于 [MIT License](LICENSE) 开源；使用的 [YOLOv8-Pose](https://github.com/ultralytics/ultralytics) 模型与 [ONNX Runtime](https://github.com/microsoft/onnxruntime) 分别遵循其各自开源协议。
