# Luiginette

Android 16（API 36）及以上的 Apple 屏幕共享客户端。仅支持 Mac 的 `RFB 003.889` 协议：Mac 账户 SRP（类型 36）、有效服务器证明和加密记录层，不兼容老式标准 VNC 服务器。标准模式之外，还实现了单/双腿高性能媒体（HEVC 优先、H.264 回落、AAC-ELD 声音）、SSH 隧道与 SFTP 文件浏览、原生文件传输下载与拖放、幕帘模式和观察/控制/独占模式。

## 安装与试用

在可信局域网使用。测试包使用 Android 调试签名，不适合作为正式分发版。可将构建出的 APK 复制到设备安装，或在已授权 USB 调试、只连接一台测试设备时，在仓库根目录运行：

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.luiginette/.MainActivity
```

1. 在 Mac 打开「系统设置 → 通用 → 共享 → 屏幕共享」，允许测试账户访问。保持 Mac 唤醒，首次试用建议先用一块显示器，打开一个空白文稿。
2. 在 Android 的电脑库里选择当前网络上的电脑，或用「＋」保存主机名或地址，默认端口 5900。Android 17 可以只选择一台 Mac；手动直连或显示整个局域网时按需授权。若发现列表为空，检查无线网络的设备隔离和本地网络授权。
3. 轻点电脑，输入 Mac 本地账户的短名称和密码。密码默认每次询问；也可以在电脑编辑器中选择保存在 Android 密钥库（或指纹/人脸解锁）。密码只以密钥库密文保存在应用私有 SQLite 中，不进构建参数或日志。有人正在使用 Mac 时，按服务器提供的选项请求共享，或登录自己的会话。SSH 隧道开启时，指纹核对与 SSH 密码/密钥登录同样在连接前提示。
4. 检查桌面、窗口移动和颜色。等「正在准备输入」消失后，尝试点击、长按右击、双指滚动、缩放、中文整句、表情和组合键。切到只查看时，远端不应再收到键鼠事件。测试旋转、短暂退后台及静止桌面恢复。
5. 「更多」中可切换高性能模式。与原版连接梯一致：自动模式先尝试高性能，失败或超时回到标准模式；选择“标准”则始终使用标准模式、自适应画质、物理显示器、控制模式（观察/控制/独占）、幕帘模式、键盘快捷键目录与静音。标准模式没有声音，高性能模式有声音。手动收发文本剪贴板外，设置中可把剪贴板改为自动同步或关闭。
6. 「更多 → 文件」可以把单个普通文件发送到 Mac，也可以把 Mac 上的文件/文件夹路径下载到本机再另存到设备；把文件拖到桌面文件夹位置可以放到任意文件夹；Mac 上拖动的文件会弹出接管提示。上传只接受系统文件选择器授权、大小已知且不超过 1 GiB 的文件；取消可能留下部分文件。仅在 Mac 支持、位于控制台并只显示一块屏幕时提供原生多点触控；开启后手指直接传给远端，本地缩放请先关闭此项。开启 SSH 隧道后，文件面板还提供 SFTP 目录浏览、下载与上传。
7. 用「更多 → 断开连接」或系统返回确认断开。反馈问题时只提供系统版本、操作、出错阶段和界面错误类型，勿附账户、地址、密码或远程桌面内容。

高性能模式支持单/双虚拟显示、HEVC（设备支持 HEVC 4:4:4 解码时优先，否则 H.264）与 HDR 协商，并发送周期性的接收报告与带宽反馈；输入仍映射到主显示。高性能解码、HDR 显示与双屏在真机上的表现未经验证。SSH 隧道固定标准模式（无声音），支持带口令的 OpenSSH 私钥（bcrypt）及未加密的 OpenSSH/PEM 私钥。电脑库保存在应用私有 SQLite 中；桌面预览不保存。应用禁止截屏和备份。临时断网时，手动地址可有限次前台重拨；通过发现连接的目标需重新选择，避免复用过期的网络授权。

## 构建与验证

使用 JDK 21（Robolectric API 36/37 需要；应用和核心输出 JVM 17 字节码），Android SDK Platform `android-37.0`、Build Tools `37.0.0`、Platform Tools。用 Android Studio 直接打开仓库根目录，或设置 `JAVA_HOME` 和 `ANDROID_HOME` 后在根目录运行：

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose app/build/outputs/apk/debug/app-debug.apk
```

打包发布版（已启用 R8 代码与资源裁剪）可运行：

```sh
./gradlew :app:assembleRelease :app:bundleRelease
```

未配置签名环境变量时，上述命令生成未签名的 `app/build/outputs/apk/release/app-release-unsigned.apk`、`app/build/outputs/bundle/release/app-release.aab` 与 R8 映射文件 `app/build/outputs/mapping/release/mapping.txt`。如需在构建时直接签名，可传入环境变量 `LUIGINETTE_KEYSTORE_FILE`、`LUIGINETTE_KEYSTORE_PASSWORD`、`LUIGINETTE_KEY_ALIAS`（及可选 `LUIGINETTE_KEY_PASSWORD`，未设置时复用 keystore 密码；亦支持 `LUIGINETTE_VERSION_CODE` / `LUIGINETTE_VERSION_NAME` 覆盖版本号）；或使用 `./scripts/sign-apk.sh <unsigned-apk> [output-apk]` 对未签名 APK 做 16 KiB 页对齐与本地签名。

GitHub Actions 工作流（[.github/workflows/android.yml](.github/workflows/android.yml)）参考上游 Marionette 的双任务结构，在分支推送、PR 和手动触发时并行运行：
- **`Test & Lint`**：执行 `:core:test`、`:app:testDebugUnitTest`、`:app:lintDebug`，汇总结果并上传测试与 Lint 报告。
- **`Package Android`**：打包并校验 `app-debug.apk`、发布版 APK 与 AAB，上传构件（保留 30 天）。在仓库 Secrets 中配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`（及可选 `ANDROID_KEY_PASSWORD`）后自动签发已签名发布包，未配置时默认产出未签名发布包。

调试构建产物为 `app/build/outputs/apk/debug/app-debug.apk`；只构建调试安装包可运行 `./gradlew :app:assembleDebug`。首次构建需要下载 Gradle、Maven 组件，界面测试还需下载 Robolectric 平台镜像。Adaptive 分块测试样本已随仓置于 `core/src/test/resources/fixtures/adaptive/`，测试无需额外下载上游仓库；如需在本地浅克隆上游 Swift 参考源码与协议文档对照，可运行 `./scripts/sync-reference.sh`（详见 [reference/UPSTREAM.md](reference/UPSTREAM.md)）。

- `core`：纯 Kotlin 协议编码、认证、记录层、显示器与分块、输入和会话、高性能媒体（SRTP/RTP/带宽反馈）、文件传输与拖放、SSH/SFTP 客户端。`testFixtures` 的模拟 Mac 只接受本机回环连接，独立计算服务器证明，不进入 APK。
- `app`：Compose 电脑库、发现和系统权限、登录及 SSH 提示界面、触摸与键鼠、IME、Surface 和存储访问框架、密钥库密码与 SSH 密钥/已知主机存储、设置。Robolectric 测试使用回环对端，不发现或登录真实 Mac；SSH/SFTP 有环境门控的本地 sshd 集成测试（`LUIGINETTE_LIVE_SSH=1`）。
- JVM 测试和模拟界面测试不能证明真实 Mac 协商、Android 系统密码提供者、硬件显示效果、厂商输入法、网络授权或性能。真机检查见[验证设计](docs/validation.md)，实现对齐进展见[范围与差距矩阵](docs/implementation-gap-analysis.md)；协议依据见[上游协议参考](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md)。

## 文档与参考

- [可行性与设计总览](docs/README.md)
- [技术架构与协议设计](docs/architecture.md)
- [界面与输入设计](docs/interaction.md)
- [验证设计与验收标准](docs/validation.md)
- [实现对齐与范围矩阵](docs/implementation-gap-analysis.md)
- [上游参考基线与本地同步说明](reference/UPSTREAM.md)

## 许可

Luiginette 客户端改编自 [Marionette](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac)。应用（`app`）及组合安装包采用 `GPL-3.0-or-later`，核心（`core`）按各文件标注采用 `Apache-2.0`。原作者和第三方归属见仓库根目录的 [NOTICE](NOTICE)、[LICENSE](LICENSE) 和 [LICENSE-APACHE](LICENSE-APACHE)。
