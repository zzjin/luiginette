# 参与贡献

感谢你愿意改进 Luiginette。提交 Issue 或 Pull Request 前，请先阅读以下约定。

## 开发环境

- JDK 21、Android SDK Platform `android-37.0`、Build-Tools `37.0.0` 和 Android Platform-Tools。
- 可选：全局安装 Android CLI（`android`），使用其内置的 `apksim`/`droidsim` 在无模拟器环境下预览 APK 并调试交互，见 [README.md](README.md#本地预览与交互调试apksim)。
- 构建与测试命令见 [README.md](README.md#从源码构建)。

## 提交流程

1. 先搜索已有 Issue，确认问题或功能请求没有重复。
2. 从默认分支创建独立分支，保持改动聚焦，避免混入无关格式化或重构。
3. 修改协议、会话或媒体逻辑时，同时补充对应单元测试或说明未覆盖的原因。
4. 提交 Pull Request 前运行：

   ```sh
   ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
   ```

5. 在 Pull Request 中说明改动目的、验证方式，以及任何未在真实 Mac 或真机上验证的部分。

## 代码与许可约定

- 遵循 Kotlin 官方代码风格，并保持与周边代码一致的命名和结构。
- 每个源文件保留 SPDX 许可头：`core/` 使用 `Apache-2.0`，`app/` 使用 `GPL-3.0-or-later`。不要把 `GPL-3.0-or-later` 代码移入 `core/`。
- 改编自 Marionette 或其他上游项目的代码须保留原版权声明、许可信息和修改说明；新增第三方依赖需确认许可证兼容性并更新 [NOTICE](NOTICE)。
- 修改协议行为前，请先核对现有测试、上游参考实现或 Apple Screen Sharing 协议文档；不要通过放宽校验、关闭完整性检查或自创加密方案来“修复”连接问题。
- 报告中写明哪些内容已测试、哪些内容未测试；JVM 与 Robolectric 测试不能替代真实 Mac 和真机验证。

## 隐私与数据

仓库、Issue、Pull Request 和测试数据中不得出现任何可识别个人或设备的信息：真实 IP/MAC 地址、邮箱地址、Mac/账户名称、设备序列号、密钥、证书、抓包或远程桌面截图。示例请使用 RFC 5737 地址（如 `192.0.2.1`）和占位账户 `dev`。

## 提交信息

提交信息应简洁说明改动内容与原因。若使用 AI 辅助编写，可在提交信息末尾添加：

```text
Assisted-by: AGENT_NAME:MODEL_VERSION
```

不要添加 `Co-authored-by` 尾注。
