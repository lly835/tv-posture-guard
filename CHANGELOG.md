# 更新日志（Changelog）

## [1.0.0] - 2026-12-06

### 首个开源版本（纯电视本机离线版）
- **原生 USB Host Direct UVC 引擎 (`libuvcgrab.so`)**：绕过 Android `Camera2 / cameraserver`，采用 `640×360` MJPEG Burst-Grab-Idle 间歇抓帧，支持自动补全 DHT 表与 USB 重置 `<3s` 自愈。
- **电视本机离线 AI 引擎 (`LocalPostureEngine`)**：基于 `ONNX Runtime Android` + `YOLOv8n-Pose (320×320)`，支持暗光白平衡提亮、沙发远距放大回退、90° 旋转横躺识别与重影抑制。
- **四类智能黑屏守护**：支持躺卧/倾斜、离电视太近（可调 `y=0.85` 红线 + 沙发大人防误判）、双重违规与未检测到人黑屏暂停。
- **音频暂停与自动静音兜底**：结合 `AUDIOFOCUS_GAIN_TRANSIENT`、`KEYCODE_MEDIA_PAUSE` 与 350ms `STREAM_MUSIC` 自动静音/恢复。
- **STR 秒开待机零冲突**：无无障碍服务、无电池白名单，息屏自动释放 USB 摄像头与 8899 网页服务。
- **手机扫码控制台 (`:8899`)**：实时骨骼预览、黑屏抓拍查看、参数热更新、单图测试与本机算力压测。
