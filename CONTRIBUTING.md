# 贡献指南（Contributing）

感谢你关注 **TV Posture Guard**！非常欢迎任何形式的贡献，包括但不限于：

1. **反馈实测兼容的电视机型与 USB 摄像头**（提交 Device Compatibility Issue 或直接更新 `docs/HARDWARE_COMPATIBILITY.md`）
2. **修复 Bug 或优化低算力 TV 端姿态检测准确率**
3. **支持更多 ABI（如 `arm64-v8a`）或更多卡通提示动画**

## 开发流程

1. Fork 本仓库并创建特性分支（如 `feat/arm64-support` 或 `fix/uvc-quirk`）
2. 本地准备依赖并编译验证：
   ```bash
   ./scripts/fetch_deps.sh
   ./scripts/build.sh
   ```
3. 提交 PR 前请确认：
   - **不得提交任何个人家庭 IP、密码、私有签名文件（`.jks`/`.keystore`）或含真实人脸的隐私照片**
   - **不得引入 `AccessibilityService` 或 `deviceidle` 白名单**，以免破坏智能电视 STR 快速待机唤醒
   - 在 PR 描述中注明你的实测电视型号、Android 版本与摄像头型号
