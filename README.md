# Luiginette

[![Android CI](https://github.com/zzjin/luiginette/actions/workflows/android.yml/badge.svg)](https://github.com/zzjin/luiginette/actions/workflows/android.yml)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE)

Luiginette 是一个面向 Android 16 及以上版本的 Apple 屏幕共享（Apple Screen Sharing，`RFB 003.889`）客户端，使用 Kotlin 和 Jetpack Compose 编写。它直接连接 macOS 自带的“屏幕共享”服务，使用 Mac 本地账户通过 SRP 登录并加密整个会话，支持标准模式与高性能模式、原生文件传输、剪贴板同步以及 SSH 隧道和 SFTP 文件浏览。

> **项目状态**：0.1.x 开发版，核心功能已完成真机连接验证。标准模式、高性能模式（H.264/HEVC 与 HDR 协商、AAC-ELD 音频、单个或两个虚拟显示器）、文件传输、剪贴板、幕帘以及 SSH/SFTP 等均已实现；实际启用的编码、HDR、双显示器和音频路径由设备解码能力与 Mac 协商结果决定。

## 功能特性

- **Apple Screen Sharing 协议**：支持 Mac 账户 SRP 登录（类型 36，缺失时回退到类型 30 的 Diffie-Hellman 登录）、服务器证明校验、加密记录层和加密输入封装。仅支持 Apple 协议，不兼容普通 VNC 服务器。
- **标准模式**：全质量与 Adaptive 画质、多显示器选择、光标形状、只读查看、观察/控制/独占模式、幕帘模式和键盘快捷键目录。
- **高性能模式**：HEVC（支持时优先）与 H.264 视频、AAC-ELD 音频、HDR 协商、单个或两个虚拟显示器，以及周期性接收报告、带宽估计和丢包恢复。虚拟显示器可按设备窗口自适应并优先 Retina，也可匹配 Mac 的物理显示器。
- **媒体实现**：纯 Kotlin/JCA 的 SRTP/SRTCP（RFC 3711 / RFC 6188，`AES_CM_256_HMAC_SHA1_80`）与 Android `MediaCodec` + `AudioTrack` 低延迟播放，无需 NDK 或原生媒体库。
- **输入方式**：触控模拟指针、触控板模式、原生多点触控（服务器支持时）、物理键盘与鼠标、平滑滚动与捏合手势、中文输入法整句提交、修饰键锁定、屏幕辅助键条、Mac 键盘面板和组合键。
- **文件与剪贴板**：原生文件上传、下载和拖放，带进度、取消和下载队列；文本/HTML 剪贴板手动或自动同步；直连桌面可单独登录 SSH 浏览和传输文件，隧道模式则沿用 SSH 登录。
- **发现与电脑库**：通过 DNS-SD 发现局域网中的 Mac，也支持手动添加主机名或地址；电脑配置保存在应用私有 SQLite 中，密码可选保存在 Android Keystore（支持生物识别保护）。
- **SSH 隧道**：基于 ConnectBot SSH 客户端库（cbssh，Kotlin/JVM，Apache-2.0）的轻量封装，支持带口令的 OpenSSH 私钥（`bcrypt_pbkdf`）、未加密的 OpenSSH/PEM 私钥、密码、公钥和键盘交互认证，以及首次信任（TOFU）主机密钥校验和已知主机管理。
- **显示与音频细节**：会话详情显示实际模式、编码、帧率、码率、丢包、控制模式、幕帘和声音状态；自动模式在高性能失败时回落到标准模式，显式高性能模式不会静默降级，会话内不提供模式切换。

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
- 剪贴板默认手动同步，可在设置中改为自动或关闭；设置中还提供自然滚动、默认触控板模式、触控板速度和默认静音。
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
