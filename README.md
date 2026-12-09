# 小星 · Hermes Android

原生 Kotlin / Jetpack Compose 应用骨架，使用 COUI 2.1.0 组件与浅色、深色、跟随系统主题。

## 构建

需要 JDK 17、Android SDK 37.0 和可访问的 Maven 仓库。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。

## 已有页面与交互

- 聊天：本地文字记录，或连接 Hermes 后使用真实会话、流式回复、工具进度与审批、停止和恢复。
- Today：本地待办、完成状态；远端定时任务创建、查询、暂停、恢复、立即执行和删除。
- 记忆：新增、编辑、删除、详情、纯文本和 Markdown 导入（最多 1 MB / 10 万字符）。
- 灵感：新增、编辑、删除、详情。
- 搜索：跨聊天记录、安排、记忆、灵感搜索标题与正文。
- 设置：个人称呼、外观、通知系统设置、后台优化系统设置、订阅、模型、用量、连接应用、设备、技能、聊天工具、分享、关于与支持。

数据默认从空白状态开始，不把原型中的个人资料、订阅权益或新闻当作真实数据。笔记通过 `NotebookRepository` 隔离存储实现，当前保存于应用私有目录，不自动上传；卸载会删除本机数据。关闭系统备份，避免未经明确选择上传私人记录。

## 连接远端 Hermes

在设置的运行环境中添加服务根地址与 API Token。远端要求有效 HTTPS，保留 `/p/<profile>` 等路径前缀，不要在地址末尾添加 `/v1`。仅字面回环地址允许 HTTP。Token 与待确认提交使用 Android Keystore 加密保存；不跟随 HTTP 重定向。

服务器需启用官方 API Server：`API_SERVER_ENABLED=true`、`API_SERVER_KEY=<随机密钥>`。推荐仅绑定回环，经可信私网或 HTTPS 代理接入。API 拥有终端和工具权限，请勿暴露给不可信用户。

先测试连接与认证，再创建或选择 API 会话。断网不代表任务已停止：使用恢复状态查询原 run。提交结果不确定时使用原幂等键确认提交，不生成另一份任务。服务端幂等记录有保留期限，过期或返回冲突时应人工核实，不能无限保证重放。不同环境的会话与运行身份隔离，不自动迁移本地笔记。

模型选项、技能与定时任务从服务端刷新。接口不支持或权限不足会明确报告，不退回模拟数据。长期记忆管理、账号计费、语音、应用授权、设备配对、公开分享与手机推送没有在本次接入中实现；本地记忆笔记不会自动上传。

## 手机本机 Hermes

采用标准 Termux 伴随运行，不把 Python/Node 运行环境塞入 APK。在运行环境页添加本机环境，授权 `com.termux.permission.RUN_COMMAND` 并在 Termux 启用 `allow-external-apps=true`，然后点击“下载并启动本机 Hermes”。首次自动从官方 Termux 签名仓库下载并安装，成功后立即启动；已安装则直接启动，不自动升级。下载与安装进度、错误在 Termux 终端显示。模型登录或 API Key 需本人提供，可通过“配置模型提供商”运行官方配置；回到应用可测试连接与认证。

托管实例固定使用 `http://127.0.0.1:8642`，配置、数据和日志在 Termux 的 `~/.hermes-xiaoxing`；不修改已有 `~/.hermes`。Token 经 stdin 交付，不放入进程命令行。停止仅针对具有小星身份标记的进程，不结束其它 Hermes 实例。仅支持一个托管本机环境。

自动安装使用官方 Android 下载地址 `hermes-assets.nousresearch.com`，不是 GitHub 源码或桌面安装脚本。下载公钥后严格核对主指纹 `C572 B5FD D1A2 9CCF A9A9 12B6 840B 0848 E139 156D`，由 APT 验证仓库签名和包哈希；下载、签名或安装失败立即停止，不绕过验证，不继续启动。

**上游限制**：官方文档目前标记 Termux canary 包不可靠、没有 stable，且只支持标准 `com.termux` 的 ARM64 设备。自动安装与启动不代表已在真机验证官方包；x86_64 模拟器不能证明 ARM64 运行兼容。首次安装 Termux 和系统授权不能静默绕过。Android 可能杀死后台进程，不能保证熄屏定时任务；需要可靠自动执行时使用远端常驻实例。本机运行 Agent 也不等于离线模型推理。

协议参考：<https://hermesagent.com/docs/user-guide/features/api-server>；本机参考：<https://hermesagent.com/docs/getting-started/termux>。

## 结构

- `MainActivity.kt`：COUI 主题、主导航、主页面、设置子页和编辑详情流程。
- `AppViewModel.kt`：界面状态与串行持久化操作。
- `data/Notebook.kt`：数据模型、存储接口、本地实现与检索。
- `hermes/`：HTTP/SSE 协议、安全环境存储、运行状态、COUI 连接页面与 Termux 适配。
- `src/main/assets/hermes-local.sh`：固定的 Termux 本机生命周期脚本。
- `src/androidTest`：设备上的内容新增、详情和删除回归检查。

COUI：<https://github.com/suqi8/coui>，Apache-2.0。
