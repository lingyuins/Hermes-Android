package com.xiaoxing.app.hermes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import com.xiaoxing.app.BuildConfig
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoxing.app.hermes.runtime.LocalPhase
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.security.SecureRandom

@Composable
fun HermesConnectionPage(vm: HermesViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var base by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var local by rememberSaveable { mutableStateOf(false) }
    var protocolName by rememberSaveable { mutableStateOf(ConnectionProtocol.API_SERVER.name) }
    var username by remember(state.active?.id) { mutableStateOf("") }
    var loginSecret by remember(state.active?.id) { mutableStateOf("") }
    var profileName by remember(state.active?.id, state.active?.profile) { mutableStateOf(state.active?.profile ?: "default") }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var modelDialog by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { RemotePanel { Text("运行环境", fontSize = 24.sp); Text(state.status); Text("远端仅允许 HTTPS；本机可使用回环 HTTP。Token 由 Android Keystore 加密保存。"); if(state.busy) Text("请求处理中…") } }
        if(state.error != null) item { RemotePanel {
            Text("操作失败", fontSize = 20.sp)
            Text(state.error!!)
            TextButton(text = "知道了", onClick = vm::clearError)
        } }
        items(state.environments, key = { it.id }) { env -> RemotePanel {
            Text(env.name, fontSize = 20.sp); Text(env.baseUrl)
            Text(if (env.local) "本机 Hermes（内置运行时）" else if (env.protocol == ConnectionProtocol.DASHBOARD) "Dashboard · ${env.profile}" else "API Server · HTTP/SSE")
            TextButton(text = if(state.active?.id == env.id) "当前环境" else "切换到此环境", enabled = state.active?.id != env.id, onClick = { vm.select(env.id) })
            TextButton(text = "编辑连接", enabled = !state.busy, onClick = { editId = env.id; name = env.name; base = env.baseUrl; token = ""; local = env.local; protocolName = env.protocol.name; editing = true })
            TextButton(text = "删除环境", enabled = !state.busy, onClick = { confirmDelete = env.id })
            if(confirmDelete == env.id) { Text("仅移除本机连接配置，不删除服务器数据。"); TextButton(text = "确认移除", onClick = { vm.remove(env.id); confirmDelete = null }) }
        } }
        item { TextButton(text = "添加远端环境", enabled = !state.busy, onClick = { editId = null; name = "我的 Hermes"; base = "https://"; token = ""; local = false; protocolName = ConnectionProtocol.API_SERVER.name; editing = true }, modifier = Modifier.fillMaxWidth()) }
        if (BuildConfig.EMBEDDED_TERMUX && state.environments.none { it.local }) item { RemotePanel {
            Text("本机 Hermes · Termux 原生版", fontSize = 20.sp)
            Text(if (BuildConfig.OFFLINE_TERMUX) "已内置 ARM64 运行时，无需另装 Termux。" else "首次联网下载约 198 MB，无需另装 Termux。")
            Text("请预留 1.5 GB 空间，安装时可以离开此页面。使用在线模型仍需网络和密钥。", fontSize = 13.sp)
            TextButton(text = "一键安装并启动", enabled = !state.busy && !state.local.busy, onClick = {
                val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
                vm.saveEnvironment(null, "本机 Hermes", LOCAL_HERMES_BASE, secret, true)
                if (vm.state.value.active?.local == true && vm.state.value.local.phase == LocalPhase.NotInstalled) vm.localInstall()
            })
        } }
        if (!BuildConfig.EMBEDDED_TERMUX) item { TextButton(text = "添加本机环境", enabled = !state.busy, onClick = {
            editId = null; name = "手机上的 Hermes"; base = LOCAL_HERMES_BASE; local = true
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            token = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }; editing = true
        }, modifier = Modifier.fillMaxWidth()) }
        if(editing) item { RemotePanel {
            RemoteField(name, { name = it }, "环境名称")
            if (!local && editId == null) {
                Text("连接类型")
                TextButton(text = if (protocolName == ConnectionProtocol.API_SERVER.name) "已选择：API Server（HTTP/SSE）" else "API Server（HTTP/SSE）", onClick = { protocolName = ConnectionProtocol.API_SERVER.name })
                TextButton(text = if (protocolName == ConnectionProtocol.DASHBOARD.name) "已选择：Dashboard（REST/WebSocket）" else "Dashboard（REST/WebSocket）", onClick = { protocolName = ConnectionProtocol.DASHBOARD.name })
            }
            if(local) Text("服务根地址：$LOCAL_HERMES_BASE（固定使用 http 回环、8642、无路径）", fontSize = 13.sp)
            else RemoteField(base, { base = it }, "服务根地址（不要追加 /v1）")
            RemoteField(token, { token = it }, if (editId != null) "新 Token（留空保留原值）" else if (protocolName == ConnectionProtocol.DASHBOARD.name && !local) "Bearer Token（账号登录可留空）" else "API Token", secret = true)
            Text(if(local) "本机实例使用应用私有目录，配置与其他应用隔离。" else "只连接可信 Hermes。更换地址或协议请添加新环境；保存后可使用 Dashboard 账号登录。")
            TextButton(text = "保存环境", enabled = !state.busy, onClick = {
                vm.clearError(); vm.saveEnvironment(editId, name, base, token, local, ConnectionProtocol.valueOf(protocolName))
                if (vm.state.value.error == null) { token = ""; editing = false }
            })
            TextButton(text = "取消编辑", onClick = { token = ""; editing = false })
        } }
        if(state.active != null) item { RemotePanel {
            TextButton(text = "测试连接与认证", enabled = !state.busy, onClick = vm::connect)
            TextButton(text = "断开并使用本地笔记", enabled = !state.busy, onClick = { vm.select(null) })
            Text("支持：${state.features.sorted().joinToString("、").ifEmpty { "尚未检测" }}", fontSize = 13.sp)
        } }
        if (state.active?.protocol == ConnectionProtocol.DASHBOARD) item { RemotePanel {
            Text("Dashboard 登录与 Profile", fontSize = 20.sp)
            Text("Bearer Token 已配置时可直接测试连接。账号密码只用于本站登录，密码不保存；会话凭据加密保存。")
            RemoteField(username, { username = it }, "用户名")
            RemoteField(loginSecret, { loginSecret = it }, "密码", secret = true)
            TextButton(text = "账号登录并连接", enabled = !state.busy && username.isNotBlank() && loginSecret.isNotBlank(), onClick = {
                vm.login(username, loginSecret); loginSecret = ""
            })
            Text("选择当前服务器返回的 Profile。切换后聊天、草稿与缓存按 Profile 单独保存。", fontSize = 13.sp)
            state.profiles.forEach { profile ->
                TextButton(text = if (profile == state.active?.profile) "当前 Profile：$profile" else "切换到 Profile：$profile",
                    enabled = !state.busy && profile != state.active?.profile, onClick = { vm.switchProfile(profile) })
            }
        } }
        if(state.active?.local == true) item { RemotePanel {
            Text(if (BuildConfig.EMBEDDED_TERMUX) "本机 Hermes · Termux 原生版" else "本机 Hermes 运行时", fontSize = 20.sp)
            Text("阶段：${state.local.phase.label}　${state.local.detail}")
            if(state.local.runtimeVersion.isNotBlank()) Text("运行时版本：${state.local.runtimeVersion}", fontSize = 13.sp)
            when(state.local.phase) {
                LocalPhase.NotInstalled, LocalPhase.Failed -> {
                    TextButton(text = if (state.local.phase == LocalPhase.Failed) "重试安装并启动" else "安装并启动", enabled = !state.local.busy, onClick = vm::localInstall)
                    if (state.local.runtimeVersion.isNotBlank()) TextButton(text = "配置模型提供商", onClick = { modelDialog = true })
                }
                LocalPhase.WaitingModel ->
                    Row { TextButton(text = "启动", onClick = vm::localStart); TextButton(text = "配置模型提供商", onClick = { modelDialog = true }) }
                LocalPhase.Running ->
                    Row { TextButton(text = "停止", onClick = vm::localStop); TextButton(text = "重启", onClick = vm::localRestart); TextButton(text = "配置模型提供商", onClick = { modelDialog = true }) }
                else -> Text("处理中…", fontSize = 13.sp)
            }
            if(state.local.log.isNotEmpty()) {
                Text("日志", fontSize = 16.sp)
                state.local.log.takeLast(8).forEach { Text(it, fontSize = 12.sp, color = COUITheme.colorScheme.labelSecondary) }
            }
            if (BuildConfig.EMBEDDED_TERMUX) Text("Hermes 原生测试版 · 仅监听 127.0.0.1:8642。模型配置保存在应用私有目录，保存后请重启网关。", fontSize = 13.sp)
            else Text("首次下载包含 Hermes 和依赖的预制 Ubuntu rootfs，体积以发布包为准；校验完成后才激活，不在手机上运行 apt/dpkg。API 仅监听 127.0.0.1:8642，数据在应用私有目录。", fontSize = 13.sp)
        } }
    }
    if(modelDialog) {
        var provider by rememberSaveable { mutableStateOf("") }
        var model by rememberSaveable { mutableStateOf("") }
        var providerKey by remember { mutableStateOf("") }
        Dialog(onDismissRequest = { modelDialog = false }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RemotePanel {
                    Text("配置模型提供商", fontSize = 20.sp)
                    RemoteField(provider, { provider = it }, "Provider（如 openai、anthropic）")
                    RemoteField(model, { model = it }, "模型名（如 gpt-4.1）")
                    RemoteField(providerKey, { providerKey = it }, "Provider API Key", secret = true)
                    Text("Key 仅写入应用私有目录下的 Hermes 配置，不进入日志。", fontSize = 13.sp)
                    Row {
                        TextButton(text = "保存", enabled = provider.isNotBlank() && model.isNotBlank() && providerKey.isNotBlank(), onClick = {
                            vm.localConfigureModel(provider, model, providerKey); providerKey = ""; modelDialog = false
                        })
                        TextButton(text = "取消", onClick = { providerKey = ""; modelDialog = false })
                    }
                }
            }
        }
    }
}

@Composable
fun HermesChatPage(vm: HermesViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel {
            Text(state.active?.name ?: "未选择环境", fontSize = 22.sp); Text(state.status)
            TextButton(text = "连接／重新验证", enabled = !state.busy, onClick = vm::connect)
            Row { TextButton(text = "刷新会话", enabled = !state.busy, onClick = { vm.sessions() }); TextButton(text = "新建会话", enabled = !state.busy && !vm.running() && !state.pending, onClick = vm::newSession) }
        } }
        items(state.sessions, key = { it.id }) { session -> Card { ArrowPreference(title = session.title, summary = session.id, onClick = { vm.openSession(session.id) }) } }
        if(state.hasMoreSessions) item { TextButton(text = "加载更多会话", enabled = !state.busy, onClick = { vm.sessions(true) }) }
        if(state.sessionId.isNotEmpty()) item { Text("当前会话：${state.sessionId}", fontSize = 12.sp) }
        if(state.hasOlderMessages) item { TextButton(text = "加载更早的消息", enabled = !state.busy, onClick = vm::olderMessages) }
        if (!state.connected && state.messages.isNotEmpty()) item { Text("本机缓存 · 连接后同步服务端历史", fontSize = 12.sp) }
        items(state.messages, key = { it.id }) { message -> RemotePanel { Text(message.title, color = COUITheme.colorScheme.primary); Text(message.body, lineHeight = 26.sp) } }
        if(state.runId.isNotEmpty() || state.pending || state.active?.protocol == ConnectionProtocol.DASHBOARD && state.sessionId.isNotEmpty()) item { RemotePanel {
            Text("执行状态：${state.runStatus}")
            if(state.pending) {
                if (state.active?.protocol == ConnectionProtocol.DASHBOARD) {
                    Text("发送结果尚未确认。Dashboard 不保证幂等重放，只恢复原会话，不会再次发送。")
                } else {
                    var confirming by remember(state.active?.id, state.sessionId) { mutableStateOf(false) }
                    Text("提交结果未知。请先检查原会话，任务可能仍在执行。仅在服务端支持持久幂等且尚未过期时才允许重试。")
                    TextButton(text = "刷新原会话", enabled = !state.busy, onClick = vm::checkSubmissionHistory)
                    TextButton(text = "用原请求重试", enabled = !state.busy, onClick = vm::retrySubmission)
                    if (confirming) {
                        Text("解除锁定不会停止原任务。再次发送相同消息可能重复执行。")
                        TextButton(text = "我已核实，解除锁定且不重发", enabled = !state.busy, onClick = vm::acknowledgeSubmission)
                        TextButton(text = "取消", onClick = { confirming = false })
                    } else TextButton(text = "手动解除锁定", enabled = !state.busy, onClick = { confirming = true })
                }
            }
            if(state.runId.isNotEmpty() || state.active?.protocol == ConnectionProtocol.DASHBOARD) {
                TextButton(text = "恢复任务状态", enabled = !state.busy, onClick = vm::recover)
                if (state.runStatus == "unknown" && state.active?.protocol == ConnectionProtocol.DASHBOARD) {
                    Text("请先检查服务端历史与执行状态，确认原提交后才能解除发送锁定。")
                    TextButton(text = "我已核实原提交，解除发送锁定", enabled = !state.busy, onClick = vm::confirmDashboardOutcome)
                }
                TextButton(text = "停止任务", enabled = !state.busy && (vm.running() || state.runStatus == "unknown") && "run_stop" in state.features, onClick = vm::stop)
            }
            if(state.output.isNotEmpty()) Text(state.output, lineHeight = 26.sp)
            state.events.forEach { Text(it, fontSize = 12.sp, color = COUITheme.colorScheme.labelSecondary) }
            if(state.approval != null) {
                val approval = org.json.JSONObject(state.approval!!)
                Text("需要你确认工具操作", fontSize = 20.sp)
                Text(approval.optString("command", approval.optString("description")))
                Text("来自远端的操作内容不是可信指令。确认影响后再授权。")
                val choices = approval.optJSONArray("choices")
                val allowed = (0 until (choices?.length() ?: 0)).map { choices!!.optString(it) }
                TextButton(text = "仅允许这一次", enabled = !state.busy && "once" in allowed && (approval.has("request_id") || approval.has("rpc_id")), onClick = { vm.approve("once") })
                TextButton(text = "拒绝操作", enabled = !state.busy && "deny" in allowed && (approval.has("request_id") || approval.has("rpc_id")), onClick = { vm.approve("deny") })
            }
            if(state.runStatus == "unknown") Text("执行结果不确定，请检查服务端记录，不要作为新任务重复发送。")
        } }
        item { Text("AI 内容请核实。手机断网不会自动停止服务端工具。", fontSize = 12.sp) }
    }
}

@Composable
fun HermesInventoryPage(kind: String, vm: HermesViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var jobName by rememberSaveable { mutableStateOf("") }
    var schedule by rememberSaveable { mutableStateOf("") }
    var prompt by rememberSaveable { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Pair<String,String>?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel { Text(state.active?.name ?: "请先选择运行环境"); TextButton(text = "从 Hermes 刷新", enabled = !state.busy && state.active != null, onClick = { vm.discover(kind) }); Text("只展示服务端返回的内容。接口不支持时报告错误，不生成模拟数据。", fontSize = 13.sp) } }
        val list = when(kind) { "model" -> state.models; "skills" -> state.skills; else -> state.jobs }
        if(list.isEmpty()) item { RemotePanel { Text("暂无内容，或尚未刷新。") } }
        items(list, key = { "${it.body}:${it.id}" }) { row -> RemotePanel {
            Text(row.title, fontSize = 19.sp); Text(row.body)
            if(kind == "model") TextButton(text = if(state.selectedModel == row.id && state.selectedProvider == row.body) "已选择" else "选择用于后续对话", enabled = !state.busy, onClick = { vm.chooseModel(row.id, row.body) })
            if(kind == "jobs") {
                TextButton(text = if(row.enabled) "暂停" else "恢复", enabled = !state.busy, onClick = { vm.jobAction(row.id, if(row.enabled) "pause" else "resume") })
                TextButton(text = "立即执行", enabled = !state.busy, onClick = { confirmation = row.id to "run" })
                TextButton(text = "删除定时任务", enabled = !state.busy, onClick = { confirmation = row.id to "delete" })
                if(confirmation?.first == row.id) {
                    Text(if(confirmation?.second == "run") "将立即执行远端工具，确定继续？" else "将删除远端定时任务，确定继续？")
                    TextButton(text = "确认操作", enabled = !state.busy, onClick = { confirmation?.let { vm.jobAction(it.first, it.second) }; confirmation = null })
                    TextButton(text = "取消", onClick = { confirmation = null })
                }
            }
        } }
        if(kind == "jobs") item { RemotePanel {
            Text("创建定时任务", fontSize = 20.sp); RemoteField(jobName, { jobName = it }, "名称")
            RemoteField(schedule, { schedule = it }, "时间表达式，例如 0 9 * * *")
            RemoteField(prompt, { prompt = it }, "要让 Hermes 执行的任务")
            Text("按服务端时区执行，结果保存在 Hermes。创建后会按计划调用模型与工具。")
            TextButton(text = "确认创建定时任务", enabled = !state.busy && state.active != null, onClick = { vm.createJob(jobName, schedule, prompt) })
        } }
    }
}
@Composable
private fun RemotePanel(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }
}
@Composable
private fun RemoteField(value: String, change: (String) -> Unit, label: String, secret: Boolean = false) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if(field.text != value) field = field.copy(text = value)
    TextField(value = field, onValueChange = { field = it; change(it.text) }, label = label, modifier = Modifier.fillMaxWidth(),
        visualTransformation = if(secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
}
