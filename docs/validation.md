# 验证设计与验收标准

[返回可行性报告](README.md) · [技术架构](architecture.md) · [界面与输入](interaction.md)

**证据边界：以下是待执行的验收设计，不是测试通过记录。** 目前的依据是上游源文件、测试数据、四张界面截图和平台文档。尚无 Android 工程、安装包、设备跑分或真实 Mac 互通结果。上游在 macOS 虚拟机和实体 Mac 上的观察不等于 Android 端实测。

## 1. 最短的可行性判断路径

不要先移植完整电脑库，也不要先做一个普通 VNC 客户端。先回答两件事：**Android 能不能只靠 Mac 自带服务安全地控制桌面？目标设备能不能在同样前提下播放高性能画面和声音？** 两项判断可以共享认证路径，而离线媒体兼容性验证可提前独立进行。

| 编号 | 要证明的事实 | 通过条件 | 不通过时的决策 |
|---|---|---|---|
| A · 协议一致性 | JVM 与上游理解同一批数据 | 认证测试向量、消息编码和记录层双向一致；分段读取、非法参数、错误证明和被破坏的记录按预期失败 | 暂停接入真实账户，先定位编码、提供者或状态差异；绝不放宽验证 |
| B · 标准模式闭环 | 仅开屏幕共享即可使用 | 获授权的真实 Mac，独立 VNC 密码和远程登录均未开启；Mac 账户登录、确认对端、加密、首帧、增量更新、点击、中文和断开全部成功 | 不能宣称达到免安装原生连接的目标；不能用 VNC 密码替代 |
| C · 设备媒体能力 | 设备可持续解码和播放 Mac 格式 | H.264 在目标真机持续出图，AAC-ELD 由 MediaCodec 解码并通过 Oboe/AAudio 正确发声；HEVC 4:4:4 与 HDR 分开记结果 | 不支持 HEVC 时保留 H.264；音频不正确时有声目标仍未通过 |
| D · 高性能连接 | 控制、媒体和回程反馈真正互通 | 直接 UDP、单虚拟屏、连续 H.264、Mac 实际发声、正确反馈和重协商可同时工作；断开后 Mac 显示恢复 | 明确是库、协商、网络还是设备限制；只能发布经验证的模式，不将标准模式宣传为有声高性能 |
| E · 日常使用 | 真实网络与窗口变动可恢复 | 旋转、输入法、失焦、息屏、弱网和取消均无幽灵会话、粘键、旧输入重放、秘密泄漏或持续黑屏 | 缩小支持范围，保留可复现样本和失败原因；不以演示场景代替稳定性验收 |

B 是最小可用验证，**B、C、D、E 同时成立才支持「在已测设备上有声日用」的结论**。这一结论仍不涵盖双屏、HDR、拖放或全部 Mac 手势。C、D 通过后才值得扩大高性能功能和适配机型范围。

## 2. 可复用的验证材料

| 上游证据 | 可以复用什么 | 不能据此推断什么 |
|---|---|---|
| [SRPLoginTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDCryptoTests/SRPLoginTests.swift)、[CryptoTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDCryptoTests/CryptoTests.swift)、[InputCipherTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDCryptoTests/InputCipherTests.swift) | 独立实现生成的固定会话向量、输入封装、拒绝不合规参数及错误证明的断言；增加 Android 非 ASCII 密码测试 | 仅客户端自己加密再解密成功，不证明与 Mac 互操作 |
| [WireTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/WireTests.swift)、[ServerParserTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/ServerParserTests.swift)、[HostileInputTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/HostileInputTests.swift) | 在本地离线重放合法、截断和越界数据；检查等待更多数据和立即拒绝的区别 | 单次完整读取成功不证明分段传输安全 |
| [ScriptedMacTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMacTests.swift) 和 [BackendConformance](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopCore/Sources/RemoteDesktopConformance/BackendConformance.swift) | 参考脚本对端的事件顺序和断言；逐字节、不同分块、读取跨越加密切换；检查首帧完整、迟订阅、取消、暂停及终止 | Swift 测试本身不能直接由 Android 运行。模拟对端未覆盖的 macOS 版本差异仍需实机确认 |
| [Adaptive 样本](../core/src/test/resources/fixtures/adaptive/)、[AdaptiveTilesTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/AdaptiveTilesTests.swift) | 量化表、分块变化、像素边界及不完整数据处理。对已知坐标检查目标像素和未更新区域 | 几块采样矩形不等于长时间滚动性能 |
| [CapturedOfferTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/CapturedOfferTests.swift)、[SRTPSessionTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftSRTP/Tests/SwiftSRTPTests/SRTPSessionTests.swift) | 固定输入的音视频协商数据逐字节对照；比较独立媒体向量、乱序、重复拒绝、回绕和 SRTCP | 某库提供 SRTP 或 WebRTC API，不代表能满足 Apple 的配置及反馈要求 |
| [H264EndToEndTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/H264EndToEndTests.swift)、[AudioDecoderTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Tests/RemoteDesktopDecodeTests/AudioDecoderTests.swift) | 对照 H.264 参数集与分片、AAC-ELD 测试音和期望输出；使用独立生成且可合法使用的样本 | 上游使用 Apple 系统编码器动态生成数据，仓库并没有因此提供可直接播放的完整 H.264 和声音录制 |
| [HEVC 样本](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Tests/RemoteDesktopDecodeTests/Fixtures)、[VideoDecoderTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Tests/RemoteDesktopDecodeTests/VideoDecoderTests.swift) | `pattern444.h265` 应解出 6 帧 320×240 图像。与 `pattern444-frame5.png` 对照末帧，统一色彩转换后参考上游 PSNR 大于 38 dB 的断言 | 小样本通过不代表 1080p 可持续、支持 10 位或硬件加速；仅能出图但颜色错误也不通过 |
| [MediaStreamReceiverTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/MediaStreamReceiverTests.swift)、[Impairment](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopTransport/Sources/RemoteDesktopTransport/Impairment.swift) | 丢首关键帧、解码失败、重排、静止前丢最后一个包、重新协商及限带宽。只有实际解码成功才允许确认需要确认的画面 | 网络接收完成不等于视频成功解码，桌面静止无新帧不等于失联 |
| [手势测试](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Tests/RemoteDesktopInteractionTests)、[会话恢复测试](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Tests/MarionetteKitTests/SessionResilienceTests.swift)、[UI 流程](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/MarionetteUITests/SessionFlowTests.swift) | 固定时钟重放手势、取消与重连，模拟场景检查控件可达性和状态转换 | 自动化点击不能替代真机手感、折叠铰链和蓝牙外设验证 |

对照样本按来源、版本、适用范围和预期结果登记。只使用公开且许可明确的测试数据或专门生成的非敏感内容；不要把真实桌面、账户、凭据、密钥、设备标识或原始会话录制提交进仓库。

## 3. 真机互通验收

### 基础模式 B

1. 在授权的测试 Mac 上确认仅开启系统屏幕共享，账户在允许名单内；关闭独立 VNC 密码和远程登录。使用专门的非敏感测试桌面。无需在 Mac 安装开发工具、测试代理或抓包服务。
2. 分别测手动地址和服务发现。Android 16 验证发现、信息回调和资源释放；Android 17 在无全局局域网权限时验证系统选择器、已选设备重连、授权撤销和地址变化，分别检查 TCP 与 UDP。再验证申请完整权限后的附近列表和手动连接。区分取消、拒绝授权、网络隔离、电脑休眠、服务未开启。
3. 在受支持的 Mac 上用账户进入同一桌面；若出现会话选择，分别检查同意、拒绝与取消。确认实际是 Apple 标准模式、对端证明已通过、记录层已开启。测试错误密码后由用户改正，确保不尝试其他认证方式。
4. 检查纯色块、文本、窗口移动、菜单开合、滚动、静止后恢复、布局变化。首次画面正确不够，后续矩形更新不得错色、产生透明块或丢失未变部分。
5. 在空白文本窗口依次做定位、拖选、右击、拼音候选、中文整句提交、表情、退格及 Command 组合键。只查看模式下重复操作，不得产生远端输入。断开后回到电脑库，再连接不应出现上次按住的键。

### 高性能 C、D

1. 使用支持高性能的实体 Mac、直接互通的局域网和真实 Android 设备。先单显示器、SDR、H.264；确认该会话实际协商的编码、尺寸和音频格式，不能根据设置页的首选值判定。
2. 对照同一段滚动文字和运动画面观察解码队列、参考帧恢复及延迟。播放已知频率和时长的测试音，确认来自 Mac 而非本机合成，检查左右声道、速度、音高、静音恢复、耳机切换及长时间漂移。
3. 改变窗口尺寸并反复折叠，检查只有最后一次稳定尺寸生效、旧流不覆盖新画面、输入坐标正确。静止桌面至少 30 秒，不应因没有新画面而重拨。退出后检查手机资源回收、Mac 本机显示器和工作区恢复。
4. 在受控测试网络或本地模拟传输中分别测试 UDP 不通、端口占用、乱序、突发丢包、带宽不足和切网。自动模式允许解释后退至加密标准模式，要求高性能时只提示用户选择。媒体路径失败不得触发弱登录或泄露账户。
5. 仅在单屏稳定后增加 HEVC 4:4:4、独立的 10 位 HDR、第二虚拟显示器及外接显示器。逐项记录是否支持，不从一台旗舰设备外推所有 Android 设备。

### Oboe 输出专项 C、D

| 验证 | 方法与通过条件 |
|---|---|
| 单独测输出 | 用相同的已知 PCM 绕开网络和解码，记录打开流后实际采用的 AAudio 性能模式、独占或共享、声道、采样率、每 burst 帧数和缓冲深度。以音频呈现时间戳估算输出排队延迟，不能将一次回调间隔当成端到端延迟。若要声称优于 AudioTrack，需同设备、路由和负载的独立低延迟对照；不为此在产品中维护双后端。 |
| 分离网络与设备缓冲 | 对同一组带时间戳的测试数据分别用 20、40、60 ms 起始水位，设备缓冲先保持一致，再改变设备缓冲。分别记录队列水位、PCM 补静音帧、可获取的设备 XRuns、输出延迟 P50/P95 及音画偏差。选择无持续断音且延迟最低的可复现配置；弱网另报，不以无限加缓冲换取连续。 |
| 回调和生命周期 | 用非 480 帧回调、采样率不一致、独占被拒、系统音频焦点拒绝、分屏、退后台及连续开关流验证。无越界、回调阻塞、关闭后访问或旧 PCM 重播；不因播放失败中断可用画面。 |
| 路由和隐私 | 分别覆盖扬声器、有线或 USB、蓝牙。模拟流断开和 API 37 仅通知路由变化两种事件。切换后重新核对实际参数；拔耳机不自动外放，退后台不重开流。单独报告蓝牙延迟。 |

### 窗口恢复与数据 E

在支持及不支持 `FEATURE_DetachedSurface` 的解码器上，分别验证解绑重绑与重建路径。折叠、旋转、分屏、静止桌面换面后恢复正确画面，原会话不中断；缩放后光标与点击一致。取消预测性返回后仍可操作，不重新拨号。验证电脑库重启和数据库迁移后配置完整，更新地址不会继承其他电脑的凭据，撤销局域网授权不删除已保存电脑。

## 4. 设备、网络与性能矩阵

| 维度 | 最小覆盖 | 特别关注 |
|---|---|---|
| Mac | Apple 芯片实体 Mac，覆盖 macOS 26 与 27；在同一台新 Mac 强制标准模式和模拟 UDP 受阻，不要求 Intel Mac 或旧系统 | 权限、锁屏、其他使用者在场、睡眠唤醒、虚拟屏副作用。上游[环境说明](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#machines)不是本项目的支持版本表 |
| Android | Android 16（API 36）和 Android 17（API 37），至少两个不同芯片平台，包含目标手机；折叠屏功能需真机 | 解码器、GC、温升、厂商输入法、前后台、系统网络许可。模拟器只能补界面与生命周期测试 |
| 网络 | 同一 Wi-Fi 下 IPv4、可用时 IPv6；TCP 可达而 UDP 不通；计费网络；受控丢包 0%、1%、5% 及乱序 | 不能误报为密码错误；检查恢复或有解释地回落，不要求所有丢包率下都维持高性能 |
| 显示与外设 | 竖横屏、分屏、较大字号、TalkBack、软件键盘、蓝牙键鼠；可选外接屏 | 实际大小、黑边、缩放锚点、IME 遮挡、任务切换器隐私、失焦释放和按键重复 |

### 建议的初始质量目标，不是实测数字

基准为已唤醒、已登录的 Mac，稳定局域网，单屏 1920×1080 SDR 或最接近的受支持尺寸。记录实际分辨率、网络类别、系统版本、编解码器类别和测试负载。认证、等待用户许可、唤醒和首帧分开记时。清晰度、声音和延迟必须在同一配置下报告。

| 指标 | 初始判定 | 测量方法 |
|---|---|---|
| 首帧 | 热机、无需等待人工授权时，至少 20 次连接，标准模式 P95 ≤ 5 秒，高性能 P95 ≤ 8 秒 | 从提交有效凭据到当前布局第一张可见完整画面；另报失败次数和连接前等待，超时不得直接丢弃 |
| 可见交互延迟 | 持续操作时，标准模式 P95 ≤ 200 ms，高性能 P95 ≤ 120 ms | 用外部高帧率相机同拍手指和手机端真实远端变化，至少 50 次。不要用本地光标先动或网络 RTT 代替 |
| 声音与画面 | 目标音画偏差绝对值 ≤ 100 ms，连续 30 分钟无持续扩大趋势 | 播放同步闪光与短音的测试内容，比较开始、中间、结束；蓝牙输出单独记录 |
| 恢复与资源 | 20 次连接及断开、10 次旋转或折叠后，无会话泄漏、端口持续占用、粘键或旧帧覆盖 | 观察进程内存、解码器、音轨、文件描述符和未结束任务是否回到稳定范围；持续负载记录温度与掉帧 |
| 安全 | 身份或完整性失败后继续传输、跨模式泄露凭据、旧输入跨会话重放，允许次数均为 0 | 离线负例测试、模拟对端及日志审查。任何一项失败都阻止发布，不以性能豁免 |

应用内部可记录各阶段耗时、丢包率、队列深度、恢复次数、帧提交时间、音频欠载和错误类别。测试结果统一标记「通过 / 失败 / 设备不支持 / 未测」，同时写明实际模式及是否回落；不得把设备不支持算成通过。首轮数据用于校准性能目标，安全与正确性条件不因设备慢而放宽。

## 5. 开发环境边界

现有 Linux 环境可见 OpenJDK 17、`javac` 和 `adb`。在 PATH 和常用 SDK 位置未发现可用的完整 Android 平台、构建工具、`sdkmanager` 或模拟器；也未发现独立的 Gradle、Kotlin 命令。`adb` 单独可用不代表能编译 APK。**文档分析不需要安装任何工具，也不需要在 Mac 上运行上游构建脚本。**

以下为建议的兼容组合，不是已安装或锁定的工程依赖。落地时核对稳定版本和传递依赖，避免动态版本或仅为追新引入预览版。

| 项目 | 选型与验证 |
|---|---|
| 平台与构建 | 最低 API 36，编译与目标 [API 37](https://developer.android.com/about/versions/17/setup-sdk)。[AGP 9.5.3、Gradle Wrapper 9.6.0、JDK 17](https://developer.android.com/build/releases/agp-9-5-0-release-notes) 可作为起点。Android 模块使用 [AGP 内置 Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin)，Compose 编译器插件与实际 Kotlin 版本匹配；[Compose BOM](https://developer.android.com/develop/ui/compose/bom) 管理其覆盖的 UI 库，不管理编译器。 |
| Jetpack | 评估稳定线 [Navigation 3](https://developer.android.com/jetpack/androidx/releases/navigation3)、[Material 3 Adaptive](https://developer.android.com/jetpack/androidx/releases/compose-material3-adaptive)、[Room 3](https://developer.android.com/jetpack/androidx/releases/room3) 与 [DataStore](https://developer.android.com/jetpack/androidx/releases/datastore)。Room 使用匹配的 KSP 和平台 SQLite 驱动，不引入 kapt。 |
| 原生音频 | 纯 JVM 测试与单独的标准模式验证无需 NDK。有声客户端需要 NDK r28 或更新稳定版、CMake 和 [Oboe 1.11.2 的 Prefab 包](https://github.com/google/oboe/blob/1.11.2/docs/GettingStarted.md)。先验 arm64-v8a 真机；检查所有原生库、运行时和最终安装包的 [16 KiB 页对齐及实际运行](https://developer.android.com/guide/practices/page-sizes)，包括从应用包生成的安装包。仅升级 NDK 不能保证预编译依赖合格。 |
