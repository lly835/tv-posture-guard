# 技术架构与核心踩坑解析（Architecture）

本项目看似只是一个「看坐姿 + 黑屏」的小工具，但在真实国产 Android TV（MediaTek MT5879 + Android 11）上跑通长期稳定、零死锁、不毁秒开待机，经历了多次底层踩坑。本文记录所有核心设计决策。

---

## 一、为什么放弃 Android Camera2，改写原生 Direct UVC (`libuvcgrab.so`)？

### 踩坑现象
在雷鸟 MT5879 Android 11 电视上，使用标准 Android `Camera2 API` 打开外接 USB 摄像头（`GENERAL - UVC`）会出现两个致命底层 Bug：
1. MediaTek 外部摄像头 HAL（`MTKExtCamDevSsn@3.4`）**无视 `CONTROL_AE_TARGET_FPS_RANGE`**，强行以 30fps 未压缩 `YUYV` 拉流；
2. 一旦 USB 总线出现轻微波动，`cameraserver` 会报 `V4L2 select timeout` 与 `MtkGLESUtil: glError 0x501`，并进入永久死锁（`too many other clients connecting`），**不重启电视无法恢复**。

### 解决方案：Android USB Host + Linux `usbdevfs` 直连
`DirectUvcGrabber.java` + `app/jni/uvcgrab.c` 采用以下架构彻底绕过系统 `cameraserver`：
1. 通过 `UsbManager.openDevice()` 打开设备，并调用 `claimInterface(iface, true)` 强制卸载内核 `uvcvideo` 驱动；
2. 将 USB 文件描述符 `fd` 与原始描述符传入原生 C 引擎 `libuvcgrab.so`；
3. 解析 UVC VS 描述符，协商 **`640×360` MJPEG** 格式（单帧仅约 `45 KB`），通过 Linux `usbdevfs` 提交 Isochronous URB 收包；
4. 许多廉价 UVC 摄像头输出的 MJPEG 帧缺少标准哈夫曼表（`DHT` 段），导致 Android `BitmapFactory.decodeByteArray` 解码失败——`uvcgrab.c` 在帧组装完成后自动检测并注入标准 MJPEG `DHT` 段；
5. **Burst-Grab-Idle 间歇抓帧**：每轮仅拉流抓取 3 帧有效 MJPEG（耗时约 `0.3s`），随即执行 `SET_INTERFACE(alt=0)` 让摄像头进入零带宽低功耗休眠约 `2.4s`，再进行下一轮。相比持续 30fps 拉流，**降低约 85% USB 总线电流与摄像头发热**，彻底消除电视 500mA USB 口供电不足导致的 `ENODEV` 掉线重启。

---

## 二、纯电视本机 AI 推理流水线（`LocalPostureEngine.java`）

模型采用 `YOLOv8n-Pose`（`320×320` 输入，输出 `17` 个 COCO 人体关键点），通过 `ONNX Runtime Android` 在电视本机 CPU 离线运行：

```mermaid
flowchart TD
    A["640x360 MJPEG 帧"] --> B["Pass 1: 0° 原图主推理\n(~345ms, 2 后台线程)"]
    B --> C["暗光自动白平衡 + Gamma 提亮"]
    C --> D{"Pass 1 是否检出人?"}
    D -- "否" --> E["Pass 1b: 0° 提亮图 + 沙发区 1.6x~2.0x 局部放大\n解决暗光下沙发远距小孩漏检"]
    D -- "是" --> F["Pass 2: 90° 逆/顺时针旋转检测\n捕捉完全水平横躺/趴卧"]
    E --> F
    F --> G["重影抑制\n避免旋转通道误叠在已检出端正坐姿上"]
    G --> H["姿态 + 近距红线 + 无人综合判定"]
    H --> I["防抖状态机\n2s 顶部提醒 -> 5s 黑屏静音 -> 1.5s 自动续播"]
```

### 关键算法细节
1. **沙发区局部放大回退（Pass 1b）**：  
   在 `640×360` 画面等比缩放至 `320×320` 时，盘腿坐在较远沙发上的小朋友仅占约 `42×44` 像素，暗光环境下极易漏检为「无人」。当全图未检出人时，引擎自动裁剪沙发区域（`x: 0.06~0.68` 与 `x: 0.44~0.94`，`y: 0.05~0.62`）以 1.6×~2.0× 分辨率重检并逆映射回原图坐标。
2. **90° 旋转横躺检测与重影抑制（Pass 2）**：  
   COCO 数据集以直立人像为主，完全水平平躺的小朋友在 0° 下置信度极低（实测曾低至 `0.036`）。将画面旋转 90° CCW/CW 后再推理，置信度可提升至 `0.47~0.60`。同时针对沙发坐垫横向缝隙引入重影抑制：若旋转候选框与主通道已检出人物重叠率 ≥ `25%`，且不是明确位于大人下方地垫上的独立平躺儿童，则自动丢弃。
3. **近距红线（`tooCloseY`，默认 `0.85`）与沙发大人防误判**：  
   摄像头位于电视端朝向沙发，画面底部（`y → 1.0`）代表越靠近电视。当人物边框底边 `bottom_y ≥ tooCloseY` 或臀部 `hip_y ≥ tooCloseY` 时判定为离电视太近；若检测到臀部位于沙发后排（`hip_y < 0.54`）且仅是大人垂脚导致边框略偏下，则自动豁免。
4. **无人检测与计时无缝衔接**：  
   开启 `pauseOnNobody` 后，若小朋友从「太近/躺卧」直接钻入电视正下方的镜头盲区，状态机会继承此前的异常起始时间 `badSinceMs`，不会因为变成 `nobody` 而重新倒计时。

---

## 三、电视 STR 快速待机（秒开）零冲突设计

在雷鸟 / TCL Android 11 电视上，实测定位到两项操作会导致 STR（Suspend-To-RAM）待机死锁（`ActivityManager-Sleep` 卡住，遥控器无法秒开）：
1. 启用第三方 `AccessibilityService`（无障碍服务）；
2. 将第三方 App 加入 `dumpsys deviceidle whitelist`（电池优化白名单）。

因此本开源项目遵循以下硬性规范：
- **彻底不声明、不启用任何 `AccessibilityService`**；
- **绝不加入 `deviceidle` 白名单**；
- 监听 `Intent.ACTION_SCREEN_OFF`：收到息屏广播立即清除悬浮窗、取消静音、释放 USB UVC 接口、关闭 `:8899` `ServerSocket`；
- 监听 `Intent.ACTION_SCREEN_ON`：延迟 `5 秒` 宽限期后再重启网页与摄像头抓取，让电视底层硬件与远场语音模块无干扰完成唤醒。
