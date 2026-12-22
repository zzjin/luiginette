# 界面与输入设计：哪些体验需要一致

[返回可行性报告](README.md) · [技术架构](architecture.md) · [验证标准](validation.md)

**还原的单位是一次操作。** 在 Android 上，用户应能像在 Marionette 中一样找到 Mac、确认正在控制哪个会话、调出修饰键、平移放大的桌面、在不中断连接的情况下折叠设备。系统键盘、文件选择器、权限对话框和返回行为遵循 Android，不要求苹果控件的像素级复制。

## 1. 对照基准

下列图片来自上游仓库，只是对照图，不是 Android 截图。四个取景分别验证信息层级、控制条、IME 和折叠姿态；原版照片、壁纸、图标不作为发布素材。

| 对照取景（上游链接） | 验证重点 |
|---|---|
| [电脑库（duo-library.jpg）](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/images/duo-library.jpg) | 保存的电脑在前，附近的电脑在后 |
| [远程桌面（duo-session.jpg）](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/images/duo-session.jpg) | 桌面铺满可用空间，控制条浮于一侧 |
| [系统键盘和修饰键（duo-keyboard.jpg）](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/images/duo-keyboard.jpg) | 竖屏会话中深色按键条紧贴系统键盘 |
| [半展开输入面板（duo-laptop-pose.jpg）](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/images/duo-laptop-pose.jpg) | 半展开会话上方远程桌面、下方全键盘 |

## 2. 从电脑库进入会话

| 界面 | 默认内容与主要动作 | 异常与退出 |
|---|---|---|
| 电脑库 | 已保存电脑网格在前，「当前网络」在后。工具栏提供添加和更多，卡片轻点连接，长按或菜单编辑、删除。保存项显示名称、最近连接时间；发现项显示名称和地址。 | 空库显示「添加电脑」，不要求先允许发现。无结果、无权限和网络不可达分别说明。删除需确认，并清理关联凭据和缩略图。 |
| 添加或编辑 | 名称可选；主机或地址必填，端口默认 5900。账户、只查看、显示方式和剪贴板独立设置。高级项按能力展开，连接时才需要密码。 | 就地提示端口和地址格式错误，兼容主机名、IPv4 与带端口的方括号 IPv6。返回时有改动才询问是否放弃。 |
| 连接进度 | 显示目标电脑、当前阶段和取消；阶段包括连接、验证账户、等待许可、准备显示器、启动媒体。进度未完成时避免重复拨号。 | 取消应立即回到电脑库。权限错误提供授权说明；密码错误允许重新输入；安全验证失败只允许结束并检查目标。 |
| 登录和选择会话 | 原生安全输入框，默认不保存密码。若服务器提供选择，解释「请求共享当前屏幕」和「登录自己的会话」的差别，仅展示获准的选项。 | 等待对方确认可取消；被拒绝不自动改选其他会话。不把生物识别当作远端登录。 |
| 已连接 | 画面优先；会话详情可见实际模式、加密状态、显示器、只读状态和声音状态。控制条支持收起。 | 失联时冻结最后画面并覆盖「正在重新连接」，禁止操作旧画面；重试耗尽提供重试、编辑、返回。退后台时遮蔽画面。 |

参考：[LibraryView](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Library/LibraryView.swift)、[ComputerCard](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Library/ComputerCard.swift)、[ComputerEditorView](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Editor/ComputerEditorView.swift)、[PromptSheets](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Session/PromptSheets.swift)、[SessionUIState](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Sources/MarionetteKit/SessionUIState.swift)。

### 添加电脑与局域网授权

Android 17 默认提供「选择一台 Mac」，由系统选择器授予该设备的访问权。仅有单台授权时，电脑库显示保存项和已授权服务，不把它们标为全部附近设备。用户主动选择「显示附近所有电脑」或手动连接未授权的局域网地址时，再解释并请求本地网络权限。取消选择器回到原页，不随即索取更广权限。若授权被撤回，保留配置并提示重新选择。Android 16 没有该选择器能力时使用应用内发现列表。

### 视觉和布局约束

- 电脑库用系统字体、浅深色主题和低干扰背景，远程桌面周围保持黑色。卡片预览沿用 16:10；未开启缩略图时显示设备占位图。只把发现状态表述为「当前网络可见」，不能把它误报成已经验证或必然可连接。
- 手机通常两列，建议 16 dp 外边距、16 dp 列间距；每列容不下约 150 dp 或无障碍字号需要更多空间时改为一列。平板从约 220 dp 的最小卡宽自适应，不把 iOS 的点数直接套成 Android 像素。
- 会话使用 Compose `AndroidExternalSurface` 承载视频或标准模式画面，独立叠加本地光标、输入捕获层、状态提示和 Compose 控制条。控制条用深色高对比表面和浅色图标，放在纯白远端文档上也必须可读。避免每帧做全屏模糊或截图。
- 使用系统主题和具备再分发许可的 Android 图标。常规文字对比度至少 4.5:1；图标及重要边界至少 3:1。普通操作的触控区域至少 48×48 dp；窄屏容不下时分页或收进菜单，不靠压小按钮解决。全键盘无法满足可用尺寸时提供系统键盘及分页辅助键。

## 3. 会话控制与窗口

参考 [ControlStrip](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Session/ControlStrip.swift)、[SessionArrangement](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Session/SessionArrangement.swift)、[InputDeck](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette/Session/InputDeck.swift)。

采用 [Material 3 Adaptive 的窗口尺寸信息](https://developer.android.com/develop/ui/compose/layouts/adaptive/use-window-size-classes)决定排布，结合 WindowManager 的折叠区域避让铰链。使用边到边布局，以 WindowInsets 分别处理系统栏、刘海、系统手势和 IME，不重复扣除同一遮挡。目标 API 37 的大屏设备不能依赖锁定方向或禁止调整窗口，参见 [Android 17 大屏规则](https://developer.android.com/about/versions/17/changes/ff-restrictions-ignored)。

| 场景 | 布局及行为 |
|---|---|
| 手机竖屏 | 底部浮动控制条，依次为输入模式、键盘或面板、粘贴、实际大小、适合窗口、更多、收起。空间不足先将「实际大小」移到更多。 |
| 横屏或宽屏 | 根据可用宽高、边缘系统手势和侧栏位置决定底部或侧边排列。侧边控制条不与状态栏、导航栏、打孔区域重叠。 |
| 键盘弹出 | 辅助键条紧贴 IME 顶部，控制条上移或收起。缩小的是可平移区域，不是远端分辨率；允许将光标所在区域移到键盘上方。 |
| 平板、分屏、窗口缩放 | 以当前窗口而非整机物理尺寸计算布局。仅窗口变化先在本地重排；只有高性能适配模式且稳定后才申请远端尺寸变化。 |
| 折叠屏半展开，水平铰链 | 用 Jetpack WindowManager 的折叠区域决定上下区；上区桌面，下区键盘或触控板。铰链不可点击，名字、按键和会话控制不得跨越遮挡。 |
| 书本姿态或竖向分隔 | 按可用区域放置控制条；有物理遮挡时保证主要内容可以平移至任一可见区域。未报告可靠折叠信息时回到普通窗口布局。 |
| 外接显示器 | 先区分本地镜像与第二个远端虚拟显示器。拔出后回到内屏并重算输入映射。第二远端屏需要新会话时明确询问，不静默重连。 |

**返回优先级：** 用 [Navigation 3](https://developer.android.com/guide/navigation/navigation-3) 管理电脑库、编辑和会话等目的地，返回栈只存非敏感标识，不持有连接。先结束当前系统键盘或临时面板，再关闭菜单、退出沉浸显示，最后才询问断开会话。预测性返回手势的预览或取消不能断开连接、停止音频或向 Mac 发送 Esc；只有用户确认才结束会话，不自动重连。

「更多」按能力提供声音、画质、显示器、剪贴板、文件、只查看、全屏、会话详情和断开。标准模式不给出可开启的声音开关；高性能不显示手动 Full/Adaptive 切换。可恢复的能力缺失说明原因，例如「标准模式没有声音」，而不是仅将图标置灰。自动回落时提示「已改用标准模式，声音已关闭」，同时更新实际模式和按钮状态。

声音状态区分「用户静音」「标准模式无声音」「其他应用正在使用音频」「输出设备已变更」和「音频不可用」。蓝牙耳机断开转向扬声器时默认静音，提供明确的「用扬声器播放」操作。焦点恢复、切换输出或重连不应擅自覆盖用户静音选择。

控制条收起后留有可找回的入口；完全隐藏的层不能拦截触控。TalkBack 启用时展开入口持续可访问。被系统或控件消费的同一次触摸不再发送到 Mac。

## 4. 视口和输入一致性

**共用一套坐标变换。** 输入和显示都读取相同的布局代次、当前屏幕、缩放、偏移、系统安全区和服务器缩放信息。Android 控件尺寸按 dp，指针事件和实际大小按设备像素，Mac 布局另有逻辑点与帧缓冲像素。先从窗口坐标扣除显示面偏移、反向应用缩放与平移，再映射至目标远端显示器；最后按服务器缩放和屏幕原点得到协议坐标。不能将设备密度或 Retina 倍率乘两次。

- 「适合窗口」保证整张图落在可见安全区；旋转、折叠后重新适配。「实际大小」是一远端像素对应一设备像素，放大后允许平移至菜单栏与 Dock。手动缩放保留手势锚点。
- 黑边轻点不生成远端点击；拖动已开始后越界需保证按键最终释放。布局变化期间停止派发旧坐标，旧事件不能按新布局解释。键盘遮挡只改变平移边界，不触发虚拟显示器反复协商。
- 上游观察到刚登录和调整高性能显示器时 Mac 会短暂忽略输入。其初始参考值为握手后 2.6 秒、尺寸变化收到布局后 1 秒。Android 在等待期提示「正在准备输入」，只允许在同一会话、同一目标下有界暂存有效操作；失焦、取消、布局失效时清空，不跨重连重放密码或点击。

参考：[ViewportModel](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Sources/RemoteDesktopInteraction/ViewportModel.swift)、[GestureTypes](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Sources/RemoteDesktopInteraction/GestureTypes.swift)、[会话输入计时](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDSessionCore.swift)。

### 三种不同的触控含义

| 动作 | 桌面触控模式 | 触控板模式 |
|---|---|---|
| 单击或双击 | 点击手指所在位置；双击锁定首击像素 | 点击当前光标所在位置 |
| 单指移动 | 有可平移空间时移动视口，否则移动指针 | 相对移动光标，必要时视口跟随 |
| 长按后松开 | 当前位置右击 | 光标处右击 |
| 长按后移动 | 主键拖动，接近边界时自动平移 | 主键拖动；可支持双击后按住拖动 |
| 双指轻触 | 两指中点右击 | 光标处右击 |
| 双指平移或捏合 | 先确定滚动或本地缩放；直到手指抬起不改变含义 | 桌面上的触控板模式同样锁定；独立触控板面板可把捏合、旋转等转发给远端应用 |

第三种是**服务器接收原始多点触摸**，不是第一列的点击模拟。只有服务器明确支持、会话在控制台且允许控制时才启用；其他情况保留上述两种模式。只查看时可进行本地缩放和平移，禁止远端写入操作。

手势按稳定的指针 ID 而非临时索引跟踪，以单调时钟判定。系统取消、开始弹窗、失焦、切换模式、断开、外设拔出都要结束惯性和拖动、释放修饰键。若连接已经失效，只做本地清理，不向新会话补发。滚动和惯性每次开始只能对应一次结束或取消。

### 键盘与中文输入

| 来源 | 规则 | 必测情形 |
|---|---|---|
| Android 软键盘 | 通过平台文本输入接收编辑和提交，不依赖每个按键都有 KeyEvent。拼音预编辑保留在手机，提交结果只发一次。区分撤销预编辑与删除已提交文字。 | 拼音候选切换、联想词、整句提交、退格、换行、组合符号、非 BMP 表情 |
| 辅助键条 | Ctrl、Option、Shift、Command、Fn、Esc、Tab、删除、方向键和功能键分页。修饰键为关闭 → 下一次 → 锁定 → 关闭；一次性修饰也作用于点击。Fn 选择本地映射层。 | Command+C、Command+点击、左右修饰键、取消后无粘键 |
| 物理键盘与鼠标 | 物理按键与文本提交分路，防止重复。按 Apple 协议映射 Command 与 Option，正确处理左右键、滚轮、悬停和释放；系统保留组合键提供屏幕替代入口。 | 中英切换、键盘重复、右键菜单、拖出窗口、鼠标断开 |
| 敏感输入 | Mac 登录凭据与远端文本框分开。敏感字段不记录文本，不自动读取剪贴板，不经过本地历史。 | 输入中切后台、权限弹窗、连接中断、键盘切换 |

参考：[ModifierLatch](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Sources/RemoteDesktopInteraction/ModifierLatch.swift)、[KeyTranslator](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Sources/RemoteDesktopInteraction/KeyTranslator.swift)、[按键与指针协议](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#input)。

## 5. 可访问性与回归标准

- Compose 控件提供稳定的测试标识、语义名称、状态和可执行操作；重要动作不能只能通过长按或多指手势触发。连接状态、只读、降级、传输结束须可被辅助技术读出，不能仅使用颜色。远端视频本身不是可解析的控件树，不承诺 TalkBack 能读取 Mac 应用内容。
- 大字号时状态可换行、网格减列、辅助键分页。减少动态效果时取消非必要转场。用黑、白及高细节背景逐一检查控制条对比度和指针可见性。
- 相同模拟数据下，对照上游四张图和 [SessionFlowTests](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/MarionetteUITests/SessionFlowTests.swift) 检查分区顺序、可用操作、缩放锚点、键盘遮挡、控制条位置和返回结果。优先比较行为与几何，不对不同系统字体、系统栏和 IME 做逐像素比较。
