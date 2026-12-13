# 小星 · Hermes Android

原生 Kotlin / Jetpack Compose 应用，使用 COUI 2.1.0 组件与浅色、深色、跟随系统主题。

## 构建

需要 JDK 17、Android SDK 37.0 和可访问的 Maven 仓库。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。

运行 `.\gradlew.bat :app:assembleRelease` 生成 `app/build/outputs/apk/release/app-release-unsigned.apk`，分发前需签名。本机 Hermes 需要从应用私有目录执行原生工具，因此保留 `targetSdk 28`。仅这一处配置豁免 Google Play 目标版本检查，Release 构建仍执行其余发布检查。

Shell 脚本使用 LF 换行。设备测试会从应用私有目录启动检查程序，用 Android Shell 解析 APK 内的 `termux-hermes.sh`。

## 手机本机 Hermes

默认构建为 Termux 原生版（`com.xiaoxing.app.nativebeta`），仅支持 ARM64。使用 Termux Bash 5.3.20 与 Hermes 0.23.6 canary（20261204T064749Z）自带的 Bionic Python、Node 和动态库，无需另装 Termux。targetSdk 28 仅适合直接分发 APK。原生版沿用原包名和数据目录，其他包名下的笔记与密钥不会自动迁移。不同安装不能同时占用本机 8642 端口。

在“运行环境”点“一键安装并启动”。首次安装请预留至少 1.5 GB 空间。安装由前台服务执行，离开页面后仍会继续。启动后到“设置 → 模型”配置模型和密钥，保存后应用会自动启动或重启网关。离线版只免去运行时下载，云端模型需要网络。出现故障时可在“诊断日志”查看自检及网关输出。测试版避免使用生产密钥，卸载会删除此包名下的数据。

启动脚本先检查应用私有目录能否创建 Unix 控制套接字。可用时运行完整的 `hermes gateway run`。如果系统拒绝或不支持该操作，自动切换到 Hermes 自带的 APIServerAdapter，仅开启经过身份验证的本机 HTTP API。兼容模式不启动定时任务调度、消息平台和会话控制服务，详细健康状态可能显示 `degraded`。其他启动错误照常报告，保留错误原因。

如需与旧测试版并存，可在下方原生版构建命令中加上 `-PisolatedTest=true`，生成“小星·修复测试版”（`com.xiaoxing.app.nativecheck`）。此包独立保存笔记和模型配置。使用前先停止其他版本正在运行的网关。

轻量版在手机上下载两个固定版本的包并核对 SHA-256。

```bash
bash gradlew :app:assembleDebug
```

离线版将相同的两个包原样放入 APK。请使用独立的空目录作为输入，避免额外打包无关文件。以下命令会运行真实归档解压测试，未设置 TERMUX_TEST_ASSETS 时该项测试跳过。

```bash
export TERMUX_TEST_ASSETS="$(mktemp -d)"
bash scripts/termux-assets.sh "$TERMUX_TEST_ASSETS"
bash gradlew -PtermuxAssets="$TERMUX_TEST_ASSETS" :app:testDebugUnitTest :app:assembleDebug
```

两种构建均携带 PyPI 原版纯 Python 包 `anthropic==0.125.0`（与内置 Hermes 锁定版本一致）及 `docstring-parser==0.18.0`。文件和各自的许可文本位于 `app/src/main/assets/model-sdk/` 的 wheel 包内。新装和 r1 升级时校验 SHA-256、解压到独立目录，启动自检会导入两个客户端。更新时请同步核对 Hermes 的依赖清单、TermuxRuntime 的大小与摘要，并更新运行时版本。

启动脚本位于 `app/src/main/assets/termux-hermes.sh`。安装器重定位 venv，执行 Bash、Python、TLS、SQLite、aiohttp 与 Hermes 导入自检，通过后才切换目录。前台服务启动网关并等待本机健康检查，令牌通过环境变量传递。更新运行时时需同步更新 TermuxRuntime 的包校验值、配置版本、Python 路径和下载脚本。

### 在手机上接入第三方模型

1. 在“运行环境”选择已安装的本机 Hermes，打开“设置 → 模型 → 添加第三方接口”。使用内置服务时可选“内置提供商”，如 `deepseek`。
2. 填写接口标识、服务商给出的 Base URL、协议和 API Key。标识可用小写字母、数字及短横线。Base URL 可含路径，例如 `https://example.com/v1`，不要追加 `/chat/completions`。仅回环地址允许 HTTP。请勿在此输入网关 Token。
3. 可选 OpenAI Chat Completions、OpenAI Responses 或 Anthropic Messages。前两种可用“测试连接并获取模型列表”请求 `GET /models`。此操作只验证列表访问。服务商未提供列表或使用 Anthropic Messages 时，请手填模型 ID。配置后可点“测试真实回复”验证推理。测试会发送短提示并限制最多 16 个输出 token，服务商可能计费。
4. 点击“保存为默认并启动”。等待网关就绪，打开新会话发送一条消息验证。聊天页临时选模会覆盖默认值，选“跟随 Hermes 默认模型”即可恢复。

本机将命名提供商写入 Hermes 私有目录的 `config.yaml`，同步更新 `model.provider`、`model.default` 和 `model.api_mode`。密钥以明文写在同目录的 `.env`，通过独立的 `key_env` 引用。应用只编辑自己管理的 `xiaoxing-` 自定义条目。相同标识更新已有配置，更换地址必须重新输入密钥。切换默认提供商后才能移除原条目和对应密钥。移除本机连接只停止网关并清除连接及聊天缓存，会保留 Hermes 配置。

远端 Dashboard 需先连接并选择 Profile，在“设置 → 模型”中点“读取远端第三方接口”。只有支持 `api/providers/custom-endpoints` 且允许写入的服务器才能保存，密钥将发往所选服务器。普通远端 API Server 只能选择服务端已提供的模型，无法通过手机修改服务端密钥。

### 安装恢复与网关诊断

从同一版本运行时的 r1 更新到 r2 时，应用复用已安装的包，替换启动脚本并重新自检。若检查失败，可从运行环境重新安装。更换本机 Token 后会同步网关配置并重启正在运行的实例。

托管实例固定使用 `http://127.0.0.1:8642`。设置中的“后台服务与优化”显示本机网关状态，即使当前聊天已切换到远端。API 兼容模式下不提供本机定时任务创建、恢复和立即执行。Android 省电策略可能中断后台服务。

安装前按剩余下载量和解压需求检查可用空间。已知长度的归档支持断点续传，服务端忽略续传请求时会重新下载。安装程序将运行时和 Hermes 用户配置一起切换，验证失败会回滚。切换过程中若应用被强制终止，请重新点安装，程序会先按恢复记录处理未完成的切换。

网关运行期间持续检查进程，并定期请求本机健康接口。进程退出或连续三轮健康检查失败时，应用断开本机连接并显示原因，用户可手动重试。网关日志与自检日志分别保留当前文件和上一份，每份限 1 MiB。页面仅读取各文件末尾最多 64 KiB。

### 界面预览版

在上面的原生版构建命令中加入 `-PpreviewUi=true` 即可生成“小星·界面预览”（`com.xiaoxing.app.previewui`）。它与之前的测试版分开安装，笔记和连接配置独立。切换测试版本前请先停止正在占用 8642 端口的网关。

## 已有页面与交互

- 点击聊天页顶部的小星头像可进入运行环境。右上角搜索按钮可进入本机搜索，配置环境后可从这里查看历史会话、所选模型、新建会话或搜索本机记录。未配置 Hermes 时，勾选按钮将文字存到本机。连接后，输入框左侧可选择模型，右侧发送消息，执行中可停止支持中断的任务。
- 消息菜单可复制内容、引用到草稿或保存为带来源的本机记忆。选“转为待办”或“保存为灵感”可先编辑再保存。待办默认安排在今天，提醒时间由你选择。
- 如手机提供系统语音识别，点按说话会打开系统识别界面。识别结果只填入草稿，由用户确认保存或发送。音频由手机所选识别服务处理，可能需要联网。
- 在历史会话面板中按标题或 ID 搜索已加载的会话，也可刷新或加载更多。上滑阅读旧消息时可以用向下箭头回到最新消息。回复支持长按选取和整段复制。
- 展开“任务详情”可查看工具进度、恢复任务。需要审批或发送结果不确定时，相关操作直接显示在对话中。
- Today 显示可翻周的日期、农历月进度、本机待办和完成状态。可按日期设置本机提醒时间，查看逾期待办并移到今天。提醒使用 Android 闹钟，重启或时区变化后会恢复；请在“设置 → 消息通知”允许提醒。旧版无日期待办可在全部清单中查看。支持远端定时任务创建、编辑、查询、暂停、恢复、立即执行、查看执行记录和删除。
- 记忆支持新增、编辑、删除、查看详情和导入纯文本或 Markdown（最多 1 MB / 10 万字符）。记忆和“我的灵感”都支持置顶、用中英文逗号添加多个标签、按标签筛选，以及从详情页将内容追加到聊天草稿。
- 点击底部“灵感”可选用推荐提示词，点眼睛按钮进入“我的灵感”管理自己的模板。在正文中写入 `请整理{{主题}}的要点`，打开详情后即可填写“主题”。同名变量只需填写一次，点“加入聊天草稿”后可继续编辑并手动发送。
- “搜索本地记录”可按聊天、待办、记忆和灵感筛选，匹配本机记录的标题、正文及标签。聊天搜索涵盖连接时已加载的会话标题与 ID，以及当前运行环境和 Profile 下已加密缓存的消息正文。缓存结果按会话文件更新时间倒序排列，每个会话最多缓存最近 500 条消息，每次最多显示 100 条匹配消息。点击结果可打开所属会话，离线时可查看缓存。
- 设置：个人称呼、外观、待办与 Hermes 通知渠道、后台优化系统设置、订阅、模型、用量、连接应用、设备、技能、聊天工具、分享、关于与支持。

数据默认从空白状态开始，不把原型中的个人资料、订阅权益或新闻当作真实数据。笔记通过 `NotebookRepository` 隔离存储实现，当前保存于应用私有目录，不自动上传；卸载会删除本机数据。关闭系统备份，避免未经明确选择上传私人记录。

同包名升级时，首次成功读取旧笔记后，应用将笔记写入私有 JSON 文件并保留旧数据。保存时使用临时文件原子替换，保留一份备份。笔记和本机消息写入成功后才关闭编辑页或清空草稿，写入失败可直接重试。读取失败时禁止写入，可重试读取或从已有备份恢复。恢复前会另存损坏的原文件。

## 连接远端 Hermes

运行环境支持两种远端连接协议，添加环境时选择：

- **API Server（默认）**：填写服务根地址与 API Token。远端要求有效 HTTPS，保留 `/p/<profile>` 等路径前缀，不要在地址末尾添加 `/v1`；仅字面回环地址允许 HTTP。服务器需启用官方 API Server：`API_SERVER_ENABLED=true`、`API_SERVER_KEY=<随机密钥>`。推荐仅绑定回环，经可信私网或 HTTPS 代理接入。API 拥有终端和工具权限，请勿暴露给不可信用户。
- **Dashboard**：连接可访问的 Hermes Dashboard 根地址；使用 Bearer Token，或在连接页用账号密码登录。密码只用于当次登录，不保存；Dashboard 会话 Cookie 由 Android Keystore 加密保存。客户端使用 Dashboard REST 与 JSON-RPC WebSocket，认证票据和凭据不跟随重定向。

两种模式均要求 HTTPS，只有字面回环地址允许 HTTP。会话历史、消息草稿和运行恢复状态按“连接环境 + Hermes Profile”隔离；聊天历史加密后保存在应用私有目录。切换服务器或 Profile 时不会混用身份或笔记，不会自动重放 Dashboard 的消息提交。Dashboard 提交结果不确定时，只能恢复原会话并核实服务端状态；API Server 若在首次提交时明确拒绝请求（例如 HTTP 400），应用会解除锁定并恢复草稿。超时或未收到任务编号时，先核实原会话。只有原连接身份保持一致、服务器仍支持持久幂等键且保护期充足，才允许使用原键重试。手动解除锁定不会再发消息，也不会取消服务器上的任务。断网不代表服务端任务已停止。

API Server 新会话由服务端分配身份，重复提问不会再提交相同标题。支持会话控制的网关会在聊天中显示待审批操作和补充问题，重连时从任务状态重新获取。已有任务编号但服务端报告执行结果未知时，先检查历史。若服务端支持，可在“处理未知任务”中确认标记中断。客户端会重新核对任务编号、受理编号和执行批次，任一变化均停止确认。此操作不会重发原消息或撤销已发生的操作，后续排队任务可能继续。

模型选项、技能与定时任务从当前服务器刷新。接口不支持或权限不足会明确报告，不退回模拟数据。Dashboard 模式使用 WebSocket 处理实时聊天、审批和重连事件；API Server 模式继续使用 Runs API 与 SSE。

连接兼容 Dashboard 后，可在设置中刷新近 30 天用量、查看 MCP 服务状态、切换已就绪的长期记忆服务、配置并启用服务端列出的消息平台，以及批准或撤销平台用户授权。修改前请核对服务器和 Profile。MCP 状态仅供查看，消息平台用户授权不涉及手机硬件配对。账号订阅计费、实时双向语音、公开分享链接和远端离线推送尚未接入。本地记忆笔记不会自动上传。待办提醒依赖通知权限和 Android 闹钟，系统省电策略可能延迟提醒。API Server 定时任务执行记录取决于服务端返回的数据。

## 回归检查

运行 `bash scripts/check-android.sh` 可检查启动脚本语法、执行单元测试、构建设备测试 APK、Debug 和未签名 Release，并运行 Android Lint。设置 `TERMUX_TEST_ASSETS` 为独立目录时会下载并校验两个 ARM64 包，启用真实归档测试。设备测试需另外连接 ARM64 手机运行 `./gradlew :app:connectedDebugAndroidTest`。GitHub Actions 在 master 推送和拉取请求时使用真实归档运行检查。

## 结构

- `MainActivity.kt`：COUI 主题、主导航、主页面、设置子页和编辑详情流程。
- `AppViewModel.kt`：界面状态与串行持久化操作。
- `data/Notebook.kt`：数据模型、存储接口、本地实现与检索。
- `hermes/`：API Server HTTP/SSE 与 Dashboard REST/WebSocket 协议、安全环境和会话 Cookie 存储、按环境/Profile 隔离的加密聊天历史与运行状态、COUI 连接页面。
- `hermes/runtime/` 包含原生包版本与校验值、安装事务、进程管理和前台服务。
- `app/src/main/assets/` 包含启动脚本与兼容模式网关。
- `src/androidTest`：设备上的笔记、本机运行时、API Server 与 Dashboard/ViewModel 集成回归检查。

COUI：<https://github.com/suqi8/coui>，Apache-2.0。
