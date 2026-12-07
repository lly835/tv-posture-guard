# 安装与编译指南（Installation & Build Guide）

本指南涵盖**源码编译**、**电视 ADB 安装**、**USB 摄像头授权**与**客厅参数校准**的完整流程。

---

## 一、准备工作

### 1. 硬件准备
- 一台运行 **Android TV 7.0+（API 24+）** 的智能电视（已实测雷鸟 FFALCON Android 11 / MT5879）
- 一个**支持 MJPEG 输出的免驱 USB UVC 摄像头**（几十元普通网课摄像头即可，建议支架固定在电视顶部正中央或正下方居中位置，视角覆盖沙发与前方地垫）

### 2. 开启电视 ADB 调试
不同品牌电视路径略有差异，以雷鸟 / TCL 为例：
1. 进入电视 **设置 → 关于本机 / 系统信息**，连续按遥控器确认键开启 **开发者选项**（或通过工厂/应用菜单开启 ADB 调试）。
2. 记录电视的局域网 IP（在 **设置 → 网络 → 网络详情** 中查看，建议在路由器中为电视绑定静态 IP）。

### 3. 电脑端编译环境（macOS / Linux）
- **JDK 11+**（`javac`、`keytool`）
- **Android SDK**（包含 `build-tools` 与 `platforms/android-30` 或更高版本）
- **Android NDK**（21+，用于编译 `app/jni/uvcgrab.c` 为 `libuvcgrab.so`）
- **ADB**（Android `platform-tools`）

```bash
# 检查环境变量
export ANDROID_HOME="$HOME/Library/Android/sdk"   # macOS 示例
# export ANDROID_HOME="$HOME/Android/Sdk"         # Linux 示例
```

---

## 二、下载依赖与导出模型

项目 Git 仓库默认不包含大体积的第三方 `.so` 与 `.onnx` 文件，首次编译前执行：

### 1. 下载 ONNX Runtime Android
```bash
./scripts/fetch_deps.sh
```
> 若你的电视是 64 位 Android 用户态（可通过 `adb shell getprop ro.product.cpu.abi` 查看，返回 `arm64-v8a`），请运行：
> ```bash
> INCLUDE_ARM64=1 ./scripts/fetch_deps.sh
> ```

### 2. 导出 YOLOv8n-Pose (320×320) ONNX 模型
```bash
pip install ultralytics onnx onnxsim
yolo export model=yolov8n-pose.pt format=onnx imgsz=320 opset=12 simplify=True
mv yolov8n-pose.onnx app/assets/yolov8n-pose.onnx
```
确认以下文件已就位：
- `app/libs/onnxruntime-android.jar`
- `app/jniLibs/armeabi-v7a/libonnxruntime.so`
- `app/jniLibs/armeabi-v7a/libonnxruntime4j_jni.so`
- `app/assets/yolov8n-pose.onnx`（约 12.8 MB）

---

## 三、一键编译与安装

### 1. 编译 APK
```bash
./scripts/build.sh
```
编译成功后会在 `build/tv-posture-guard.apk` 生成已签名 APK（首次运行会自动生成本地调试签名 `build/debug.keystore`）。

### 2. 通过 ADB 安装到电视
```bash
./scripts/install.sh 192.168.1.100   # 替换为你的电视局域网 IP
```
脚本会自动完成：
1. `adb install -r` 安装 APK；
2. 授予 `SYSTEM_ALERT_WINDOW`（悬浮黑屏遮罩）与 `CAMERA` 权限；
3. 确保不加入 `deviceidle` 白名单（保护电视 STR 秒开待机）；
4. 启动一次主界面激活后台前台服务（避免雷鸟/TCL 的 `FreezeManager` 冻结新装应用）；
5. 断开 ADB 连接。

---

## 四、首次使用与客厅校准

1. **授权 USB Host 权限**：将 USB 摄像头插入电视 USB 接口，电视屏幕会弹出系统 USB 权限确认框，用遥控器勾选默认允许并点 **「确定」**。
2. **手机打开控制台**：用手机扫描电视屏幕上的二维码，或浏览器访问 `http://<电视IP>:8899`。
3. **测试本机算力**：点击 **「本机算力压测」**，确认单帧耗时正常（雷鸟 MT5879 实测约 `345 ms/帧`）。
4. **校准监测区域（ROI）与近距红线（`NEAR LINE`）**：
   - 在手机网页查看 **「实时 AI 骨骼与近距红线预览」**；
   - 调整 **ROI（左/上/右/下）**，避开门口频繁走动的大人；
   - 调整 **近距红线 Y（默认 `0.85`）**，让橙红色虚线刚好落在客厅地垫靠近电视一侧的警戒位置；
   - 点击 **「保存并生效」**，配置立即热更新并持久化。

---

## 五、常见问题排查

| 现象 | 原因与解决方法 |
| :--- | :--- |
| 电视上始终提示「等待授权 USB 直连权限」 | 用遥控器在电视主界面点击 **「USB 授权」** 按钮，在系统弹窗按确认；若仍无弹窗，拔插一次 USB 摄像头。 |
| 手机打不开 `http://<电视IP>:8899` | 确认手机和电视在同一 Wi-Fi 网段；电视息屏待机期间 8899 会自动关闭，亮屏 5 秒后自动恢复。 |
| 触发黑屏时只有顶部提示没有全屏遮罩 | 悬浮窗权限未生效，重新执行 `adb shell appops set com.tvposture.guard SYSTEM_ALERT_WINDOW allow`。 |
| 更新安装后服务被系统冻结 | 某些国产电视在静默 `adb install -r` 后会冻结未手动打开过的 App，执行 `adb shell am start -n com.tvposture.guard/.MainActivity` 启动一次即可。 |
