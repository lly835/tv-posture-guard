# 安装与编译指南（Installation & Build Guide）

本指南包含：**AI Agent 一键代装提示词**、**买摄像头前的 3 分钟电视自检清单**、**黑屏与视频暂停真实兼容性说明**、**源码编译安装**与**客厅参数校准**。

---

## 🤖 零基础快捷方式：复制一段话让 AI Agent 自动帮你装

如果你本地使用 **Claude Code / Cursor / Codex / Antigravity** 等编程 AI Agent，只需把电视开好 ADB 调试、查到电视局域网 IP，然后把下面这段话直接发给 AI Agent 即可：

> 请帮我把 `https://github.com/lly835/tv-posture-guard` 部署到我家的安卓智能电视上（电视局域网 IP 为 `<替换成你的电视IP>`）。具体步骤：1）先用 `adb connect <电视IP>:5555` 检查连接，并读取 `ro.build.version.release` 和 `ro.product.cpu.abi` 确认 Android 版本（需 ≥ 7.0）和 CPU 架构（32 位 `armeabi-v7a` 或 64 位 `arm64-v8a`）；2）拉取仓库，按电视架构运行 `./scripts/fetch_deps.sh`（若为 `arm64-v8a` 则加 `INCLUDE_ARM64=1`），并在本地准备好 `app/assets/yolo11n-pose.onnx`（320×320）；3）运行 `./scripts/build.sh` 编译原生 `libuvcgrab.so` 与 APK，再用 `./scripts/install.sh <电视IP>` 安装、授予悬浮窗权限并启动主界面（注意：**严禁**开启无障碍服务或加入 `deviceidle` 电池白名单，避免影响电视 STR 秒开待机）；4）安装完成后帮我调一次 `POST http://<电视IP>:8899/api/posture/benchmark` 测一下电视本机推理耗时，再测试一次 3 秒黑屏遮罩并自动恢复，最后执行 `adb disconnect` 断开连接并告诉我结果和手机扫码管理地址。

---

## 一、买摄像头前：3 分钟电视兼容性自检（无需摄像头也能测）

建议在下单买 USB 摄像头之前，先按下面 4 步验证你的电视能不能正常装、能不能弹黑屏：

### 第 1 步：确认电视能开「开发者模式 / ADB 调试」（最关键门槛）
不同品牌电视路径略有差异，常见开启方式：
- **雷鸟 / TCL**：进入 **设置 → 系统/关于本机**，在「系统信息/版本号」处连续按遥控器方向键或确认键开启开发者选项 / 工厂调试菜单中的 ADB；部分固件需在应用商店或 U 盘安装工具开启。
- **小米 / Redmi 电视**：**设置 → 关于 → 产品型号** 连续按确认键 7 次开启开发者模式 → **账号与安全 → ADB 调试（允许）**。
- **索尼 / 原生 Android TV / 当贝・芝杜盒子**：**设置 → 设备偏好设置 → 关于 → 版本号** 连按 7 次 → **开发者选项 → USB 调试 / 网络调试**。

开启后在电脑终端执行（将 IP 换为电视局域网 IP）：
```bash
adb connect 192.168.1.100:5555
adb -s 192.168.1.100:5555 shell getprop ro.build.version.release
adb -s 192.168.1.100:5555 shell getprop ro.product.cpu.abi
```
- `ro.build.version.release` ≥ `7`（Android 7.0+，API 24+）即符合要求；
- 记住 `ro.product.cpu.abi` 是 `armeabi-v7a`（32 位，绝大多数国产智能电视）还是 `arm64-v8a`（64 位）。

### 第 2 步：无需摄像头，先装 APK 实测「黑屏遮罩 + 视频暂停/静音 + 本机算力」
直接从 GitHub Releases 下载预编译 APK（或按后文源码编译），执行 `./scripts/install.sh <电视IP>` 安装后：
1. **测悬浮黑屏遮罩**：打开电视上的「电视 AI 坐姿守护」，用遥控器点击 **「测试黑屏(3秒)」**——只要屏幕能立刻弹出全屏卡通黑屏遮罩并在 3 秒后自动恢复，说明这台电视的悬浮窗拦截完全可用。
2. **测视频暂停/静音**：打开你家平时给孩子看动画片的视频 App 播放一段视频，手机访问 `http://<电视IP>:8899`，点击 **「测试黑屏暂停」**，观察画面是否被遮住、声音是否立即停止；再点 **「测试坐直续播」** 确认能否顺畅恢复。
3. **测电视本机算力**：在手机网页点击 **「本机算力压测」**，只要单帧平均耗时 `< 1000 ms` 且背景视频不卡顿，就说明电视 CPU 算力完全够用（雷鸟 MT5879 实测约 `345 ms/帧`）。

### 第 3 步：确认电视支持 USB Host
平时把普通 U 盘插到电视 USB 口能正常读取，就说明具备 USB Host 能力；买回免驱 UVC 摄像头插上去，系统弹出「允许应用访问此 USB 设备」提示框即 100% 兼容。

---

## 二、黑屏遮罩与「暂停视频 / 静音」的真实兼容性说明

> **并不是所有安卓电视和所有视频 App 都 100% 表现一致**，请提前了解两层机制：

1. **「黑屏遮罩」是软件全屏遮罩（不是硬件关背光）**
   - 只要电视能授予 `SYSTEM_ALERT_WINDOW`（悬浮窗）权限，**绝大多数标准 Android TV 7.0+ 电视和电视盒子都支持**（很多电视在设置界面隐藏了悬浮窗开关，通过 `install.sh` 里的 `adb shell appops set com.tvposture.guard SYSTEM_ALERT_WINDOW allow` 即可开启）。
   - 极少数深度阉割或强管控系统（如部分广电运营商机顶盒、Android Go 精简版）可能彻底禁止悬浮窗权限，这类设备无法使用悬浮遮罩。
2. **「暂停视频」取决于前台播放器是否遵守安卓规范，本项目内置三层兜底**
   - **第 1 层（瞬态音频焦点 `AUDIOFOCUS_GAIN_TRANSIENT`）+ 第 2 层（系统媒体键 `KEYCODE_MEDIA_PAUSE`）**：遵守 Android 标准媒体协议的播放器（如 B 站 TV、Kodi、Plex、YouTube 及多数主流视频 App）会**真正定格暂停视频画面和声音**。
   - **第 3 层（350ms 自动静音 `STREAM_MUSIC` 兜底）**：部分国产/私有云 TV 播放器会忽略音频焦点也不响应 `KEYCODE_MEDIA_PAUSE`。针对这类 App，本项目会在弹出黑屏遮罩 350ms 后检测到仍有声音时**自动将媒体音量静音**（画面被遮住、声音立刻消失，但视频进度条会在黑屏下继续走）；孩子坐直解除黑屏时立刻恢复原音量。

---

## 三、源码编译环境准备（macOS / Linux）

如果你希望从源码自行编译（或为 `arm64-v8a` 机型编译）：
- **JDK 11+**（`javac`、`keytool`）
- **Android SDK**（包含 `build-tools` 与 `platforms/android-30` 或更高版本）
- **Android NDK**（21+，用于编译 `app/jni/uvcgrab.c` 为 `libuvcgrab.so`）
- **ADB**（Android `platform-tools`）

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"   # macOS 示例
# export ANDROID_HOME="$HOME/Android/Sdk"         # Linux 示例
```

### 1. 下载 ONNX Runtime Android 依赖
```bash
./scripts/fetch_deps.sh
```
若电视为 64 位 `arm64-v8a` 用户态，请运行：
```bash
INCLUDE_ARM64=1 ./scripts/fetch_deps.sh
```

### 2. 导出 YOLO11n-Pose (320×320) ONNX 模型
```bash
pip install ultralytics onnx onnxslim
yolo export model=yolo11n-pose.pt format=onnx imgsz=320 opset=12 simplify=True
mv yolo11n-pose.onnx app/assets/yolo11n-pose.onnx
```

### 3. 一键编译并安装到电视
```bash
./scripts/build.sh
./scripts/install.sh 192.168.1.100   # 替换为你的电视局域网 IP
```
`install.sh` 会自动完成安装、授悬浮窗与相机权限、移除 `deviceidle` 白名单（保障 STR 秒开）、启动一次主界面（防止雷鸟/TCL `FreezeManager` 冻结后台服务）以及断开 ADB。

---

## 四、首次使用与客厅参数校准

1. **授权 USB Host 权限**：将免驱 USB 摄像头插入电视 USB 口，用遥控器在系统弹窗勾选并点击 **「确定」**。
2. **手机扫码打开控制台**：扫描电视主界面二维码，或访问 `http://<电视IP>:8899`。
3. **校准监测区域（ROI）与近距红线（`NEAR LINE`）**：
   - 在手机网页查看 **「实时 AI 骨骼与近距红线预览」**；
   - 调整 **ROI（左/上/右/下）**，避开门口走动的大人；
   - 调整 **近距红线 Y（默认 `0.85`）**，让橙红色虚线刚好落在客厅地垫靠近电视一侧的警戒位置；
   - 点击 **「保存并生效」**，配置立即热更新并持久化。

---

## 五、常见问题排查

| 现象 | 原因与解决方法 |
| :--- | :--- |
| 电视上始终提示「等待授权 USB 直连权限」 | 用遥控器在电视主界面点击 **「USB 授权」**，在系统弹窗按确认；若无弹窗，拔插一次 USB 摄像头。 |
| 手机打不开 `http://<电视IP>:8899` | 确认手机和电视在同一 Wi-Fi；电视息屏待机期间 8899 会自动关闭，亮屏 5 秒后自动恢复。 |
| 触发黑屏时只有顶部提示没有全屏遮罩 | 悬浮窗权限未生效，重新执行 `adb shell appops set com.tvposture.guard SYSTEM_ALERT_WINDOW allow`。 |
| 更新安装后服务被系统冻结 | 某些国产电视在静默 `adb install -r` 后会冻结未手动打开过的 App，执行 `adb shell am start -n com.tvposture.guard/.MainActivity` 启动一次即可。 |
