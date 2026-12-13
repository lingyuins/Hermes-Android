# 小星 · Hermes Android

原生 Kotlin / Jetpack Compose 应用骨架，使用 COUI 2.1.0 组件与浅色、深色、跟随系统主题。

## 构建

需要 JDK 17、Android SDK 37.0 和可访问的 Maven 仓库。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。

## 方案 B · Termux 原生测试版

`com.xiaoxing.app.nativebeta` 与默认版本独立安装。仅支持 ARM64，沿用 targetSdk 28 的侧载模式。原生版使用 Termux 的 Bash 5.3.20 和 Hermes 0.23.6 canary（20261204T064749Z）自带的 Bionic Python、Node 和动态库。该版本只提供 Hermes 所需的精简环境，没有完整的 Termux 终端、apt 或 Ubuntu。原有 PRoot 版本仍是无参数构建的默认目标。两个版本不能同时占用 8642 端口。

在“运行环境”点“一键安装并启动”。首次安装请预留至少 1.5 GB 空间。安装由前台服务执行，离开页面后仍会继续。启动后配置模型提供商、模型和密钥，重启本机网关。离线版只免去运行时下载，云端模型需要网络。出现故障时可在“诊断日志”查看自检及网关输出。测试版避免使用生产密钥，卸载会删除此包名下的数据。

启动脚本先检查应用私有目录能否创建 Unix 控制套接字。可用时运行完整的 `hermes gateway run`。如果系统拒绝或不支持该操作，自动切换到 Hermes 自带的 APIServerAdapter，仅开启经过身份验证的本机 HTTP API。兼容模式不启动定时任务调度、消息平台和会话控制服务，详细健康状态可能显示 `degraded`。其他启动错误照常报告，保留错误原因。

如需与旧测试版并存，可在下方原生版构建命令中加上 `-PisolatedTest=true`，生成“小星·修复测试版”（`com.xiaoxing.app.nativecheck`）。此包独立保存笔记和模型配置。使用前先停止其他版本正在运行的网关。

轻量版在手机上下载两个固定版本的包并核对 SHA-256。

```bash
bash gradlew -PembeddedTermux=true :app:assembleDebug
```

离线版将相同的两个包原样放入 APK。请使用独立的空目录作为输入，避免额外打包无关文件。以下命令会运行真实归档解压测试，未设置 TERMUX_TEST_ASSETS 时该项测试跳过。

```bash
export TERMUX_TEST_ASSETS="$(mktemp -d)"
bash scripts/termux-assets.sh "$TERMUX_TEST_ASSETS"
bash gradlew -PembeddedTermux=true -PtermuxAssets="$TERMUX_TEST_ASSETS" :app:testDebugUnitTest :app:assembleDebug
```

启动脚本位于 `app/src/main/assets/termux-hermes.sh`。安装器重定位 venv，执行 Bash、Python、TLS、SQLite、aiohttp 与 Hermes 导入自检，通过后才切换目录。前台服务启动网关并等待本机健康检查，令牌通过环境变量传递。更新运行时时需同步更新 TermuxRuntime 的包校验值、配置版本、Python 路径和下载脚本。

### 安装恢复与网关诊断

安装前按剩余下载量和解压需求检查可用空间。已知长度的归档支持断点续传，服务端忽略续传请求时会重新下载。安装程序将运行时、PRoot（若有）和 Hermes 用户配置一起切换，验证失败会回滚。切换过程中若应用被强制终止，请重新点安装，程序会先按恢复记录处理未完成的切换。

网关运行期间持续检查进程，并定期请求本机健康接口。进程退出或连续三轮健康检查失败时，应用断开本机连接并显示原因，用户可手动重试。网关日志与自检日志分别保留当前文件和上一份，每份限 1 MiB。页面仅读取各文件末尾最多 64 KiB。

### 界面预览版

在上面的原生版构建命令中加入 `-PpreviewUi=true` 即可生成“小星·界面预览”（`com.xiaoxing.app.previewui`）。它与之前的测试版分开安装，笔记和连接配置独立。切换测试版本前请先停止正在占用 8642 端口的网关。

## 已有页面与交互

- 点击聊天页顶部的小星头像可进入运行环境。右上角搜索按钮可进入本机搜索，配置环境后可从这里查看历史会话、所选模型、新建会话或搜索本机记录。未配置 Hermes 时，勾选按钮将文字存到本机。连接后，输入框左侧可选择模型，右侧发送消息，执行中可停止支持中断的任务。
- 如手机提供系统语音识别，点按说话会打开系统识别界面。识别结果只填入草稿，由用户确认保存或发送。音频由手机所选识别服务处理，可能需要联网。
- 在历史会话面板中按标题或 ID 搜索已加载的会话，也可刷新或加载更多。上滑阅读旧消息时可以用向下箭头回到最新消息。回复支持长按选取和整段复制。
- 展开“任务详情”可查看工具进度、恢复任务。需要审批或发送结果不确定时，相关操作直接显示在对话中。
- Today 显示本周日期、农历月进度、本机待办和完成状态。点选日期可查看对应农历并生成规划草稿，本机清单不按日期过滤。支持远端定时任务创建、查询、暂停、恢复、立即执行和删除。
- 记忆：新增、编辑、删除、详情、纯文本和 Markdown 导入（最多 1 MB / 10 万字符）。
- 灵感从底部独立按钮打开。点推荐卡片会将提示词追加到聊天草稿。点眼睛按钮可进入“我的灵感”，查看、新增、编辑和删除本地想法。
- 搜索：跨聊天记录、安排、记忆、灵感搜索标题与正文。
- 设置：个人称呼、外观、通知系统设置、后台优化系统设置、订阅、模型、用量、连接应用、设备、技能、聊天工具、分享、关于与支持。

数据默认从空白状态开始，不把原型中的个人资料、订阅权益或新闻当作真实数据。笔记通过 `NotebookRepository` 隔离存储实现，当前保存于应用私有目录，不自动上传；卸载会删除本机数据。关闭系统备份，避免未经明确选择上传私人记录。

同包名升级时，首次成功读取旧笔记后，应用将笔记写入私有 JSON 文件并保留旧数据。保存时使用临时文件原子替换，保留一份备份。读取失败时禁止写入，可重试读取或从已有备份恢复。恢复前会另存损坏的原文件。

## 连接远端 Hermes

运行环境支持两种远端连接协议，添加环境时选择：

- **API Server（默认）**：填写服务根地址与 API Token。远端要求有效 HTTPS，保留 `/p/<profile>` 等路径前缀，不要在地址末尾添加 `/v1`；仅字面回环地址允许 HTTP。服务器需启用官方 API Server：`API_SERVER_ENABLED=true`、`API_SERVER_KEY=<随机密钥>`。推荐仅绑定回环，经可信私网或 HTTPS 代理接入。API 拥有终端和工具权限，请勿暴露给不可信用户。
- **Dashboard**：连接可访问的 Hermes Dashboard 根地址；使用 Bearer Token，或在连接页用账号密码登录。密码只用于当次登录，不保存；Dashboard 会话 Cookie 由 Android Keystore 加密保存。客户端使用 Dashboard REST 与 JSON-RPC WebSocket，认证票据和凭据不跟随重定向。

两种模式均要求 HTTPS，只有字面回环地址允许 HTTP。会话历史、消息草稿和运行恢复状态按“连接环境 + Hermes Profile”隔离；聊天历史加密后保存在应用私有目录。切换服务器或 Profile 时不会混用身份或笔记，不会自动重放 Dashboard 的消息提交。Dashboard 提交结果不确定时，只能恢复原会话并核实服务端状态；API Server 若在首次提交时明确拒绝请求（例如 HTTP 400），应用会解除锁定并恢复草稿。超时或未收到任务编号时，先核实原会话。只有原连接身份保持一致、服务器仍支持持久幂等键且保护期充足，才允许使用原键重试。手动解除锁定不会再发消息，也不会取消服务器上的任务。断网不代表服务端任务已停止。

模型选项、技能与定时任务从当前服务器刷新。接口不支持或权限不足会明确报告，不退回模拟数据。Dashboard 模式使用 WebSocket 处理实时聊天、审批和重连事件；API Server 模式继续使用 Runs API 与 SSE。长期记忆管理、账号计费、实时语音对话、应用授权、设备配对、公开分享与手机推送尚未接入；本地记忆笔记不会自动上传。

## 手机本机 Hermes

小星内置 Linux 运行环境（PRoot + Ubuntu 24.04），无需安装 Termux。在运行环境页添加本机环境，点击“安装并启动”下载带固定 Hermes 与完整 Python 依赖的预制 rootfs，经 SHA-256 校验和文件完整性检查后激活；不在手机上运行 apt/dpkg。首次下载体积以发布包为准，已安装时直接启动，不自动升级。

托管实例固定使用 `http://127.0.0.1:8642`，配置和数据在应用私有目录，不影响系统其他应用。模型登录或 API Key 需本人提供；可通过“配置模型提供商”填写。Android 可能回收后台进程，不能保证熄屏定时任务；需要可靠自动执行时使用远端常驻实例。本机运行 Agent 也不等于离线模型推理。

**构建边界**：本机运行将 targetSdk 降至 28，以允许 PRoot 从应用私有目录执行 guest 文件；这意味着当前构建按直接 APK 分发，不适合 Google Play 上架。x86_64 模拟器不能证明 ARM64 真机兼容；真实 arm64 设备验证缺失时仅报告模拟器覆盖。

预制运行时由 `.github/workflows/build-runtime-release.yml` 手动构建。工作流为 arm64-v8a 与 x86_64 生成独立 rootfs，计算摘要，将当前仓库的 Release 下载地址和摘要写入 APK 的 runtime manifest，再发布 APK 与归档。开发源码中的 manifest 不绑定未发布的预制包；直接本地构建的 APK 会明确报告尚未绑定预制 rootfs，不回退到设备端 apt/dpkg。首次分发前须在实际 GitHub 仓库运行该工作流并验证产物。

## 结构

- `MainActivity.kt`：COUI 主题、主导航、主页面、设置子页和编辑详情流程。
- `AppViewModel.kt`：界面状态与串行持久化操作。
- `data/Notebook.kt`：数据模型、存储接口、本地实现与检索。
- `hermes/`：API Server HTTP/SSE 与 Dashboard REST/WebSocket 协议、安全环境和会话 Cookie 存储、按环境/Profile 隔离的加密聊天历史与运行状态、COUI 连接页面。
- `hermes/runtime/`：本机运行时：manifest 解析、下载/校验/解压（`RuntimeInstaller`、`ArchiveSupport`）、guest 脚本（`GuestScripts`）、PRoot 启动（`ProotLauncher`）、Android 引擎与前台服务（`LocalRuntimeEngine`、`HermesRuntimeService`）、状态机（`LocalRuntimeState`）。
- `src/main/assets/runtime-manifest.json`：固定的运行时清单（版本、ABI、SHA-256、下载源）。
- `src/androidTest`：设备上的笔记、本机运行时、API Server 与 Dashboard/ViewModel 集成回归检查。

COUI：<https://github.com/suqi8/coui>，Apache-2.0。
