package com.xiaoxing.app.hermes

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xiaoxing.app.hermes.runtime.HermesRuntimeService
import com.xiaoxing.app.hermes.runtime.LocalPhase
import com.xiaoxing.app.hermes.runtime.LocalRuntimeEngine
import com.xiaoxing.app.hermes.runtime.LocalRuntimeStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class RemoteRow(val id: String, val title: String, val body: String = "", val enabled: Boolean = false)
data class HermesState(
    val environments: List<Environment> = emptyList(), val active: Environment? = null,
    val busy: Boolean = false, val connected: Boolean = false, val status: String = "未连接",
    val features: Set<String> = emptySet(), val sessions: List<RemoteRow> = emptyList(),
    val messages: List<RemoteRow> = emptyList(), val sessionId: String = "", val runId: String = "",
    val runStatus: String = "", val output: String = "", val events: List<String> = emptyList(), val lastSeq: Long = -1,
    val pending: Boolean = false, val models: List<RemoteRow> = emptyList(),
    val selectedModel: String = "", val selectedProvider: String = "", val approval: String? = null,
    val skills: List<RemoteRow> = emptyList(), val jobs: List<RemoteRow> = emptyList(), val error: String? = null,
    val local: LocalRuntimeStatus = LocalRuntimeStatus())

class HermesViewModel(app: Application) : AndroidViewModel(app) {
    private val store = EnvironmentStore(app)
    private val engine = LocalRuntimeEngine(app)
    private var localJob: Job? = null
    private val mutable = MutableStateFlow(HermesState())
    val state = mutable.asStateFlow()
    private var generation = 0
    private var observer: Job? = null
    private var streamApi: HermesApi? = null
    private var pendingBody: JSONObject? = null
    private var pendingKey: String = ""
    private var sessionOffset = 0
    private fun change(block: (HermesState) -> HermesState) { mutable.update(block) }
    private val runtimeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val running = intent.getBooleanExtra(HermesRuntimeService.EXTRA_RUNNING, false)
            val error = intent.getStringExtra(HermesRuntimeService.EXTRA_ERROR)
            change {
                it.copy(local = if (running) it.local.advance(LocalPhase.Running, "就绪")
                else if (error != null) it.local.fail(error)
                else it.local.advance(LocalPhase.WaitingModel, "已停止"))
            }
        }
    }
    init {
        ContextCompat.registerReceiver(
            app, runtimeReceiver, IntentFilter(HermesRuntimeService.BROADCAST_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refreshLocalStatus()
        try {
            val environments = store.environments()
            val active = environments.find { it.id == store.active() }
            mutable.value = HermesState(environments = environments, active = active)
            restore(active)
        } catch (_: Exception) { change { it.copy(error = "无法读取安全配置，请重新配置环境") } }
    }
    private fun restore(environment: Environment?) {
        pendingBody = null; pendingKey = ""
        if (environment == null) return
        val saved = store.state(environment.id)
        pendingBody = saved.optJSONObject("pending")
        pendingKey = saved.optString("key")
        change { it.copy(sessionId = saved.optString("session"), runId = saved.optString("run"),
            runStatus = saved.optString("status"), pending = pendingBody != null,
            output = saved.optString("output"), lastSeq = saved.optLong("seq", -1),
            selectedModel = saved.optString("model"), selectedProvider = saved.optString("provider")) }
    }
    private fun persist() {
        val s = mutable.value
        s.active?.let { store.state(it.id, JSONObject().put("session", s.sessionId).put("run", s.runId)
            .put("status", s.runStatus).put("pending", pendingBody).put("key", pendingKey).put("output", s.output).put("seq", s.lastSeq)
            .put("model", s.selectedModel).put("provider", s.selectedProvider)) }
    }
    fun clearError() = change { it.copy(error = null) }
    private fun api(): HermesApi {
        val env = mutable.value.active ?: error("请先选择运行环境")
        return HermesApi(env.baseUrl, store.token(env.id))
    }
    private fun action(block: suspend (HermesApi) -> Unit) {
        if (mutable.value.busy) return
        val epoch = generation
        change { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            var client: HermesApi? = null
            try { client = api(); block(client) }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { if (epoch == generation) change { it.copy(error = e.message ?: "请求失败") } }
            finally { client?.close(); if (epoch == generation) change { it.copy(busy = false) } }
        }
    }
    private suspend fun request(client: HermesApi, method: String, path: String, body: JSONObject? = null, key: String? = null) =
        withContext(Dispatchers.IO) { client.request(method, "/" + path.trimStart('/'), body, key) }
    fun saveEnvironment(id: String?, name: String, base: String, token: String, local: Boolean) {
        try {
            require(!mutable.value.busy) { "请等待当前操作完成" }
            require(name.isNotBlank()) { "请输入环境名称" }
            val normalized = HermesApi.normalizedBase(base)
            if(local) {
                val uri = java.net.URI(normalized)
                require(uri.host == "127.0.0.1" && uri.port == 8642 && uri.path.orEmpty().isEmpty()) { "本机托管实例固定使用 http://127.0.0.1:8642" }
                require(store.environments().none { it.local && it.id != id }) { "只能配置一个托管本机实例，请编辑已有环境" }
            }
            val env = Environment(id ?: UUID.randomUUID().toString(), name.trim(), normalized, local)
            val secret = token.ifBlank { if(id != null) store.token(id) else "" }
            require(secret.isNotBlank()) { "请输入 API Token" }
            store.save(env, secret)
            change { it.copy(environments = store.environments()) }
            select(env.id)
        } catch(e: Exception) { change { it.copy(error = e.message ?: "保存环境失败") } }
    }
    fun canSubmit(): Boolean = mutable.value.connected && !mutable.value.busy && RunPolicy.canSend(mutable.value.runStatus, mutable.value.pending)
    fun select(id: String?) {
        if (mutable.value.busy) return
        try { persist() } catch (_: Exception) { change { it.copy(error = "无法保存当前任务状态，未切换环境") }; return }
        observer?.cancel(); streamApi?.close(); generation++
        store.activate(id)
        mutable.value = HermesState(environments = store.environments(), active = store.environments().find { it.id == id })
        try { restore(mutable.value.active) } catch (_: Exception) { change { it.copy(error = "恢复环境失败") } }
        if (mutable.value.active?.local == true) localStart()
    }
    fun remove(id: String) {
        if(mutable.value.busy) return
        if(mutable.value.active?.id == id) select(null)
        store.remove(id); change { it.copy(environments = store.environments()) }
    }
    fun connect() = action { client ->
        change { it.copy(connected = false, status = "正在验证服务…") }
        val cap = request(client, "GET", "v1/capabilities")
        require(cap.optString("platform") == "hermes-agent") { "此地址不是 Hermes API Server" }
        val f = cap.optJSONObject("features") ?: JSONObject()
        val features = f.keys().asSequence().filter { f.optBoolean(it) }.toSet()
        val ready = request(client, "GET", "health/detailed")
        change { it.copy(connected = true, features = features, status = "已认证 · 就绪状态：${ready.optString("status", "未知")}") }
        if(cap.optJSONObject("endpoints")?.has("sessions") == true) loadSessions(client, false)
        if(mutable.value.sessionId.isNotBlank()) loadMessages(client)
        if(mutable.value.runId.isNotBlank()) { refreshRun(client); if(running()) observe() }
    }
    private suspend fun loadSessions(client: HermesApi, more: Boolean) {
        val offset = if(more) sessionOffset + 50 else 0
        val result = request(client, "GET", "api/sessions?limit=50&offset=$offset&source=api_server")
        val rows = rows(result.optJSONArray("data") ?: JSONArray()) { row -> RemoteRow(row.optString("id"), row.optString("title").ifBlank { row.optString("id") }, row.optString("source")) }
        sessionOffset = offset
        change { it.copy(sessions = if(more) (it.sessions + rows).distinctBy { r -> r.id } else rows) }
    }
    fun sessions(more: Boolean = false) = action { loadSessions(it, more) }
    fun newSession() = action { client ->
        require(!mutable.value.pending && !running()) { "请先处理当前任务" }
        val row = request(client, "POST", "api/sessions", JSONObject().put("title", "小星对话")).getJSONObject("session")
        streamApi?.close(); observer?.cancelAndJoin()
        change { it.copy(sessionId = row.getString("id"), messages = emptyList(), runId = "", runStatus = "", output = "", lastSeq = -1) }; persist(); loadSessions(client, false)
    }
    fun openSession(id: String) = action { client ->
        require(!running() && !mutable.value.pending) { "请先处理当前任务" }
        streamApi?.close(); observer?.cancelAndJoin()
        change { it.copy(sessionId = id, runId = "", runStatus = "", output = "", lastSeq = -1) }; persist(); loadMessages(client)
    }
    private suspend fun loadMessages(client: HermesApi) {
        val id = mutable.value.sessionId
        if(id.isEmpty()) return
        val result = request(client, "GET", "api/sessions/${HermesApi.segment(id)}/messages?inline_images=false")
        val data = result.optJSONArray("messages") ?: result.optJSONArray("data") ?: JSONArray()
        change { it.copy(messages = rows(data) { row -> RemoteRow(row.optString("id", UUID.randomUUID().toString()), row.optString("role"), contentText(row.opt("content"))) }) }
    }
    fun running(): Boolean = RunPolicy.active(mutable.value.runStatus)
    fun send(text: String) = action { client ->
        require(mutable.value.connected) { "请先测试连接" }
        require("run_submission" in mutable.value.features) { "此 Hermes 不支持 Runs API" }
        require(RunPolicy.canSend(mutable.value.runStatus, pendingBody != null)) { "当前任务尚未确认，请恢复或停止" }
        require(text.isNotBlank()) { "消息不能为空" }
        var sid = mutable.value.sessionId
        if(sid.isBlank()) {
            val row = request(client, "POST", "api/sessions", JSONObject().put("title", text.take(40))).getJSONObject("session")
            sid = row.getString("id")
            change { it.copy(sessionId = sid) }
        }
        val body = JSONObject().put("input", text).put("session_id", sid)
        if(mutable.value.selectedModel.isNotBlank()) body.put("model", mutable.value.selectedModel).put("provider", mutable.value.selectedProvider)
        pendingBody = body; pendingKey = UUID.randomUUID().toString()
        change { it.copy(pending = true, runId = "", runStatus = "submitting", output = "", lastSeq = -1, events = emptyList()) }
        persist() // Durable before admission: never generate another key after an ambiguous timeout.
        submit(client)
    }
    private suspend fun submit(client: HermesApi) {
        val body = pendingBody ?: return
        val result = request(client, "POST", "v1/runs", body, pendingKey)
        val run = result.getString("run_id")
        pendingBody = null
        change { it.copy(runId = run, runStatus = result.optString("status", "running"), pending = false) }; persist()
        observe()
    }
    fun retrySubmission() = action { client ->
        require(pendingBody != null) { "没有待确认的提交" }
        val cap = request(client, "GET", "v1/capabilities")
        require(cap.optString("platform") == "hermes-agent") { "此地址不是 Hermes API Server" }
        submit(client)
    }
    fun recover() = action { client ->
        require(mutable.value.runId.isNotBlank()) { "没有可恢复的任务" }
        streamApi?.close(); observer?.cancelAndJoin()
        refreshRun(client); if(running()) observe()
    }
    private suspend fun refreshRun(client: HermesApi) {
        val result = request(client, "GET", "v1/runs/${HermesApi.segment(mutable.value.runId)}")
        change { it.copy(runStatus = result.optString("status", "unknown"), output = result.optString("output", it.output), approval = result.optJSONObject("approval")?.toString()) }
        persist()
        if(!running()) loadMessages(client)
    }
    private fun observe() {
        observer?.cancel(); streamApi?.close()
        val epoch = generation
        val runId = mutable.value.runId
        observer = viewModelScope.launch {
            val client = api(); streamApi = client
            try {
                withContext(Dispatchers.IO) {
                    client.stream(runId, lastSeq = mutable.value.lastSeq) { event, payload ->
                        if(epoch == generation) {
                            change { RunPolicy.applyEvent(it, event, payload) }
                        }
                    }
                }
                if(epoch == generation) { persist(); refreshRun(client) }
            } catch(cancel: CancellationException) { throw cancel }
            catch(_: Exception) { if(epoch == generation) { persist(); change { it.copy(error = "事件连接已中断。任务可能仍在执行，请点恢复状态，勿重复发送。") } } }
            finally { client.close(); if(streamApi === client) streamApi = null }
        }
    }
    fun stop() = action { client ->
        require("run_stop" in mutable.value.features) { "服务不支持停止" }
        request(client, "POST", "v1/runs/${HermesApi.segment(mutable.value.runId)}/stop", JSONObject())
        change { it.copy(runStatus = "stopping") }; persist(); refreshRun(client)
    }
    fun approve(choice: String) = action { client ->
        require(choice in setOf("once", "deny"))
        val approval = JSONObject(mutable.value.approval ?: error("没有待审批操作"))
        val requestId = approval.getString("request_id")
        request(client, "POST", "v1/runs/${HermesApi.segment(mutable.value.runId)}/approval", JSONObject().put("choice", choice).put("request_id", requestId))
        change { it.copy(approval = null) }; refreshRun(client)
    }
    fun discover(kind: String) = action { client ->
        when(kind) {
            "skills" -> {
                val result = request(client, "GET", "v1/skills")
                change { it.copy(skills = rows(result.optJSONArray("data") ?: result.optJSONArray("items") ?: JSONArray()) { row -> RemoteRow(row.optString("name"), row.optString("name"), row.optString("description")) }) }
            }
            "jobs" -> loadJobs(client)
            "model" -> {
                val result = request(client, "GET", "api/model/options")
                val list = mutableListOf<RemoteRow>()
                val providers = result.optJSONArray("providers") ?: JSONArray()
                for(i in 0 until providers.length()) {
                    val p = providers.getJSONObject(i)
                    if(p.has("authenticated") && !p.optBoolean("authenticated")) continue
                    val provider = p.getString("slug")
                    val models = p.optJSONArray("models") ?: JSONArray()
                    for(j in 0 until models.length()) {
                        val model = models.getString(j)
                        if(model.isNotBlank()) list.add(RemoteRow(model, model, provider))
                    }
                }
                change { it.copy(models = list) }
            }
        }
    }
    fun chooseModel(model: String, provider: String) { change { it.copy(selectedModel = model, selectedProvider = provider) }; persist() }
    private suspend fun loadJobs(client: HermesApi) {
        val result = request(client, "GET", "api/jobs?include_disabled=true")
        change { it.copy(jobs = rows(result.optJSONArray("jobs") ?: JSONArray()) { row -> RemoteRow(row.getString("id"), row.optString("name"), "${row.optString("schedule_display")}\n${row.optString("prompt")}\n状态：${row.optString("last_status")}\n下次：${row.optString("next_run_at")}", row.optBoolean("enabled")) }) }
    }
    fun jobAction(id: String, operation: String) = action { client ->
        require(operation in setOf("pause", "resume", "run", "delete"))
        request(client, if(operation == "delete") "DELETE" else "POST", "api/jobs/${HermesApi.segment(id)}" + if(operation == "delete") "" else "/$operation", if(operation == "delete") null else JSONObject())
        loadJobs(client)
    }
    fun createJob(name: String, schedule: String, prompt: String) = action { client ->
        require(name.isNotBlank() && schedule.isNotBlank() && prompt.isNotBlank()) { "请填写名称、时间表达式和任务" }
        request(client, "POST", "api/jobs", JSONObject().put("name", name).put("schedule", schedule).put("prompt", prompt).put("deliver", "local"))
        loadJobs(client)
    }

    private fun localStatus(block: (LocalRuntimeStatus) -> LocalRuntimeStatus) =
        change { it.copy(local = block(it.local)) }

    /** 安装并启动本机 Hermes：下载/校验/解压/安装 → 前台服务启动。串行，失败 fail-closed。 */
    fun localInstall() {
        if (localJob?.isActive == true) return
        val env = mutable.value.active
        if (env == null || !env.local) { change { it.copy(error = "请先选择本机环境") }; return }
        localJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val token = store.token(env.id)
                engine.install(token) { phase, detail ->
                    localStatus { it.advance(phase, detail).appendLog("$phase: $detail") }
                }
                localStatus { it.advance(LocalPhase.Starting, "启动网关").appendLog("启动前台服务") }
                withContext(Dispatchers.Main) { HermesRuntimeService.start(getApplication(), token) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (t: Throwable) {
                // NoClassDefFoundError 等 JVM Error 也要 fail-closed 到页面，不能让进程崩溃。
                localStatus { it.fail(t.message ?: t.javaClass.simpleName).appendLog("失败：${t.javaClass.simpleName}: ${t.message}") }
            }
        }
    }

    /** 启动已安装的本机网关（打开小星时自动恢复也走这里）。 */
    fun localStart() {
        val env = mutable.value.active ?: return
        if (!env.local || !engine.isInstalled()) return
        viewModelScope.launch(Dispatchers.Main) {
            HermesRuntimeService.start(getApplication(), store.token(env.id))
            localStatus { it.advance(LocalPhase.Starting, "启动网关") }
        }
    }

    fun localStop() {
        if (mutable.value.local.busy) return
        localStatus { it.advance(LocalPhase.Stopping) }
        viewModelScope.launch(Dispatchers.IO) {
            HermesRuntimeService.stop(getApplication())
            localStatus { it.advance(LocalPhase.WaitingModel, "已停止") }
        }
    }

    /** 配置模型提供商：写入 guest 配置，key 不落日志。 */
    fun localConfigureModel(provider: String, model: String, providerKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val env = mutable.value.active ?: error("请先选择本机环境")
                engine.writeGuestConfig(store.token(env.id), provider, model, providerKey)
                localStatus { it.appendLog("已写入模型配置：$provider / $model") }
            } catch (e: Exception) { change { it.copy(error = e.message ?: "配置失败") } }
        }
    }

    fun refreshLocalStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val phase = when {
                !engine.isInstalled() -> LocalPhase.NotInstalled
                else -> mutable.value.local.phase.takeIf { it != LocalPhase.NotInstalled } ?: LocalPhase.WaitingModel
            }
            localStatus { it.copy(phase = phase, runtimeVersion = engine.installedVersion(), log = engine.logTail()) }
        }
    }

    override fun onCleared() {
        observer?.cancel(); streamApi?.close(); localJob?.cancel()
        getApplication<Application>().unregisterReceiver(runtimeReceiver)
    }
}
private fun rows(array: JSONArray, convert: (JSONObject) -> RemoteRow): List<RemoteRow> = List(array.length()) { convert(array.getJSONObject(it)) }
private fun contentText(value: Any?): String = when(value) {
    is String -> value
    is JSONArray -> (0 until value.length()).joinToString("\n") { value.optJSONObject(it)?.optString("text").orEmpty() }
    else -> ""
}
