package com.xiaoxing.app.hermes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.xiaoxing.app.hermes.runtime.HermesInstaller
import com.xiaoxing.app.hermes.runtime.LocalModels
import com.xiaoxing.app.hermes.runtime.ModelEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.xiaoxing.app.BuildConfig
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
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
fun HermesConnectionPage(vm: HermesViewModel, openModels: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var base by rememberSaveable { mutableStateOf("") }
    var local by rememberSaveable { mutableStateOf(false) }
    var protocolName by rememberSaveable { mutableStateOf(ConnectionProtocol.API_SERVER.name) }
    val token = remember(editId, base, protocolName) { TextFieldState() }
    var username by remember(state.active?.id) { mutableStateOf("") }
    val loginSecret = remember(state.active?.id) { TextFieldState() }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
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
            TextButton(text = if(state.active?.id == env.id) "当前环境" else "切换到此环境", enabled = !state.busy && state.active?.id != env.id, onClick = { vm.select(env.id) })
            TextButton(text = "编辑连接", enabled = !state.busy, onClick = { editId = env.id; name = env.name; base = env.baseUrl; token.setTextAndPlaceCursorAtEnd(""); local = env.local; protocolName = env.protocol.name; editing = true })
            TextButton(text = "删除环境", enabled = !state.busy, onClick = { confirmDelete = env.id })
            if(confirmDelete == env.id) { Text(if (env.local) "将停止本机网关、移除连接与聊天缓存，保留 Hermes 模型配置和笔记。" else "移除本机连接、草稿与聊天缓存，保留服务器数据。"); TextButton(text = "确认移除", onClick = { vm.remove(env.id); confirmDelete = null }) }
        } }
        item { TextButton(text = "添加远端环境", enabled = !state.busy, onClick = { editId = null; name = "我的 Hermes"; base = "https://"; token.setTextAndPlaceCursorAtEnd(""); local = false; protocolName = ConnectionProtocol.API_SERVER.name; editing = true }, modifier = Modifier.fillMaxWidth()) }
        if (state.environments.none { it.local }) item { RemotePanel {
            Text("本机 Hermes · Termux 原生版", fontSize = 20.sp)
            Text(if (BuildConfig.OFFLINE_TERMUX) "已内置 ARM64 运行时，无需另装 Termux。" else "首次联网下载约 198 MB，无需另装 Termux。")
            Text("请预留 1.5 GB 空间，安装时可以离开此页面。使用在线模型仍需网络和密钥。", fontSize = 13.sp)
            TextButton(text = "一键安装并启动", enabled = !state.busy && !state.local.busy, onClick = {
                val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
                vm.saveEnvironment(null, "本机 Hermes", LOCAL_HERMES_BASE, secret, true)
                if (vm.state.value.active?.local == true && vm.state.value.local.phase == LocalPhase.NotInstalled) vm.localInstall()
            })
        } }
        if(editing) item { RemotePanel {
            RemoteField(name, { name = it }, "环境名称")
            if (!local && editId == null) {
                Text("连接类型")
                TextButton(text = if (protocolName == ConnectionProtocol.API_SERVER.name) "已选择：API Server（HTTP/SSE）" else "API Server（HTTP/SSE）", onClick = { protocolName = ConnectionProtocol.API_SERVER.name })
                TextButton(text = if (protocolName == ConnectionProtocol.DASHBOARD.name) "已选择：Dashboard（REST/WebSocket）" else "Dashboard（REST/WebSocket）", onClick = { protocolName = ConnectionProtocol.DASHBOARD.name })
            }
            if(local) Text("服务根地址：$LOCAL_HERMES_BASE（固定使用 http 回环、8642、无路径）", fontSize = 13.sp)
            else RemoteField(base, { base = it }, "服务根地址（不要追加 /v1）")
            CredentialField(token, if (editId != null) "新 Token（留空保留原值）" else if (protocolName == ConnectionProtocol.DASHBOARD.name && !local) "Bearer Token（账号登录可留空）" else "API Token")
            Text(if(local) "本机实例使用应用私有目录，配置与其他应用隔离。" else "只连接可信 Hermes。更换地址或协议请添加新环境；保存后可使用 Dashboard 账号登录。")
            TextButton(text = "保存环境", enabled = !state.busy, onClick = {
                vm.clearError(); vm.saveEnvironment(editId, name, base, token.text.toString(), local, ConnectionProtocol.valueOf(protocolName))
                if (vm.state.value.error == null) { token.setTextAndPlaceCursorAtEnd(""); editing = false }
            })
            TextButton(text = "取消编辑", onClick = { token.setTextAndPlaceCursorAtEnd(""); editing = false })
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
            CredentialField(loginSecret, "密码")
            TextButton(text = "账号登录并连接", enabled = !state.busy && username.isNotBlank() && loginSecret.text.isNotBlank(), onClick = {
                vm.login(username, loginSecret.text.toString()); loginSecret.setTextAndPlaceCursorAtEnd("")
            })
            Text("选择当前服务器返回的 Profile。切换后聊天、草稿与缓存按 Profile 单独保存。", fontSize = 13.sp)
            state.profiles.forEach { profile ->
                TextButton(text = if (profile == state.active?.profile) "当前 Profile：$profile" else "切换到 Profile：$profile",
                    enabled = !state.busy && profile != state.active?.profile, onClick = { vm.switchProfile(profile) })
            }
        } }
        if(state.active?.local == true) item { RemotePanel {
            Text("本机 Hermes · Termux 原生版", fontSize = 20.sp)
            Text("阶段：${state.local.phase.label}　${state.local.detail}")
            if(state.local.runtimeVersion.isNotBlank()) Text("运行时版本：${state.local.runtimeVersion}", fontSize = 13.sp)
            if (state.local.detail.contains("已保留旧版本") || state.local.detail.startsWith("检查失败：")) {
                Text(state.local.detail, color = COUITheme.colorScheme.error)
            }
            when(state.local.phase) {
                LocalPhase.NotInstalled, LocalPhase.Failed -> {
                    TextButton(text = if (state.local.phase == LocalPhase.Failed) "重试安装并启动" else "安装并启动", enabled = !state.local.busy, onClick = vm::localInstall)
                    if (state.local.runtimeVersion.isNotBlank()) TextButton(text = "配置模型提供商", onClick = openModels)
                }
                LocalPhase.WaitingModel ->
                    Row { TextButton(text = "启动", onClick = vm::localStart); TextButton(text = "配置模型提供商", onClick = openModels) }
                LocalPhase.Running ->
                    Row { TextButton(text = "停止", onClick = vm::localStop); TextButton(text = "重启", onClick = vm::localRestart); TextButton(text = "配置模型提供商", onClick = openModels) }
                else -> Text("处理中…", fontSize = 13.sp)
            }
            if(state.local.log.isNotEmpty()) {
                Text("日志", fontSize = 16.sp)
                state.local.log.takeLast(8).forEach { Text(it, fontSize = 12.sp, color = COUITheme.colorScheme.labelSecondary) }
            }
            TextButton(text = "检查运行时与模型配置", enabled = !state.local.busy && !state.busy && state.local.phase == LocalPhase.Running,
                onClick = vm::checkLocalRuntime)
            Text("Hermes 原生版 · 仅监听 127.0.0.1:8642。保存模型配置后自动重启网关。", fontSize = 13.sp)
        } }
    }

}

@Composable
fun HermesInventoryPage(kind: String, vm: HermesViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var query by rememberSaveable(state.active?.id, state.active?.profile) { mutableStateOf("") }
    LaunchedEffect(kind, state.active?.id, state.active?.profile, state.local.phase) {
        if (kind == "model" && state.active?.local == true && !state.local.busy) vm.refreshLocalModels()
    }
    val scope = state.active?.let { ChatScope(it.id, it.profile) }
    var jobName by rememberSaveable(scope) { mutableStateOf("") }
    var schedule by rememberSaveable(scope) { mutableStateOf("") }
    var prompt by rememberSaveable(scope) { mutableStateOf("") }
    var confirmation by remember(scope) { mutableStateOf<Pair<String, String>?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel { Text(state.active?.name ?: "请先选择运行环境"); TextButton(text = "从 Hermes 刷新", enabled = !state.busy && state.active != null && (kind != "jobs" || state.editingJob == null), onClick = { vm.discover(kind) }); Text("只展示服务端返回的内容。接口不支持时报告错误，不生成模拟数据。", fontSize = 13.sp) } }
        if (state.error != null) item { RemotePanel {
            Text(state.error!!)
            TextButton(text = "知道了", onClick = vm::clearError)
        } }
        if (kind == "model") {
            if (state.active?.local == true || state.active?.protocol == ConnectionProtocol.DASHBOARD) item {
                key(state.active?.id, state.active?.profile) { ModelSettingsPanel(state, vm) }
            }
            item { RemotePanel {
                Text(when (state.active?.protocol) {
                    ConnectionProtocol.DASHBOARD -> "选择模型将更新远端 Dashboard 的当前 Profile。"
                    ConnectionProtocol.API_SERVER -> if (state.active?.local == true) "列表选择仅覆盖后续聊天，跟随默认时由 Hermes 决定。"
                        else "远端 API Server 只支持查看和选择模型。管理第三方密钥请使用支持此功能的 Dashboard。"
                    null -> "请先在运行环境中添加本机或远端 Hermes。"
                }, fontSize = 14.sp)
                if (state.selectedModel.isNotBlank()) {
                    Text("当前选择 · ${state.selectedProvider} / ${state.selectedModel}")
                    if (state.active?.protocol == ConnectionProtocol.API_SERVER)
                        TextButton(text = "跟随 Hermes 默认模型", enabled = !state.busy, onClick = vm::useDefaultModel)
                }
                if (state.models.isNotEmpty()) RemoteField(query, { query = it }, "搜索模型或提供商")
            } }
        }
        if (kind == "jobs" && state.schedulerUnavailable) item { RemotePanel {
            Text("本机调度服务未运行。请启动完整网关或切换到可用的远端环境。")
        } }
        if (kind != "jobs") {
            val list = if (kind == "model") state.models.filter {
                it.id.contains(query.trim(), true) || it.body.contains(query.trim(), true)
            } else state.skills
            if (list.isEmpty()) item { RemotePanel { Text("暂无内容，或尚未刷新。") } }
            items(list, key = { "${it.body.length}:${it.body}:${it.id}" }) { row -> RemotePanel {
                Text(row.title, fontSize = 19.sp)
                Text(row.body)
                if (kind == "model") TextButton(
                    text = if (state.selectedModel == row.id && state.selectedProvider == row.body) "已选择" else "选择用于后续对话",
                    enabled = !state.busy && (state.active?.local != true || !state.local.busy),
                    onClick = { vm.chooseModel(row.id, row.body) })
            } }
            return@LazyColumn
        }
        if (state.jobs.isEmpty()) item { RemotePanel { Text("暂无定时任务，或尚未刷新。") } }
        val idle = !state.busy && state.editingJob == null
        items(state.jobs, key = { it.id }) { job -> RemotePanel {
            val draft = state.editingJob?.takeIf { it.id == job.id }
            if (draft != null) {
                Text("编辑定时任务", fontSize = 20.sp)
                RemoteField(draft.name, { vm.editJob(draft.copy(name = it)) }, "名称")
                RemoteField(draft.schedule, { vm.editJob(draft.copy(schedule = it)) }, "时间表达式，例如 0 9 * * *")
                RemoteField(draft.prompt, { vm.editJob(draft.copy(prompt = it)) }, "要让 Hermes 执行的任务")
                Text("按服务端时区执行。更改时间表达式后，服务端将重新计算下次执行时间。")
                TextButton(text = "保存定时任务", enabled = !state.busy && !state.schedulerUnavailable && draft != job &&
                    (draft.schedule.isNotBlank() || job.schedule.isBlank()) && (draft.prompt.isNotBlank() || job.prompt.isBlank()),
                    onClick = vm::updateJob)
                TextButton(text = "取消编辑", enabled = !state.busy, onClick = { vm.editJob(null) })
                return@RemotePanel
            }
            Text(job.name.ifBlank { job.id }, fontSize = 19.sp)
            Text("计划 · ${job.scheduleDisplay.ifBlank { job.schedule.ifBlank { "未提供" } }}")
            if (job.prompt.isNotBlank()) Text(job.prompt)
            Text("下次执行 · ${if (job.enabled) job.nextRun.ifBlank { "未提供" } else "已暂停"}")
            if (job.lastRun.isNotBlank()) Text("上次执行 · ${job.lastRun} ${job.lastStatus}")
            if (job.lastResult.isNotBlank()) Text(job.lastResult)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = if (job.enabled) "暂停" else "恢复", enabled = idle && (job.enabled || !state.schedulerUnavailable),
                    onClick = { vm.jobAction(job.id, if (job.enabled) "pause" else "resume") })
                TextButton(text = "编辑", enabled = idle && !state.schedulerUnavailable, onClick = {
                    confirmation = null
                    vm.editJob(job)
                })
                TextButton(text = "立即执行", enabled = idle && !state.schedulerUnavailable, onClick = { confirmation = job.id to "run" })
            }
            TextButton(text = if (state.jobHistoryId == job.id) "刷新执行记录" else "查看执行记录",
                enabled = idle, onClick = { vm.loadJobHistory(job.id) })
            if (state.jobHistoryId == job.id) {
                if (state.jobHistory.isEmpty()) Text("服务端没有返回执行记录。")
                state.jobHistory.forEach { execution ->
                    Text("${execution.status.ifBlank { "状态未提供" }} · ${execution.startedAt.ifBlank { "时间未提供" }}")
                    if (execution.finishedAt.isNotBlank() && execution.finishedAt != execution.startedAt) Text("结束 · ${execution.finishedAt}")
                    if (execution.result.isNotBlank()) Text(execution.result)
                }
            }
            TextButton(text = "删除定时任务", enabled = idle, onClick = { confirmation = job.id to "delete" })
            if (confirmation?.first == job.id) {
                Text(if (confirmation?.second == "run") "将立即执行远端工具，确定继续？" else "将删除远端定时任务，确定继续？")
                TextButton(text = "确认操作", enabled = idle, onClick = {
                    confirmation?.let { vm.jobAction(it.first, it.second) }
                    confirmation = null
                })
                TextButton(text = "取消", onClick = { confirmation = null })
            }
        } }
        if (!state.schedulerUnavailable && state.editingJob == null) item { RemotePanel {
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
private fun CredentialField(field: TextFieldState, label: String) {
    val c = COUITheme.colorScheme
    Text(label, fontSize = 13.sp, color = c.labelSecondary)
    BasicSecureTextField(state = field, textObfuscationMode = TextObfuscationMode.Hidden,
        modifier = Modifier.fillMaxWidth().background(c.background, RoundedCornerShape(12.dp)).padding(14.dp),
        textStyle = TextStyle(color = c.labelPrimary, fontSize = 16.sp), cursorBrush = SolidColor(c.primary))
}

@Composable
private fun RemoteField(value: String, change: (String) -> Unit, label: String) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if(field.text != value) field = field.copy(text = value)
    TextField(value = field, onValueChange = { field = it; change(it.text) }, label = label, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun ModelSettingsPanel(state: HermesState, vm: HermesViewModel) {
    val remote = state.active?.protocol == ConnectionProtocol.DASHBOARD
    val saved = state.localModels
    var custom by rememberSaveable { mutableStateOf(true) }
    var name by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("chat_completions") }
    val secretField = remember(name, url, custom) { TextFieldState() }
    val secret = secretField.text.toString()
    var expanded by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<ModelEndpoint?>(null) }
    var probing by remember { mutableStateOf(false) }
    var result by remember(url, secret, custom) { mutableStateOf<List<String>>(emptyList()) }
    var message by remember(url, secret, custom) { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val enabled = (if (remote) state.connected else !state.local.busy) && !state.busy && state.taskSettled && !probing
    fun edit(row: ModelEndpoint?) {
        name = row?.name.orEmpty()
        url = row?.url.orEmpty()
        model = row?.model.orEmpty()
        mode = row?.mode ?: "chat_completions"
        secretField.setTextAndPlaceCursorAtEnd("")
        filter = ""
        expanded = true
        custom = true
        remove = null
    }

    RemotePanel {
        Text(if (remote) "Dashboard · ${state.active.profile}" else "本机 Hermes 默认模型", fontSize = 20.sp)
        if (remote) {
            Text(state.active.baseUrl.orEmpty())
            TextButton(text = "读取远端第三方接口", enabled = state.connected && !state.busy, onClick = vm::readDashboardModels)
            if (state.modelNotice.isBlank()) {
                Text("连接 Dashboard 后读取配置。需要服务器支持自定义接口管理并允许当前账号修改。")
                return@RemotePanel
            }
        }
        Text(if (saved.model.isBlank()) "尚未配置默认模型" else "${saved.provider} / ${saved.model}")
        if (!remote) Text("网关 · ${state.local.summary}　${state.local.detail}", fontSize = 13.sp)
        if (state.modelNotice.isNotBlank()) Text(state.modelNotice, color = COUITheme.colorScheme.primary)
        state.modelError?.let { message ->
            RemotePanel {
                Text("模型推理测试未通过", color = COUITheme.colorScheme.error)
                Text(message)
            }
        }
        if (!remote && state.local.phase == LocalPhase.NotInstalled) {
            Text("请从运行环境安装本机 Hermes。")
            return@RemotePanel
        }
        if (!state.taskSettled) Text("请先完成或停止当前聊天任务，再修改模型配置。")
        for (row in saved.endpoints) {
            Text("${if (saved.provider == row.slug) "✓ " else ""}${row.name} · ${row.model}", fontSize = 17.sp)
            Text(row.url, fontSize = 13.sp)
            Row {
                TextButton(text = "编辑", enabled = enabled, onClick = { edit(row) })
                if (saved.provider != row.slug) {
                    TextButton(text = "设为默认", enabled = enabled, onClick = {
                        expanded = false; secretField.setTextAndPlaceCursorAtEnd(""); vm.saveModel(row, "")
                    })
                    TextButton(text = "移除", enabled = enabled, onClick = { remove = row })
                }
            }
            if (remove == row) {
                Text(if (remote) "确定从远端当前 Profile 删除该提供商？" else "将从 Hermes 删除此提供商和专用密钥，并重启网关。")
                Row {
                    TextButton(text = "确认移除", enabled = enabled, onClick = {
                        remove = null; expanded = false; secretField.setTextAndPlaceCursorAtEnd(""); vm.saveModel(row, "", delete = true)
                    })
                    TextButton(text = "取消", onClick = { remove = null })
                }
            }
        }
        Row {
            TextButton(text = "添加第三方接口", enabled = enabled, onClick = { edit(null) })
            if (!remote) TextButton(text = "内置提供商", enabled = enabled, onClick = {
                edit(null); custom = false
                if (saved.provider in HermesInstaller.builtinProviders) { name = saved.provider; model = saved.model }
            })
        }
        if (expanded) {
            if (custom) {
                RemoteField(name, { name = it }, "接口标识，如 my-api")
                Text("使用相同标识会更新已有配置。不同平台请分别命名。", fontSize = 13.sp)
                RemoteField(url, { url = it }, "Base URL，如 https://example.com/v1")
                LocalModels.modes.forEach { (id, label) ->
                    TextButton(text = if (mode == id) "✓ $label" else label,
                        enabled = !probing, onClick = { mode = id })
                }
            } else {
                RemoteField(name, { name = it }, "提供商 ID，如 deepseek")
                Text(HermesInstaller.builtinProviders.joinToString(" · "), fontSize = 13.sp)
            }
            CredentialField(secretField, "API Key（原地址可留空保留）")
            Text(if (remote) "保存时密钥会发送至 ${state.active.baseUrl}，写入 Profile · ${state.active.profile}。仅使用可信服务器。"
                else "密钥保存在应用私有目录的 Hermes .env。仅填写你信任的服务，勿输入网关 Token。", fontSize = 13.sp)
            if (!remote && custom && mode != "anthropic_messages") {
                TextButton(text = if (probing) "正在读取…" else "测试连接并获取模型列表",
                    enabled = enabled && url.isNotBlank() && secret.isNotBlank(), onClick = {
                        val endpoint = url.trim()
                        val key = secret.trim()
                        probing = true
                        message = ""; result = emptyList(); filter = ""
                        scope.launch {
                            try {
                                val ids = withContext(Dispatchers.IO) { LocalModels.probe(endpoint, key) }
                                if (endpoint == url.trim() && key == secretField.text.toString().trim()) {
                                    result = ids
                                    message = "读取到 ${ids.size} 个模型。也可以手动填写模型 ID。"
                                }
                            } catch (_: Exception) {
                                message = "读取失败，请检查地址和密钥。部分服务不支持 /models，可手动填写。"
                            } finally { probing = false }
                        }
                    })
                if (message.isNotBlank()) Text(message, fontSize = 13.sp)
                if (result.size > 8) RemoteField(filter, { filter = it }, "搜索返回的模型")
                result.asSequence().filter { it.contains(filter.trim(), true) }.take(8).forEach { id ->
                    TextButton(text = if (model == id) "✓ $id" else id, onClick = { model = id })
                }
            }
            RemoteField(model, { model = it }, "模型 ID，如 deepseek-chat")
            if (!remote && custom) {
                if (mode == "anthropic_messages") Text("Anthropic API Key 会通过 x-api-key 请求头发送，不会放入 Bearer Authorization。", fontSize = 12.sp)
                Text("真实推理测试会发送“Reply with OK.”，并限制为最多 16 个输出 token，服务商可能计费。")
                TextButton(text = if (state.modelBusy) "正在验证模型…" else "测试真实回复", enabled = enabled && !state.modelBusy && url.isNotBlank() && model.isNotBlank() && secret.isNotBlank(), onClick = {
                    vm.testModel(ModelEndpoint(name.trim().lowercase(), model.trim(), url.trim(), mode), secret.trim())
                })
            }
            Text(if (remote) "保存会修改此远端 Profile 的默认模型。" else "保存会修改 Hermes 的默认模型、清除聊天的模型覆盖，并重新启动网关。", fontSize = 13.sp)
            TextButton(text = if (remote) "保存到远端并设为默认" else "保存为默认并启动", enabled = enabled && name.isNotBlank() && model.isNotBlank() &&
                (!custom || url.isNotBlank()), onClick = {
                vm.saveModel(ModelEndpoint(name.trim().lowercase(), model.trim(), if (custom) url.trim() else "", mode), secret.trim())
                secretField.setTextAndPlaceCursorAtEnd("")
            })
            TextButton(text = "收起", enabled = !probing, onClick = { secretField.setTextAndPlaceCursorAtEnd(""); expanded = false })
        }
    }
}

@Composable
internal fun DashboardSettingsPage(kind: String, vm: HermesViewModel, connect: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val env = state.active
    var selected by remember(kind, env) { mutableStateOf<SettingRow?>(null) }
    val inputs = remember(kind, env, selected) { mutableStateMapOf<String, TextFieldState>() }
    val available = state.connected && env?.protocol == ConnectionProtocol.DASHBOARD
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel {
            if (!available) {
                Text("请先连接支持此功能的 Hermes Dashboard。")
                TextButton(text = "运行环境", onClick = connect)
            } else {
                Text("${env.baseUrl} · ${env.profile}", fontSize = 14.sp)
                if (kind == "devices") Text("这里管理消息平台的用户授权，不代表手机硬件配对。")
                if (kind == "memoryService") Text("切换服务不会上传本机笔记，也不会清空原有记忆。")
                TextButton(text = "从 Dashboard 刷新", enabled = !state.busy, onClick = {
                    selected = null; vm.dashboardSettings(kind)
                })
            }
            state.error?.let { Text(it) }
        } }
        if (available && state.settingsKind == kind) {
            if (state.settingsRows.isEmpty()) item { RemotePanel { Text("服务器未返回任何记录。") } }
            items(state.settingsRows) { row -> RemotePanel {
                Text(row.title, fontSize = 18.sp)
                Text(row.detail)
                if (row.action.isNotBlank() && selected != row) {
                    TextButton(text = row.action, enabled = !state.busy, onClick = { selected = row })
                }
                if (selected == row) {
                    if (row.fields.isNotEmpty()) {
                        Text("只填写需要修改的字段，留空保留原值。提交后此平台可能立即上线。")
                        row.fields.forEach { field ->
                            CredentialField(inputs.getOrPut(field) { TextFieldState() }, field)
                        }
                    }
                    Text("确认对远端 ${env.profile} 执行「${row.action}」？")
                    Row {
                        TextButton(text = "确认提交", enabled = !state.busy, onClick = {
                            vm.dashboardSettings(kind, row, inputs.mapValues { it.value.text.toString() })
                            selected = null
                        })
                        TextButton(text = "取消", onClick = { selected = null })
                    }
                }
            } }
        }
    }
}
