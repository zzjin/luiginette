# Luiginette

[![Android CI](https://github.com/zzjin/luiginette/actions/workflows/android.yml/badge.svg)](https://github.com/zzjin/luiginette/actions/workflows/android.yml)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE)

Luiginette 是一个面向 Android 16 及以上版本的 Apple 屏幕共享（Apple Screen Sharing，`RFB 003.889`）客户端，使用 Kotlin 和 Jetpack Compose 编写。它直接连接 macOS 自带的“屏幕共享”服务，使用 Mac 本地账户通过 SRP 登录并加密整个会话，支持标准模式与高性能模式、原生文件传输、剪贴板同步以及 SSH 隧道和 SFTP 文件浏览。

> **项目状态**：0.1.x 开发版，核心功能已完成真机连接验证。标准模式、高性能模式（H.264/HEVC 与 HDR 协商、AAC-ELD 音频、单个或两个虚拟显示器）、文件传输、剪贴板、遮挡 Mac 屏幕（原幕帘模式）以及 SSH/SFTP 等均已实现；实际启用的编码、HDR、双显示器和音频路径由设备解码能力与 Mac 协商结果决定。

## 功能特性

- **Apple Screen Sharing 协议**：支持 Mac 账户 SRP 登录（类型 36，缺失时回退到类型 30 的 Diffie-Hellman 登录）、服务器证明校验、加密记录层和加密输入封装。仅支持 Apple 协议，不兼容普通 VNC 服务器。
- **标准模式**：全质量与 Adaptive 画质、多显示器选择、光标形状、只读查看、观察/控制/独占模式、遮挡 Mac 屏幕（原幕帘模式）和统一键盘面板（系统键盘 / Mac 键盘 / 快捷键）。
- **高性能模式**：HEVC（支持时优先）与 H.264 视频、AAC-ELD 音频、HDR 协商、单个或两个虚拟显示器，以及周期性接收报告、带宽估计和丢包恢复。虚拟显示器可按设备窗口自适应并优先 Retina，也可匹配 Mac 的物理显示器。
- **媒体实现**：纯 Kotlin/JCA 的 SRTP/SRTCP（RFC 3711 / RFC 6188，`AES_CM_256_HMAC_SHA1_80`）与 Android `MediaCodec` + `AudioTrack` 低延迟播放，无需 NDK 或原生媒体库。
- **输入方式**：触控模拟指针、触控板模式、原生多点触控（服务器支持时）、物理键盘/鼠标与手写笔（含外接键盘与手写笔自动识别）、平滑滚动、触控板捏合/旋转与三指切换空间手势、中文输入法整句提交、修饰键锁定、单行屏幕辅助键条、悬浮 Mac 键盘面板和分组键帽式快捷键面板。
- **文件与剪贴板**：原生文件上传、下载和拖放，带进度、取消和下载队列；文本/HTML 剪贴板在开启共享后自动双向同步；直连桌面可单独登录 SSH 浏览和传输文件，隧道模式则沿用 SSH 登录。
- **发现与电脑库**：通过 DNS-SD 发现局域网中的 Mac，也支持手动添加主机名或地址；电脑配置保存在应用私有 SQLite 中，密码可选保存在 Android Keystore（支持生物识别保护）。
- **SSH 隧道**：基于 ConnectBot SSH 客户端库（cbssh，Kotlin/JVM，Apache-2.0）的轻量封装，支持带口令的 OpenSSH 私钥（`bcrypt_pbkdf`）、未加密的 OpenSSH/PEM 私钥、密码、公钥和键盘交互认证，以及首次信任（TOFU）主机密钥校验和已知主机管理。
- **显示与音频细节**：会话详情显示实际模式、编码、帧率、码率、丢包、控制模式、遮挡 Mac 屏幕和声音状态；自动模式在高性能失败时回落到标准模式，显式高性能模式不会静默降级，会话内不提供模式切换。

## 系统要求

### 运行环境

- **Android**：Android 16（API 36）及以上；目标 API 37。
- **Mac**：面向 Apple 芯片 Mac 与 macOS 26 及以上设计；服务端实际能力以连接协商结果为准。
- **Mac 设置**：在“系统设置 → 通用 → 共享 → 屏幕共享”中开启屏幕共享，并允许要登录的账户访问。使用 SSH 隧道或 SFTP 时还需开启“远程登录”。
- **网络**：建议在可信局域网内使用。高性能模式需要 UDP 5900–5902 可达；请勿将屏幕共享端口直接映射到公网。

### 构建环境

- JDK 21（Robolectric 在 API 36/37 上需要；应用和核心模块输出 JVM 17 字节码）
- Android SDK Platform `android-37.0`
- Android SDK Build-Tools `37.0.0`
- Android SDK Platform-Tools（安装调试包时需要 `adb`）

## 下载与安装

目前尚未发布正式版本。可以通过持续集成生成的 `Luiginette-debug-apk` 构建产物，或从源码构建调试 APK：

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

调试包使用 Android 调试签名，且允许截屏以便排查问题，不适合作为正式分发版本。

## 使用

1. 在 Mac 上开启“屏幕共享”并允许目标账户访问。
2. 打开 Luiginette，在电脑库中选择当前网络发现的 Mac，或点击“＋”手动添加主机名/地址（默认端口 `5900`）。
3. 输入 Mac 本地账户的短名称和密码。密码默认每次询问，也可以在电脑编辑器中选择用 Android Keystore（或生物识别）保存。
4. 连接后通过画面上的控制条使用键盘、剪贴板、文件、显示设置和断开等操作。
5. 如需 SSH 隧道，在电脑编辑器开启隧道。只需 SFTP 时可直接在会话的文件面板登录 SSH。首次连接请核对服务器指纹；文件登录仅在 SSH 账户与桌面账户一致时尝试本次桌面密码。

补充说明：

- 标准模式通过加密 TCP 传输画面，没有声音；高性能模式提供声音和虚拟显示器。自动模式在连接阶段直接协商高性能，失败时回落到标准模式；显式选择“高性能”时只提示失败原因。会话内不提供模式切换，需要时在电脑设置中修改模式后重新连接。
- 高性能虚拟显示器可按当前设备窗口大小自动调整并优先 Retina，也可以选择匹配 Mac 的实际显示器；第二块虚拟显示器以画中画显示，并支持独立的输入映射。
- Android 17 上由系统本地网络选择器授权单台 Mac；显示附近全部电脑或手动连接未授权地址时，才会按需请求本地网络权限。
- 每台电脑的共享剪贴板默认开启（自动双向同步），可在电脑设置中关闭；全局设置中还提供自然滚动、默认触控板模式、触控板速度和默认静音。
- 本应用不参与系统备份；正式构建会禁止截屏和最近任务预览。调试构建保留截屏能力，仅用于开发排查。

## 从源码构建

需要 JDK 21（Robolectric API 36/37 需要；应用和核心输出 JVM 17 字节码）、Android SDK Platform `android-37.0`、Build-Tools `37.0.0` 和 Platform Tools。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后，在仓库根目录运行：

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

也可以直接用 Android Studio 打开仓库根目录。调试构建产物位于 `app/build/outputs/apk/debug/app-debug.apk`；仅构建调试安装包可运行 `./gradlew :app:assembleDebug`。首次构建需要下载 Gradle 与 Maven 依赖，界面测试还需要下载 Robolectric 平台镜像。

打包发布版（已启用 R8 代码与资源裁剪）可运行：

```sh
./gradlew :app:assembleRelease :app:bundleRelease
```

未配置签名环境变量时，上述命令生成未签名的 `app/build/outputs/apk/release/app-release-unsigned.apk`、`app/build/outputs/bundle/release/app-release.aab` 与 R8 映射文件 `app/build/outputs/mapping/release/mapping.txt`。如需在构建时直接签名，可传入环境变量 `LUIGINETTE_KEYSTORE_FILE`、`LUIGINETTE_KEYSTORE_PASSWORD`、`LUIGINETTE_KEY_ALIAS`（及可选 `LUIGINETTE_KEY_PASSWORD`，未设置时复用 keystore 密码；亦支持 `LUIGINETTE_VERSION_CODE` / `LUIGINETTE_VERSION_NAME` 覆盖版本号）；或使用 `./scripts/sign-apk.sh <unsigned-apk> [output-apk]` 对未签名 APK 做 16 KiB 页对齐与本地签名。

GitHub Actions 工作流（[.github/workflows/android.yml](.github/workflows/android.yml)）参考上游 Marionette 的双任务结构，在分支推送、PR 和手动触发时并行运行：

- **`Test & Lint`**：执行 `:core:test`、`:app:testDebugUnitTest`、`:app:lintDebug`，汇总结果并上传测试与 Lint 报告。
- **`Package Android`**：打包并校验 `app-debug.apk`、发布版 APK 与 AAB，上传构件（保留 30 天）。在仓库 Secrets 中配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`（及可选 `ANDROID_KEY_PASSWORD`）后自动签发已签名发布包，未配置时默认产出未签名发布包。

Adaptive 分块测试样本已随仓库放在 `core/src/test/resources/fixtures/adaptive/`，测试无需额外下载上游仓库。如需在本地查看上游 Swift 源码和协议文档，可运行 `./scripts/sync-reference.sh`，详见 [reference/UPSTREAM.md](reference/UPSTREAM.md)。

## 本地预览与交互调试（apksim）

Google Android CLI 内置了实验性的 `apksim`（内部称 `droidsim`）：在 Linux x86_64 或 macOS 上以单进程直接运行 APK，不需要模拟器、AVD 或 KVM。可以用它快速预览界面、识别控件、模拟输入和查看日志，适合本地界面回归与交互排查。

> `android apksim` 是 Google 官方 Android CLI 的功能；第三方同名项目 `aglose/apksim` 不是同一个程序。

先按 [Android CLI 下载页](https://developer.android.com/tools/agents/android-cli/download) 安装 `android`（Linux x86_64 可全局安装到 `/usr/local/bin/android`），然后启用该实验命令：

```sh
# Linux x86_64 全局安装示例；macOS 或其他平台请使用官方下载页对应命令
curl -fsSL https://dl.google.com/android/cli/latest/linux_x86_64/install_root.sh | bash

# 首次运行会下载约 320 MB 的 Android 17（API 37）运行包
ANDROID_CLI_APKSIM=1 android apksim -- --help
ANDROID_CLI_APKSIM=1 android apksim -- version
```

### 启动与预览

```sh
./gradlew :app:assembleDebug

# 无图形桌面或通过 SSH 运行时加 --headless；否则会打开独立桌面窗口
ANDROID_CLI_APKSIM=1 android apksim -- --headless --instance luiginette \
  app/build/outputs/apk/debug/app-debug.apk
```

常用选项：

- `--instance NAME`：独立数据沙盒，位于 `~/.apksim/run/NAME`；默认使用包名。
- `--profile phone|phone-small|foldable|tablet|tv|wear|auto`：切换设备配置（默认 `phone`，1080×2400、420 dpi、en-US、浅色、API 37）。
- `--fresh`：清空该实例的应用数据后启动；`--timeout SEC`：限时运行（超时退出码 `124`）。
- `--renderer software`：GPU/EGL 不可用时改用软件渲染；`--system-bars`：显示模拟的状态栏和导航栏。
- `--debug`：在 `127.0.0.1:8700` 等待 JDWP 调试器（`--jdwp-port N` 可改端口）。

### 识别控件、交互与调试

另开一个终端，使用 `ANDROID_CLI_APKSIM=1 android apksim --` 前缀调用以下开发者命令（`INSTANCE` 为启动时的实例名；只有一个运行实例时可省略）：

```sh
# 截图预览（PNG）；FILE 为 - 时输出到标准输出
ANDROID_CLI_APKSIM=1 android apksim -- screenshot luiginette /tmp/luiginette.png

# 导出控件树 JSON：包含 class、text、contentDescription、resourceId 与 bounds
ANDROID_CLI_APKSIM=1 android apksim -- ctl luiginette dump-views

# 触控、滑动、滚动、捏合、按键与文本输入（坐标使用显示像素）
ANDROID_CLI_APKSIM=1 android apksim -- input luiginette tap 540 763
ANDROID_CLI_APKSIM=1 android apksim -- input luiginette swipe 540 1800 540 600 300
ANDROID_CLI_APKSIM=1 android apksim -- input luiginette scroll 540 1200 -600
ANDROID_CLI_APKSIM=1 android apksim -- input luiginette key BACK
ANDROID_CLI_APKSIM=1 android apksim -- input luiginette text dev

# 旋转显示、检查 Activity/窗口/包状态、读取应用日志
ANDROID_CLI_APKSIM=1 android apksim -- rotate luiginette left
ANDROID_CLI_APKSIM=1 android apksim -- dumpsys --instance luiginette activity processes
ANDROID_CLI_APKSIM=1 android apksim -- dumpsys --instance luiginette window windows
ANDROID_CLI_APKSIM=1 android apksim -- logcat luiginette -t 200

# 启动 Activity、结束进程或退出实例
ANDROID_CLI_APKSIM=1 android apksim -- am --instance luiginette start -n net.zzjin.luiginette/.MainActivity
ANDROID_CLI_APKSIM=1 android apksim -- am --instance luiginette force-stop net.zzjin.luiginette
ANDROID_CLI_APKSIM=1 android apksim -- ctl luiginette quit
```

- `ctl <instance>` 还支持 `windows`、`window`、`display`、`back`、`logcat` 和 `quit`，可查看运行状态。
- `android apksim -- adbd --port 5600` 可让现有 `adb` 连接到运行中的实例；`am --instance <instance> instrument ...` 可运行 `androidTest` 仪器测试。
- 退出码：`0` 应用正常结束或窗口关闭，`1` 崩溃/致命信号，`2` 无法启动，`3` 主线程 ANR，`124` 超时。
- 截图可用于确认布局与交互结果；截图、日志和临时脚本不要提交到仓库，也不得包含真实 Mac、账户或桌面内容。

`apksim` 运行 Android 17（API 37）框架并模拟系统服务，不包含 Google Play 服务或真实设备硬件能力。它适合验证布局、控件树、本地交互状态和崩溃日志，**不能替代**真实 Mac 与实体 Android 设备上的屏幕共享连接、MediaCodec/音频输出、网络权限和厂商输入法回归。

本地联调真实测试 Mac 时，如果仓库根目录存在被 Git 忽略的 `.config/apksim-local-mac.md`，先读取其中记录的本机测试 Mac 连接参数、启动步骤和测试约定；该文件及其中的地址、账户、密码和桌面信息只留在本地，不得提交、引用到受版本控制的文件，也不得出现在日志、截图或提交说明中。全新克隆或 CI 环境不会包含此文件。

## 项目结构

- `core/`：纯 Kotlin/JVM 核心（Apache-2.0），包含协议帧与认证、记录层与输入加密、标准模式显示与 Adaptive 分块、输入与会话状态机、纯 Kotlin/JCA SRTP 与高性能媒体管线、文件传输、基于 cbssh 的 SSH/SFTP 客户端薄封装，以及测试用的模拟 Mac 对端。
- `app/`：Android 客户端（GPL-3.0-or-later），包含 Compose 电脑库与会话界面、NSD 发现、系统权限、触摸与键盘/IME、MediaCodec/Surface 视频、AudioTrack 低延迟音频、Keystore 密码与 SSH 密钥存储。
- `docs/`：架构、界面与输入、测试验证以及上游对照文档。
- `reference/`：上游 Marionette 基线与按需拉取参考源码的说明。
- `scripts/`：辅助脚本（同步上游参考仓库）。

## 文档

- [文档索引](docs/README.md)
- [架构与协议设计](docs/architecture.md)
- [界面与输入](docs/interaction.md)
- [测试与验证](docs/validation.md)
- [上游对照与实现状态](docs/implementation-gap-analysis.md)
- [上游 Marionette 参考说明](reference/UPSTREAM.md)
- [Apple Screen Sharing 协议参考](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md)

## 参与贡献

欢迎提交 Issue 和 Pull Request。提交前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，运行相关测试并遵守许可与隐私约定。发现安全问题时，请按 [SECURITY.md](SECURITY.md) 私下报告，不要在公开 Issue 中附带账户、地址、密码、密钥或远程桌面内容。

## 许可证与致谢

Luiginette 改编自 [Marionette](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac)。`app` 模块及组合安装包采用 `GPL-3.0-or-later`，`core` 模块按各文件标注采用 `Apache-2.0`。上游版权与第三方归属见 [NOTICE](NOTICE)、[LICENSE](LICENSE) 和 [LICENSE-APACHE](LICENSE-APACHE)。
