# Luiginette

[![Android CI](https://github.com/zzjin/luiginette/actions/workflows/android.yml/badge.svg)](https://github.com/zzjin/luiginette/actions/workflows/android.yml)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE)

Luiginette 是一款面向 Android 16 及以上设备的 Apple 屏幕共享（Apple Screen Sharing，`RFB 003.889`）客户端，使用 Kotlin 与 Jetpack Compose 构建。它直接连接 macOS 自带的「屏幕共享」服务，无需在 Mac 上安装额外服务端或经过第三方中转，支持 Mac 本地账户 SRP 登录与全程加密、标准模式与高性能虚拟显示器、触控与悬浮 Mac 键盘、原生文件传输、双向剪贴板以及 SSH 隧道与 SFTP 文件浏览。

<p align="center">
  <img src="docs/images/session-landscape.png" alt="Luiginette 横屏全屏高性能远程桌面会话" width="94%" />
  <br />
  <em>横屏全屏会话：高性能 Retina 虚拟显示器自动适配手机屏幕比例，右侧为半透明悬浮控制条。</em>
</p>

## 功能亮点

- **原生 Apple Screen Sharing**：基于 `RFB 003.889` 协议，支持 Mac 本地账户 SRP 认证（服务端未提供时回退 Diffie-Hellman）、服务器证明校验与加密记录层；专注 macOS 原生屏幕共享，不兼容普通 VNC 服务器。
- **高性能模式与虚拟显示器**：支持 HEVC / H.264 视频、AAC-ELD 低延迟音频与 HDR 协商，采用纯 Kotlin/JCA 实现 SRTP/SRTCP（无需 NDK）；支持单个或两个虚拟显示器（第二屏画中画），可按设备屏幕比例自适应并优先开启 Retina（2×），也可匹配 Mac 物理显示器。
- **标准模式**：通过加密 TCP 传输桌面画面，支持全质量与 Adaptive 自适应分块画质、多显示器选择、远端光标、观察 / 控制 / 独占控制模式切换，以及遮挡 Mac 屏幕（幕帘模式）。
- **面向移动端的触控与键盘**：支持桌面触控（服务端支持时自动启用原生多点触控）与触控板模式、双指平滑滚动与缩放、三指切换空间 / Mission Control 手势、中文输入法整句提交、按 Mac 键盘布局匹配键码与 Shift / Option 的实体键盘输入、外接键鼠与手写笔自动识别，以及不压缩画面的六行全尺寸悬浮 Mac 键盘和分组键帽式快捷键面板。
- **文件传输与剪贴板**：支持原生单文件 / 文件夹上传、下载与拖放传输（带传输队列与进度管理，下载自动保存到系统“下载/Luiginette”目录）；每台电脑可选「粘贴时同步」「自动同步」或「关闭」剪贴板同步，支持文本 / HTML。
- **发现、凭据保护与 SSH / SFTP**：支持通过 DNS-SD 发现局域网中的 Mac 或手动添加地址，密码与私钥可通过 Android Keystore（可选生物识别）加密存储；支持基于 SSH 隧道的标准模式连接与 SFTP 远程文件浏览。

## 界面预览

<p align="center">
  <img src="docs/images/session-mac-keyboard.png" alt="竖屏会话与悬浮全尺寸 Mac 键盘" width="30%" />
  &nbsp;&nbsp;
  <img src="docs/images/session-shortcuts.png" alt="竖屏会话与分组键帽式快捷键面板" width="30%" />
  &nbsp;&nbsp;
  <img src="docs/images/session-more.png" alt="会话控制、音频与文件传输面板" width="30%" />
  <br />
  <em>会话交互：六行全尺寸悬浮 Mac 键盘、分组键帽式快捷键面板，以及集成音频 / HDR、控制方式与文件传输的会话面板。</em>
</p>

<p align="center">
  <img src="docs/images/library.png" alt="带实时桌面缩略图的电脑库" width="30%" />
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="docs/images/computer-options.png" alt="连接模式、虚拟显示器与 SSH 隧道选项" width="30%" />
  <br />
  <em>电脑管理：自动保存远程桌面缩略图的电脑库，以及连接模式、Retina 虚拟显示器、HDR 与 SSH 隧道配置。</em>
</p>

## 系统要求

- **Android**：Android 16（API 36）及以上（目标 API 37）
- **Mac**：建议 Apple 芯片 Mac 与 macOS 26 及以上；在「系统设置 → 通用 → 共享 → 屏幕共享」中开启屏幕共享并允许目标账户访问
- **网络**：建议在可信局域网内使用；高性能模式需要 UDP `5900–5902` 可达，请勿将屏幕共享端口直接暴露到公网
- **SSH / SFTP（可选）**：需在 Mac 上同时开启「远程登录」

## 快速开始

1. 在 Mac 上开启「屏幕共享」，确认要登录的 Mac 本地账户在允许访问列表中。
2. 打开 Luiginette，在电脑库中选择局域网发现的 Mac，或点击右上角「＋」手动添加主机名 / 地址（默认端口 `5900`）。
3. 输入 Mac 本地账户名称与密码；密码默认每次询问，也可选择使用 Android Keystore 或生物识别保存在本机。
4. 连接后可通过悬浮控制条切换触控 / 触控板模式、呼出系统键盘 / Mac 键盘 / 快捷键面板、管理文件传输或调整会话控制方式。

> **说明**：默认「自动」连接模式会优先协商高性能模式，网络或设备不支持时自动回落到加密标准模式；会话建立后模式固定，如需更改模式可在电脑编辑页调整后重新连接。本应用不参与系统备份，正式发布构建默认启用系统截屏与任务预览保护。

## 从源码构建

构建环境需要 **JDK 21**（Robolectric API 36/37 测试需要；应用与核心模块输出 JVM 17 字节码）、**Android SDK Platform `android-37.0`**、**Build-Tools `37.0.0`** 与 **Platform-Tools**。

运行单元测试、Lint 并构建调试 APK：

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

构建启用了 R8 裁剪的发布版 APK 与 AAB：

```sh
./gradlew :app:assembleRelease :app:bundleRelease
```

未配置签名环境变量时会输出未签名的 `app-release-unsigned.apk` 与 `app-release.aab`；可通过 `LUIGINETTE_KEYSTORE_FILE`、`LUIGINETTE_KEYSTORE_PASSWORD`、`LUIGINETTE_KEY_ALIAS`（及可选 `LUIGINETTE_KEY_PASSWORD`）在构建时直接签名，或使用 [`scripts/sign-apk.sh`](scripts/sign-apk.sh) 进行 16 KiB 页对齐与本地签名。

## 项目结构

- `core/`：纯 Kotlin/JVM 核心（`Apache-2.0`），包含 `RFB 003.889` 握手与 SRP 认证、记录层与输入加密、标准模式帧缓冲与 Adaptive 分块、输入与视口状态机、纯 Kotlin/JCA SRTP 与高性能媒体管线、原生文件传输、基于 cbssh 的 SSH/SFTP 封装及回环测试夹具。
- `app/`：Android 客户端（`GPL-3.0-or-later`），包含 Jetpack Compose 电脑库与会话界面、NSD 局域网发现、触控与键盘 / IME 处理、`MediaCodec` / `Surface` 视频、`AudioTrack` 低延迟音频以及 Keystore 凭据存储。
- `docs/`：架构设计、界面交互、验证方法与上游实现对照文档。
- `reference/` 与 `scripts/`：上游参考基线同步与构建签名辅助脚本。

## 文档

- [文档索引](docs/README.md)
- [架构与协议设计](docs/architecture.md)
- [界面与交互设计](docs/interaction.md)
- [测试与验证](docs/validation.md)
- [功能范围与上游对照](docs/implementation-gap-analysis.md)
- [上游 Marionette 参考说明](reference/UPSTREAM.md)

## 参与贡献

欢迎提交 Issue 与 Pull Request。参与开发前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，运行自动化测试并遵守许可证边界与隐私规范。如发现安全漏洞，请按 [SECURITY.md](SECURITY.md) 私下报告，切勿在公开渠道附带真实地址、账户、密钥或桌面内容。

## 许可证与致谢

Luiginette 改编自 [Marionette](https://github.com/TuringSoftware/Marionette/tree/46c05fa68e665b038f155c40d884f731fa794669)。`app` 模块及组合安装包采用 [`GPL-3.0-or-later`](LICENSE)，`core` 模块按各文件头标注采用 [`Apache-2.0`](LICENSE-APACHE)。上游版权与第三方组件归属详见 [NOTICE](NOTICE)。
