# 测试与验证

[返回文档索引](README.md) · [架构与协议设计](architecture.md) · [界面与交互设计](interaction.md) · [功能范围与上游对照](implementation-gap-analysis.md)

仓库包含纯 JVM 协议与媒体单元测试、Robolectric Android 界面测试以及可选的本地 `sshd` 集成测试，GitHub Actions 会在每次推送与 Pull Request 时自动执行全部测试、Lint 检查以及调试版 / 发布版打包校验。

## 1. 自动化测试

在配置好 JDK 21 与 Android SDK（`android-37.0`、Build-Tools `37.0.0`）后，运行完整本地检查：

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

- **`core` 模块测试**：基于随仓库附带的 Adaptive 分块样本与回环模拟对端 `ScriptedMac` 离线运行，覆盖 SRP / DH 认证向量、记录层与输入加密（含键码 flags / keyboard type / virtual key code 块布局）、`MacKeyMap` 布局表与 `MacTyping` Shift / Option 组合、`MacVirtualKeyCode` 键位匹配、`0x455` 输入源状态、握手时提前明文剪贴板兼容、标准模式帧缓冲与 Adaptive 解码、High Performance 无流显示器过滤与回落、光标 Resting Nudge、视口与键鼠/触控手势映射、原生多点触控报告编码、`VirtualDisplaySizer` 虚拟显示器尺寸计算、纯 Kotlin SRTP/SRTCP、RTP 重组与 H.264 / HEVC / AAC-ELD 解包、带宽估计与回落状态机、文件传输计划及 SSH 密钥解析。
- **`app` 模块测试**：通过 Robolectric 在 API 36 / 37 环境验证电脑库 SQLite / Keystore 持久化、Compose 界面状态流转、光标叠加、触控与外接键盘/手写笔输入映射、窗口安全区与全屏视口缩放，以及音视频解码适配层的可测逻辑。
- **本地 SSH / SFTP 集成测试（可选）**：当本机装有 `/usr/sbin/sshd` 与 `ssh-keygen` 时，可显式开启真实回环 SSH 隧道与 SFTP 传输验证：

  ```sh
  LUIGINETTE_LIVE_SSH=1 ./gradlew :core:test --rerun --tests 'net.zzjin.luiginette.ssh.*'
  ```

## 2. 真机与真实 Mac 回归要点

涉及协议协商、硬件编解码器、系统网络权限与厂商输入法的改动，建议在非敏感测试 Mac 与实体 Android 设备上完成以下回归检查（切勿向仓库提交真实地址、账户或桌面截图）：

- **连接、认证与权限**：验证局域网 DNS-SD 发现（含 Android 16 发现列表与 Android 17 系统单设备选择器）与手动地址直连；确认 Apple SRP 登录、服务器证明校验与会话选择正常，错误密码或非 Apple VNC 服务端返回准确提示且绝不降级认证。
- **标准模式显示与控制**：检查全质量与 Adaptive 画质下的文本清晰度、窗口拖动与增量矩形更新；验证观察 / 控制 / 独占控制切换，以及标准模式下「遮挡 Mac 屏幕」的开启、留言与恢复。
- **高性能模式与音视频**：在支持高性能模式的 Apple 芯片 Mac 上验证 H.264、HEVC 4:4:4 与 10 位 HDR（视 Android 设备解码能力协商）、AAC-ELD 音频同步与静音/耳机路由切换，以及「适配本设备」（Retina 2×）和双虚拟显示器画中画输入映射。
- **网络异常与平滑回落**：在 UDP 受阻、丢包或端口占用场景下，验证「自动」模式能在连接阶段平滑回落至加密标准模式，显式「高性能」模式能准确提示失败原因；验证手动地址断线后的前台自动重连。
- **输入、外设与窗口变化**：验证桌面触控（含支持机型上的 5 指原生多点触控）与触控板三指空间手势、中文输入法整句提交与标点、单行修饰键锁定、悬浮 Mac 键盘与快捷键面板、物理键鼠与手写笔接入识别，以及在非 US Mac 布局下实体键盘的死键（如德语 `~` / `´`）、Option 快捷键、⌘ 快捷键与输入法标点；同时检查点击 / 滚动后远端光标形状刷新、双击不被 Nudge 打断，以及横竖屏旋转、折叠屏开合、分屏和软键盘弹出时的视口适配与按键释放。
- **文件、剪贴板与 SSH / SFTP**：验证原生文件/文件夹上传下载、拖拽传输与取消清理、下载保存到系统“下载/Luiginette”目录，以及剪贴板同步模式（粘贴时 / 自动 / 关闭）、TOFU 主机指纹核对、口令私钥导入、SSH 隧道连接和独立 SFTP 目录浏览。

## 3. 体验与安全基线

| 维度 | 回归参考基线 |
|---|---|
| 首帧响应 | 局域网已唤醒 Mac 且无需人工弹窗授权时，标准模式 P95 ≤ 5 秒，高性能模式 P95 ≤ 8 秒 |
| 交互与音画 | 局域网持续操作可见延迟稳定（高性能模式目标 P95 ≤ 120 ms），长时间播放音画偏差 ≤ 100 ms 且无累积漂移 |
| 资源与稳定性 | 反复连接/断开及横竖屏旋转后无解码器、音轨、套接字泄漏，无粘滞修饰键或旧帧残留 |
| 安全红线 | 认证或完整性校验失败后继续传输、跨模式泄露凭据、旧输入跨会话重放的容忍次数均为 **0** |
