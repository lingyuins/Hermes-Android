package com.xiaoxing.app.hermes

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xiaoxing.app.hermes.runtime.GatewayStatus
import com.xiaoxing.app.hermes.runtime.GatewayStatusStore
import com.xiaoxing.app.hermes.runtime.HermesRuntimeService
import com.xiaoxing.app.hermes.runtime.LocalPhase
import com.xiaoxing.app.hermes.runtime.LocalModels
import com.xiaoxing.app.hermes.runtime.ModelEndpoint
import com.xiaoxing.app.hermes.runtime.ModelTestResult
import com.xiaoxing.app.hermes.runtime.LocalRuntimeEngine
import com.xiaoxing.app.hermes.runtime.LocalRuntimeStatus
import com.xiaoxing.app.NotificationCenter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** 本机托管实例固定使用的回环地址：强制 http、127.0.0.1、8642、无路径。 */
const val LOCAL_HERMES_BASE = "http://127.0.0.1:8642"

data class RemoteRow(val id: String, val title: String, val body: String = "", val enabled: Boolean = false)
data class HermesState(
    val environments: List<Environment> = emptyList(), val active: Environment? = null,
    val busy: Boolean = false, val connected: Boolean = false, val status: String = "未连接",
    val features: Set<String> = emptySet(), val sessions: List<RemoteRow> = emptyList(),
    val messages: List<RemoteRow> = emptyList(), val sessionId: String = "", val runId: String = "",
    val runStatus: String = "", val output: String = "", val events: List<String> = emptyList(), val lastSeq: Long = -1,
    val pending: Boolean = false, val models: List<RemoteRow> = emptyList(),
    val selectedModel: String = "", val selectedProvider: String = "", val approval: String? = null,
    val skills: SkillState = SkillState(), val jobs: List<RemoteJob> = emptyList(), val jobHistoryId: String? = null,
    val jobHistory: List<JobExecution> = emptyList(), val editingJob: RemoteJob? = null, val error: String? = null,
    val runtimeSessionId: String = "", val replayEpoch: String = "", val draft: String = "",
    val profiles: List<String> = emptyList(), val segmentOffsets: Map<String, Int> = emptyMap(),
    val streamTurn: String = "", val streamGap: Boolean = false,
    val hasOlderMessages: Boolean = false, val hasMoreSessions: Boolean = false,
    val sentPrompt: SentPrompt? = null,
    val prompts: List<RunPrompt> = emptyList(), val unknownRun: UnknownRun? = null,
    val localModels: LocalModels = LocalModels(),
    val modelNotice: String = "",
    val modelError: String? = null,
    val modelBusy: Boolean = false,
    val settingsKind: String = "", val settingsRows: List<SettingRow> = emptyList(),
    val settingsNotice: String = "", val settingsRevision: Long = 0, val connectionCheck: ConnectionCheck? = null,
    val usage: DashboardUsageReport? = null,
    val local: LocalRuntimeStatus = LocalRuntimeStatus()) {
    val schedulerUnavailable: Boolean
        get() = active?.local == true && (local.phase != LocalPhase.Running || local.apiOnly)
}

class HermesViewModel(app: Application) : AndroidViewModel(app) {
    private val store = EnvironmentStore(app)
    private val history = ChatHistoryStore(java.io.File(app.filesDir, "hermes-history"), store::encrypt, store::decrypt)
    private val engine = LocalRuntimeEngine(app)
    private val mutable = MutableStateFlow(HermesState())
    val state = mutable.asStateFlow()
    private val replyTracker = LiveReplyTracker()
    private val completedReplies = MutableSharedFlow<LiveReply>(extraBufferCapacity = 1)
    internal val liveReplies = completedReplies.asSharedFlow()
    @Volatile private var generation = 0
    private var observer: Job? = null
    private var operation: Job? = null
    private var skillWatcher: Job? = null
    private val skillTasks = mutableMapOf<ChatScope, SkillTask>()
    private var checkpoint: Job? = null
    private var streamApi: RemoteConnection? = null
    private var connection: RemoteConnection? = null
    private var pendingBody: JSONObject? = null
    private var pendingKey = ""
    private var admission: JSONObject? = null
    private var retention = 0L
    private fun clearPending() {
        pendingBody = null
        pendingKey = ""
        admission = null
    }
    private var sessionOffset = 0
    private var messageOffset = 0
    private var persistedMessages: List<RemoteRow>? = null
    private val diskLock = Any()
    private var lastWrite = 0L
    private var nextWrite = 0L
    private var checkpointDirty = false
    private var resuming = false
    private val bufferedEvents = ArrayList<Pair<String, JSONObject>>()
    private fun change(block: (HermesState) -> HermesState) {
        val previous = mutable.value
        mutable.update(block)
        replyTracker.update(previous, mutable.value, resuming)?.let { completedReplies.tryEmit(it) }
        if (!resuming) NotificationCenter.chatChanged(getApplication(), previous, mutable.value)
    }
    init {
        viewModelScope.launch {
            GatewayStatusStore.status.collect { status -> status?.let(::applyGatewayStatus) }
        }
        try {
            val environments = store.environments().map(::canonical)
            val active = environments.find { it.id == store.active() }
            mutable.value = HermesState(environments = environments, active = active)
            active?.let { restoreSkillTask(scope(it)) }
            restore(active)
            val installed = engine.isInstalled()
            localStatus {
                it.copy(phase = if (installed) LocalPhase.WaitingModel else LocalPhase.NotInstalled,
                    detail = if (installed) "本机运行时已安装" else "尚未安装本机运行时",
                    runtimeVersion = if (installed) engine.installedVersion() else "")
            }
            loadLocalLog()
            GatewayStatusStore.status.value?.let(::applyGatewayStatus)
            if (active?.local == true && (installed || engine.needsUpgrade())) localStart()
        } catch (_: Exception) { change { it.copy(error = "无法读取安全配置，请重新配置环境") } }
    }
    private fun canonical(environment: Environment): Environment =
        if (environment.local) environment.copy(baseUrl = LOCAL_HERMES_BASE, protocol = ConnectionProtocol.API_SERVER, profile = "default")
        else environment
    private fun localToken(environment: Environment): String? = try {
        store.token(environment.id)
    } catch (_: Throwable) {
        change { it.copy(error = "无法读取本机 Token") }; null
    }
    private fun loadLocalLog() {
        viewModelScope.launch(Dispatchers.IO) {
            val log = runCatching { engine.logTail() }.getOrDefault(emptyList())
            if (log.isNotEmpty()) localStatus { if (it.busy) it else it.copy(log = log) }
        }
    }
    private fun scope(environment: Environment) = ChatScope(environment.id, environment.profile)
    private fun restore(environment: Environment?) {
        clearPending()
        if (environment == null) return
        val saved = store.state(environment.id, environment.profile)
        pendingBody = saved.optJSONObject("pending")
        pendingKey = saved.optString("key")
        admission = saved.optJSONObject("admission")
        val session = saved.optString("session")
        change { it.copy(sessionId = session, runtimeSessionId = saved.optString("runtimeSession"),
            runId = saved.optString("run"), runStatus = saved.optString("status"), pending = pendingBody != null,
            output = saved.optString("output"), lastSeq = saved.optLong("seq", -1), replayEpoch = saved.optString("epoch"),
            draft = saved.optString("draft"), selectedModel = saved.optString("model"), selectedProvider = saved.optString("provider"),
            streamTurn = saved.optString("turn"), streamGap = saved.optBoolean("gap"),
            segmentOffsets = saved.optJSONObject("segments")?.let { offsets -> offsets.keys().asSequence().associateWith { offsets.getInt(it) } } ?: emptyMap(),
            messages = if (session.isBlank()) emptyList() else history.load(scope(environment), session)) }
    }
    // Capture on Main, encrypt and commit in the background. A synchronous switch may
    // overtake a queued checkpoint, so an older snapshot must never overwrite a newer one.
    private fun snapshot(): () -> Unit {
        val s = mutable.value
        val environment = s.active ?: return {}
        val epoch = generation
        val serial = ++nextWrite
        val body = pendingBody
        val key = pendingKey
        val receipt = admission
        return {
            synchronized(diskLock) {
                if (serial <= lastWrite || generation != epoch) return@synchronized
                val json = JSONObject().put("session", s.sessionId).put("runtimeSession", s.runtimeSessionId)
                    .put("run", s.runId).put("status", s.runStatus).put("pending", body).put("key", key).put("admission", receipt)
                    .put("output", s.output).put("seq", s.lastSeq).put("epoch", s.replayEpoch).put("draft", s.draft)
                    .put("model", s.selectedModel).put("provider", s.selectedProvider)
                    .put("turn", s.streamTurn).put("gap", s.streamGap).put("segments", JSONObject(s.segmentOffsets))
                if (s.sessionId.isNotBlank() && s.messages !== persistedMessages) {
                    history.save(scope(environment), s.sessionId, s.messages)
                    persistedMessages = s.messages
                }
                store.state(environment.id, json, environment.profile)
                lastWrite = serial
            }
        }
    }

    private fun persistNow() = snapshot().invoke()

    private suspend fun persist() {
        val epoch = generation
        val commit = snapshot()
        withContext(Dispatchers.IO) { commit() }
        checkCurrent(epoch)
    }

    private fun checkpointSoon() {
        checkpointDirty = true
        if (checkpoint?.isActive == true) return
        checkpoint = viewModelScope.launch {
            do {
                checkpointDirty = false
                delay(300)
                try { persist() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { change { it.copy(error = "无法保存会话恢复状态") } }
            } while (checkpointDirty)
        }
    }
    fun setDraft(text: String) { change { it.copy(draft = text) }; checkpointSoon() }
    fun testModel(row: ModelEndpoint, key: String) = action {
        require(mutable.value.taskSettled) { "请先结束当前任务" }
        require(row.url.isNotBlank()) { "模型推理测试需要自定义服务地址" }
        change { it.copy(modelBusy = true, modelError = null, modelNotice = "") }
        try {
            val result = withContext(Dispatchers.IO) { LocalModels.testInference(row, key) }
            change { it.copy(modelNotice = "推理测试成功 · ${result.model} · ${result.elapsedMs} ms · ${result.reply}") }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            val reason = when (failure) {
                is HermesApiException -> "模型测试失败（HTTP ${failure.statusCode}）。请检查密钥、模型 ID 和服务商权限。"
                is IOException -> "连接模型服务失败，请检查网络、地址和证书。"
                else -> failure.message ?: "模型推理测试失败"
            }
            change { it.copy(modelError = reason) }
        } finally {
            change { it.copy(modelBusy = false) }
        }
    }
    fun checkLocalRuntime() = action {
        require(mutable.value.active?.local == true) { "请先选择本机 Hermes" }
        val report = withContext(Dispatchers.IO) { engine.recheckAfterUpgrade() }
        if (report.startsWith("运行时、自检")) {
            localStatus { it.copy(detail = report) }
        } else {
            localStatus { it.copy(detail = "检查失败：$report") }
        }
    }
    fun clearError() = change { it.copy(error = null) }
    private fun newConnection(): RemoteConnection {
        val env = mutable.value.active ?: error("请先选择运行环境")
        val epoch = generation
        return RemoteConnection(env, store.token(env.id), store.cookies(env.id)) { cookies ->
            if (epoch == generation) store.cookies(env.id, cookies)
        }
    }
    private fun client(): RemoteConnection = connection ?: newConnection().also { connection = it }
    private fun action(block: suspend (RemoteConnection) -> Unit) {
        if (mutable.value.busy) return
        val epoch = generation
        change { it.copy(busy = true, error = null) }
        operation = viewModelScope.launch {
            try { block(client()) }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (epoch == generation) {
                    val message = if (e is org.json.JSONException) "服务端返回的数据格式异常" else e.message ?: "请求失败"
                    change { it.copy(error = message, modelError = if (it.modelBusy && it.modelError == null) message else it.modelError) }
                }
            }
            finally { if (epoch == generation) change { it.copy(busy = false) } }
        }
    }
    private suspend fun request(client: RemoteConnection, method: String, path: String, body: JSONObject? = null, key: String? = null): JSONObject {
        val epoch = generation
        val result = withContext(Dispatchers.IO) { client.request(method, path, body, key) }
        checkCurrent(epoch); return result
    }
    private suspend fun rpc(client: RemoteConnection, method: String, params: JSONObject = JSONObject()): JSONObject {
        val epoch = generation
        val result = withContext(Dispatchers.IO) { client.rpc(method, params) }
        checkCurrent(epoch); return result
    }
    private fun checkCurrent(epoch: Int) { if (epoch != generation) throw CancellationException("Connection changed") }
    fun saveEnvironment(id: String?, name: String, base: String, token: String, local: Boolean,
        protocol: ConnectionProtocol = ConnectionProtocol.API_SERVER) {
        try {
            require(!mutable.value.busy) { "请等待当前操作完成" }
            require(name.isNotBlank()) { "请输入环境名称" }
            if (local) require(store.environments().none { it.local && it.id != id }) { "只能配置一个托管本机实例，请编辑已有环境" }
            val normalized = if (local) LOCAL_HERMES_BASE else HermesApi.normalizedBase(base)
            val old = id?.let { key -> store.environments().find { it.id == key } }
            val selectedProtocol = if (local) ConnectionProtocol.API_SERVER else protocol
            require(old == null || old.baseUrl == normalized && old.protocol == selectedProtocol) {
                "更换服务地址或协议请添加新环境，避免丢失原服务器任务身份"
            }
            val secret = token.ifBlank { if (id != null && old?.baseUrl == normalized && old.protocol == selectedProtocol) store.token(id) else "" }
            require(selectedProtocol == ConnectionProtocol.DASHBOARD || secret.isNotBlank()) { "请输入 API Token" }
            val env = Environment(id ?: UUID.randomUUID().toString(), name.trim(), normalized, local, selectedProtocol,
                if (selectedProtocol == ConnectionProtocol.DASHBOARD) old?.profile ?: "default" else "default")
            if (local) {
                require(secret.length >= 16 && secret.matches(Regex("[A-Za-z0-9._~+/=-]+"))) { "本机 Token 至少 16 位，请仅使用字母、数字或密钥符号" }
                require(!mutable.value.local.busy) { "请等待本机服务完成操作" }
            }
            if (mutable.value.active?.id == id) { persistNow(); detach() }
            store.save(env, secret)
            change { it.copy(environments = store.environments().map(::canonical)) }
            select(env.id)
            if (mutable.value.active?.id != env.id) {
                viewModelScope.launch {
                    kotlinx.coroutines.delay(100)
                    select(env.id)
                }
            }
        } catch (e: Exception) { change { it.copy(error = e.message ?: "保存环境失败") } }
    }
    fun canSubmit(): Boolean = mutable.value.canSwitchChat && "run_submission" in mutable.value.features
    private fun detach() {
        retention = 0
        synchronized(diskLock) { generation++; persistedMessages = null }
        checkpoint?.cancel(); operation?.cancel(); observer?.cancel(); skillWatcher?.cancel()
        streamApi?.close(); streamApi = null; connection?.close(); connection = null
        bufferedEvents.clear(); resuming = false; sessionOffset = 0; messageOffset = 0
    }
    fun select(id: String?) {
        try { persistNow() } catch (_: Exception) { change { it.copy(error = "无法保存当前任务状态，未切换环境") }; return }
        val reconnect = mutable.value.connected
        detach()
        store.activate(id)
        val environments = store.environments().map(::canonical)
        val local = mutable.value.local
        val active = environments.find { it.id == id }
        val task = active?.let { skillTasks[scope(it)] }
        mutable.value = HermesState(environments = environments, active = active, local = local, skills = SkillState(task = task))
        active?.let { restoreSkillTask(scope(it)) }
        try { restore(mutable.value.active) } catch (_: Exception) { change { it.copy(error = "恢复环境失败") } }
        syncLocalRuntime()
        if (mutable.value.active?.local == true && (engine.isInstalled() || engine.needsUpgrade())) localStart()
        else if (reconnect && id != null && mutable.value.active?.local != true) connect()
    }
    fun switchProfile(profile: String) {
        val env = mutable.value.active ?: return
        try {
            require(env.protocol == ConnectionProtocol.DASHBOARD) { "只有 Dashboard 支持服务端 Profile" }
            require(profile.trim() in mutable.value.profiles) { "请选择服务器返回的现有 Profile" }
            persistNow(); detach()
            store.save(env.copy(profile = profile.trim()), store.token(env.id))
            select(env.id)
            if (mutable.value.active?.profile == profile.trim() && !mutable.value.busy) connect()
        } catch (e: Exception) { change { it.copy(error = e.message ?: "切换 Profile 失败") } }
    }
    fun remove(id: String) {
        try {
            val local = mutable.value.environments.any { it.id == id && it.local }
            if (local) require(!mutable.value.local.busy) { "本机服务正在处理操作，请稍后移除" }
            if (mutable.value.active?.id == id) select(null)
            if (mutable.value.active?.id == id) return
            if (local && mutable.value.local.phase == LocalPhase.Running) {
                HermesRuntimeService.stop(getApplication())
                localStatus { it.advance(LocalPhase.Stopping, "移除环境，正在停止本机网关") }
            }
            store.remove(id)
            skillTasks.keys.removeAll { it.environmentId == id }
            synchronized(diskLock) { history.removeEnvironment(id) }
            change { it.copy(environments = store.environments().map(::canonical)) }
        } catch (_: Exception) { change { it.copy(error = "移除环境失败") } }
    }
    fun login(username: String, secret: String) = action { client ->
        val dashboard = client.dashboard ?: error("请选择 Dashboard 环境")
        require(username.isNotBlank() && secret.isNotEmpty()) { "请填写用户名和密码" }
        withContext(Dispatchers.IO) { dashboard.passwordLogin(username.trim(), secret) }
        connectClient(client)
    }
    fun connect() = action { connectClient(it) }
    private suspend fun connectClient(client: RemoteConnection) {
        change { it.copy(connected = false, status = "正在验证服务…") }
        if (client.dashboard != null) {
            val epoch = generation
            withContext(Dispatchers.IO) {
                client.dashboard.connect { type, envelope ->
                    viewModelScope.launch { if (epoch == generation) dashboardEvent(type, envelope) }
                }
            }
            checkCurrent(epoch)
            val profileResult = request(client, "GET", "api/profiles")
            val profileRows = profileResult.optJSONArray("profiles") ?: JSONArray()
            val profiles = rows(profileRows) { row -> RemoteRow(row.optString("name"), row.optString("name")) }
                .map { it.id }.filter { it.isNotBlank() }
            change { it.copy(profiles = profiles.distinct()) }
            require(mutable.value.active?.profile in profiles) { "Dashboard Profile 不存在或当前账号无权访问，请选择已有 Profile" }
            change { it.copy(connected = true, features = setOf("run_submission", "run_stop"),
                status = "Dashboard 已连接 · ${it.active?.profile}") }
            loadSessions(client, false)
            if (mutable.value.sessionId.isNotBlank()) resumeDashboard(client)
        } else {
            val cap = request(client, "GET", "v1/capabilities")
            require(cap.optString("platform") == "hermes-agent") { "此地址不是 Hermes API Server；Dashboard 请使用对应连接类型" }
            retention = SubmissionPolicy.retention(cap)
            val f = cap.optJSONObject("features") ?: JSONObject()
            val ready = request(client, "GET", "health/detailed")
            change { it.copy(connected = true, features = f.keys().asSequence().filter { key -> f.optBoolean(key) }.toSet(),
                status = "已认证 · 就绪状态：${ready.optString("status", "未知")}") }
            if (cap.optJSONObject("endpoints")?.has("sessions") == true) loadSessions(client, false)
            if (mutable.value.sessionId.isNotBlank()) loadMessages(client)
            if (mutable.value.runId.isNotBlank()) { refreshRun(client); if (running()) observe() }
        }
    }
    private suspend fun loadSessions(client: RemoteConnection, more: Boolean) {
        val offset = if (more) sessionOffset + 50 else 0
        val source = if (client.dashboard == null) "&source=api_server" else ""
        val result = request(client, "GET", "api/sessions?limit=50&offset=$offset$source")
        val data = result.optJSONArray("sessions") ?: result.optJSONArray("data") ?: JSONArray()
        val list = rows(data) { row -> RemoteRow(row.optString("id", row.optString("session_id")),
            (row.opt("title") as? String).orEmpty().ifBlank { row.optString("id", row.optString("session_id")) }, row.optString("source")) }
        sessionOffset = offset
        change { it.copy(sessions = if (more) (it.sessions + list).distinctBy { row -> row.id } else list,
            hasMoreSessions = list.size == 50) }
    }
    fun sessions(more: Boolean = false) = action { loadSessions(it, more) }
    private fun clearSession() {
        messageOffset = 0
        change { it.copy(sentPrompt = null, messages = emptyList(), runtimeSessionId = "", runId = "", runStatus = "", output = "", lastSeq = -1,
            replayEpoch = "", approval = null, prompts = emptyList(), unknownRun = null, events = emptyList(), hasOlderMessages = false, segmentOffsets = emptyMap(), streamTurn = "", streamGap = false) }
    }
    private suspend fun createSession(client: RemoteConnection) {
        val epoch = generation
        val result = withContext(Dispatchers.IO) { client.createSession() }
        checkCurrent(epoch)
        val id = listOf("stored_session_id", "session_id", "id")
            .firstNotNullOfOrNull { key -> (result.opt(key) as? String)?.takeIf { it.isNotBlank() } }
        requireNotNull(id) { "服务未返回会话身份" }
        clearSession()
        change { it.copy(sessionId = id, runtimeSessionId = (result.opt("session_id") as? String).orEmpty()) }
        persist()
    }
    fun newSession() = action { client ->
        require(mutable.value.taskSettled) { "请先处理当前任务" }
        persist(); stopObserver(); createSession(client); loadSessions(client, false)
    }
    fun openSession(id: String) = action { client ->
        require(mutable.value.taskSettled) { "请先处理当前任务" }
        persist()
        val cached = withContext(Dispatchers.IO) { history.load(scope(client.environment), id) }
        stopObserver()
        clearSession()
        change { it.copy(sessionId = id, messages = cached) }
        persist()
        if (mutable.value.connected) {
            if (client.dashboard != null) resumeDashboard(client) else loadMessages(client)
        }
    }

    internal suspend fun searchCachedMessages(scope: ChatScope, query: String): CachedSearch =
        withContext(Dispatchers.IO) { history.search(scope, query) }

    private suspend fun loadMessages(client: RemoteConnection, more: Boolean = false) {
        val id = mutable.value.sessionId
        if (id.isBlank()) return
        val offset = if (more) messageOffset else 0
        var result = request(client, "GET", "api/sessions/${HermesApi.segment(id)}/messages?inline_images=false&limit=100&offset=$offset&order=latest")
        // Legacy servers may ignore order/limit. Do not silently hide the rest of their history.
        if (result.optJSONObject("pagination")?.optString("order") != "latest") {
            result = request(client, "GET", "api/sessions/${HermesApi.segment(id)}/messages?inline_images=false")
        }
        if (id != mutable.value.sessionId) throw CancellationException("Session changed")
        val data = result.optJSONArray("messages") ?: result.optJSONArray("data") ?: JSONArray()
        val total = result.optInt("total", -1)
        val paging = result.optJSONObject("pagination")
        val stableOffset = if (paging?.optString("order") == "latest" && total >= 0) (total - offset - data.length()).coerceAtLeast(0) else offset
        val list = Transcript.rows(data, stableOffset)
        messageOffset = offset + data.length()
        change { it.copy(
            sentPrompt = it.sentPrompt?.takeIf { echo ->
                more || list.isEmpty() || list.last().id == echo.previousRowId
            },
            messages = if (more) mergeHistory(list, it.messages) else list,
            hasOlderMessages = paging?.optString("order") == "latest" && (if (total >= 0) messageOffset < total else data.length() == 100)) }
        persist()
    }
    fun olderMessages() = action { client -> loadMessages(client, true) }
    fun running(): Boolean = RunPolicy.active(mutable.value.runStatus)
    fun send(text: String) = action { client ->
        require(mutable.value.connected) { "请先测试连接" }
        require("run_submission" in mutable.value.features) { "此 Hermes 不支持提交任务" }
        require(mutable.value.taskSettled && pendingBody == null) { "当前任务尚未确认，请恢复或停止" }
        require(text.isNotBlank()) { "消息不能为空" }
        if (mutable.value.sessionId.isBlank()) createSession(client)
        val body = JSONObject().put("input", text).put("session_id", mutable.value.sessionId)
        if (mutable.value.selectedModel.isNotBlank()) body.put("model", mutable.value.selectedModel).put("provider", mutable.value.selectedProvider)
        val before = mutable.value
        pendingBody = body; pendingKey = UUID.randomUUID().toString()
        admission = if (client.dashboard == null) SubmissionPolicy.record(retention, client.submissionScope,
            System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime()) else null
        change { it.copy(sentPrompt = SentPrompt(text, it.messages.lastOrNull()?.id),
            pending = true, runId = "", runStatus = "submitting", output = "", prompts = emptyList(), unknownRun = null,
            lastSeq = if (client.dashboard == null) -1 else it.lastSeq,
            draft = "", events = emptyList(), segmentOffsets = emptyMap(), streamTurn = "", streamGap = false) }
        try {
            persist()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            clearPending()
            mutable.value = before
            throw IllegalStateException("无法保存提交记录，消息未发送", failure)
        }
        if (client.dashboard != null) {
            // Gateway prompt.submit has no durable idempotency key: never replay an ambiguous send.
            val params = JSONObject().put("session_id", mutable.value.runtimeSessionId).put("text", text)
            val result = rpc(client, "prompt.submit", params)
            val status = result.optString("status")
            if (status == "streaming" || status == "queued" || status == "steered" || status == "redirected") { clearPending() }
            change { it.copy(runStatus = if (status.isNotBlank()) status else it.runStatus, pending = pendingBody != null) }
            persist()
        } else submit(client)
    }
    private suspend fun submit(client: RemoteConnection, replay: Boolean = false) {
        val body = pendingBody ?: return
        val result = try {
            request(client, "POST", "v1/runs", body, pendingKey)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            // Even a conclusive rejection of a replay says nothing about the original request.
            if (!replay && failure is HermesApiException && SubmissionPolicy.rejected(failure.statusCode)) {
                clearPending()
                change { it.copy(sentPrompt = null, pending = false, runStatus = "", runId = "",
                    draft = it.draft.ifBlank { body.optString("input") }) }
                persist()
                error("服务器拒绝了本次提交（HTTP ${failure.statusCode}），请检查消息或认证后重试")
            }
            change { it.copy(runStatus = "unknown") }
            persist()
            throw failure
        }
        val id = (result.opt("run_id") as? String)?.takeIf { it.isNotBlank() }
        if (id == null) {
            change { it.copy(runStatus = "unknown") }
            persist()
            error("未收到任务编号，请核实服务端记录")
        }
        clearPending()
        change { it.copy(runId = id, runStatus = result.optString("status").ifBlank { "running" }, pending = false) }
        persist()
        if (running()) observe() else refreshRun(client)
    }
    fun retrySubmission() = action { client ->
        require(pendingBody != null) { "没有待确认的提交" }
        require(client.dashboard == null) { "Dashboard 只恢复原会话，不会再次发送" }
        val cap = request(client, "GET", "v1/capabilities")
        require(cap.optString("platform") == "hermes-agent") { "此地址不是 Hermes API Server" }
        require(pendingKey.isNotBlank() && pendingBody?.optString("session_id") == mutable.value.sessionId &&
            SubmissionPolicy.canReplay(admission, SubmissionPolicy.retention(cap), client.submissionScope,
                System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())) {
            "无法确认原任务仍在幂等保护期内，未重发。请核实服务端记录后手动解除锁定。"
        }
        submit(client, replay = true)
    }

    fun checkSubmissionHistory() = action { client ->
        require(client.dashboard == null && pendingBody != null && mutable.value.sessionId.isNotBlank())
        loadMessages(client)
        change { it.copy(status = "已刷新原会话。没有回复也可能仍在执行，请核实后再解除锁定。") }
    }

    fun acknowledgeSubmission() {
        val state = mutable.value
        if (state.busy || !state.pending || state.active?.protocol != ConnectionProtocol.API_SERVER) return
        clearPending()
        change { it.copy(sentPrompt = null, pending = false, runStatus = "", status = "已解除锁定，未重新发送") }
        runCatching { persistNow() }.onFailure { change { it.copy(error = "解除锁定的状态无法保存") } }
    }

    private suspend fun stopObserver() { streamApi?.close(); observer?.cancelAndJoin(); observer = null; streamApi = null }
    fun recover() = action { client ->
        if (client.dashboard != null) {
            if (!client.isDashboardConnected()) connectClient(client) else resumeDashboard(client)
        } else {
            require(mutable.value.runId.isNotBlank()) { "没有可恢复的任务" }
            stopObserver(); refreshRun(client); if (running()) observe()
        }
    }
    private suspend fun refreshRun(client: RemoteConnection) {
        val result = request(client, "GET", "v1/runs/${HermesApi.segment(mutable.value.runId)}")
        change { it.withRunSnapshot(result) }
        persist()
        if (!running()) loadMessages(client)
    }

    fun resolveUnknown(expected: UnknownRun) = action { client ->
        val before = mutable.value
        require(client.dashboard == null && before.canResolveUnknown && before.unknownRun == expected)
        stopObserver()
        val path = "v1/runs/${HermesApi.segment(expected.runId)}"
        val latest = request(client, "GET", path)
        change { it.withRunSnapshot(latest) }
        persist()
        if (!mutable.value.canResolveUnknown || mutable.value.unknownRun != expected) {
            if (running()) observe() else loadMessages(client)
            error("任务状态已变化，未提交确认。请检查最新状态。")
        }
        request(client, "POST", "$path/resolve-unknown", expected.body())
        refreshRun(client)
        if (running()) observe()
    }

    fun answerPrompt(prompt: RunPrompt, value: String) = action { client ->
        val state = mutable.value
        require(client.dashboard == null && state.connected && prompt in state.prompts && running()) {
            "请求已变化，请恢复任务状态"
        }
        val body = prompt.body(value)
        val epoch = generation
        stopObserver()
        try {
            require(prompt in mutable.value.prompts) { "请求已失效，请恢复任务状态" }
            request(client, "POST", "v1/runs/${HermesApi.segment(state.runId)}/${prompt.kind}", body)
            change { it.copy(prompts = it.prompts - prompt) }
            refreshRun(client)
        } finally {
            if (epoch == generation && running()) observe()
        }
    }

    private fun observe() {
        observer?.cancel(); streamApi?.close()
        val epoch = generation
        val runId = mutable.value.runId
        observer = viewModelScope.launch {
            var failures = 0
            while (epoch == generation && running()) {
                val captured = newConnection(); streamApi = captured
                try {
                    val seq = mutable.value.lastSeq
                    withContext(Dispatchers.IO) {
                        captured.stream(runId, seq) { event, payload ->
                            runBlocking(Dispatchers.Main) {
                                if (epoch == generation && mutable.value.runId == runId) {
                                    change { RunPolicy.applyEvent(it, event, payload) }; checkpointSoon()
                                }
                            }
                        }
                    }
                    checkCurrent(epoch); persist(); refreshRun(captured)
                    if (!running()) break
                    failures = 0
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) {
                    checkCurrent(epoch); persist(); failures++
                    // A restarted gateway can still have a durable run but no matching SSE stream.
                    try {
                        refreshRun(captured)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        checkCurrent(epoch)
                    }
                    if (!running()) break
                    change { it.copy(status = "事件连接中断，正在恢复原任务（$failures/5）") }
                    if (failures >= 5) { change { it.copy(error = "无法恢复事件连接。任务可能仍在执行，请恢复原任务，勿重复发送。") }; break }
                } finally { captured.close(); if (streamApi === captured) streamApi = null }
                delay((1000L shl failures.coerceAtMost(4)).coerceAtMost(16_000L))
            }
        }
    }
    private suspend fun resumeDashboard(client: RemoteConnection) {
        if (mutable.value.sessionId.isBlank()) return
        val beforeResume = mutable.value
        resuming = true; bufferedEvents.clear()
        try {
            val snapshot = rpc(client, "session.resume", JSONObject().put("session_id", mutable.value.sessionId)
                .put("source", "tui").put("inline_images", false).put("defer_history", true))
            val previous = mutable.value
            val cursor = rpc(client, "session.events.since", JSONObject().put("session_id", snapshot.getString("session_id"))
                .put("last_seen", previous.lastSeq).apply { if (previous.replayEpoch.isNotBlank()) put("replay_epoch", previous.replayEpoch) })
            val sameEpoch = previous.replayEpoch.isNotBlank() && previous.replayEpoch == cursor.optString("epoch") && !cursor.optBoolean("truncated")
            val inflight = snapshot.optJSONObject("inflight")
            val streaming = snapshot.optBoolean("running") || inflight?.optBoolean("streaming") == true
            if (streaming) { clearPending() }
            change { it.copy(runtimeSessionId = snapshot.getString("session_id"),
                runStatus = if (streaming) "running" else if (it.pending) "unknown" else "completed", approval = null,
                pending = if (streaming) false else it.pending,
                output = if (sameEpoch) it.output else "", lastSeq = if (sameEpoch) it.lastSeq else -1,
                segmentOffsets = if (sameEpoch) it.segmentOffsets else emptyMap()) }
            val events = cursor.optJSONArray("events") ?: JSONArray()
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i)
                val type = event.optString("type")
                if (type == "message.start" || type == "message.complete" || type == "message.done") {
                    clearPending()
                }
                change { DashboardEvents.apply(it, type, event) }
            }
            if (!sameEpoch && (cursor.optBoolean("truncated") || events.length() == 0) && inflight != null) {
                change { it.copy(output = inflight.optString("assistant")) }
            }
            change { it.copy(lastSeq = cursor.optLong("latest_seq", it.lastSeq), replayEpoch = cursor.optString("epoch")) }
            loadMessages(client)
            val open = cursor.optJSONArray("open_requests") ?: snapshot.optJSONArray("open_requests") ?: JSONArray()
            for (i in 0 until open.length()) applyServerRequest(open.getJSONObject(i))
            persist()
            // A replay may contain many old turns. Only notify about the reconciled state.
            NotificationCenter.chatChanged(getApplication(), beforeResume, mutable.value)
        } finally {
            resuming = false
            val buffered = bufferedEvents.toList(); bufferedEvents.clear()
            buffered.forEach { (type, payload) -> dashboardEvent(type, payload) }
        }
    }
    private fun applyServerRequest(frame: JSONObject) {
        if (frame.optString("method") != "approval") return
        val params = frame.optJSONObject("params") ?: return
        val sid = params.optString("session_id")
        if (sid.isNotBlank() && sid != mutable.value.runtimeSessionId && sid != mutable.value.sessionId) return
        change { it.copy(approval = DashboardEvents.approval(frame), runStatus = "waiting_for_approval") }
    }
    private fun dashboardEvent(type: String, envelope: JSONObject) {
        if (resuming && type != "connection.closed") { bufferedEvents.add(type to envelope); return }
        if (type == "connection.closed") {
            change { it.copy(connected = false, status = "Dashboard 连接已断开，正在恢复") }
            if (observer?.isActive != true) {
                val epoch = generation
                observer = viewModelScope.launch {
                    for (attempt in 1..5) {
                        delay((1000L shl (attempt - 1)).coerceAtMost(16_000L))
                        if (epoch != generation) return@launch
                        try { connectClient(client()); return@launch }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) {
                            if (epoch == generation) change { it.copy(status = "Dashboard 恢复失败（$attempt/5）") }
                        }
                    }
                    if (epoch == generation) change { it.copy(error = "Dashboard 连接无法恢复，请重新登录或连接。未重发原消息。") }
                }
            }
            return
        }
        if (type == "server.request") applyServerRequest(envelope)
        else {
            val session = envelope.optString("session_id", envelope.optJSONObject("payload")?.optString("session_id").orEmpty())
            if (session.isBlank() || session == mutable.value.runtimeSessionId || session == mutable.value.sessionId) {
                if (type == "message.start" || type == "message.complete" || type == "message.done") {
                    clearPending()
                }
                change { DashboardEvents.apply(it, type, envelope) }
            }
        }
        checkpointSoon()
        if (type == "message.complete" || type == "message.done") {
            val epoch = generation
            viewModelScope.launch {
                try { if (epoch == generation) loadMessages(client()) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { if (epoch == generation) change { it.copy(error = "回复已收到，但历史同步失败，请刷新会话") } }
            }
        }
    }
    fun confirmDashboardOutcome() {
        if (mutable.value.active?.protocol != ConnectionProtocol.DASHBOARD || mutable.value.runStatus != "unknown") return
        clearPending()
        change { it.copy(sentPrompt = null, pending = false, runStatus = "") }; persistNow()
    }
    fun stop() = action { client ->
        require("run_stop" in mutable.value.features) { "服务不支持停止" }
        if (client.dashboard != null) {
            rpc(client, "session.interrupt", JSONObject().put("session_id", mutable.value.runtimeSessionId))
            resumeDashboard(client)
        } else {
            request(client, "POST", "v1/runs/${HermesApi.segment(mutable.value.runId)}/stop", JSONObject())
            change { it.copy(runStatus = "stopping") }; persist(); refreshRun(client)
        }
    }
    fun approve(choice: String) = action { client ->
        require(choice in setOf("once", "deny"))
        val approval = JSONObject(mutable.value.approval ?: error("没有待审批操作"))
        if (client.dashboard != null) {
            withContext(Dispatchers.IO) { client.dashboard.respond(approval.getString("rpc_id"), JSONObject().put("choice", choice)) }
        } else request(client, "POST", "v1/runs/${HermesApi.segment(mutable.value.runId)}/approval",
            JSONObject().put("choice", choice).put("request_id", approval.getString("request_id")))
        change { it.copy(approval = null, runStatus = "running") }; persist()
        if (client.dashboard == null) refreshRun(client)
    }
    fun discover(kind: String) = action { client ->
        when (kind) {
            "skills" -> loadSkills(client, SkillTab.INSTALLED)
            "jobs" -> loadJobs(client)
            "model" -> {
                val result = request(client, "GET", "api/model/options")
                val list = mutableListOf<RemoteRow>()
                val providers = result.optJSONArray("providers") ?: JSONArray()
                for (i in 0 until providers.length()) {
                    val p = providers.getJSONObject(i)
                    if (p.has("authenticated") && !p.optBoolean("authenticated")) continue
                    val provider = p.getString("slug")
                    val models = p.optJSONArray("models") ?: JSONArray()
                    for (j in 0 until models.length()) {
                        val model = models.getString(j)
                        if (model.isNotBlank()) list.add(RemoteRow(model, model, provider))
                    }
                }
                val provider = result.optString("provider")
                val model = result.optString("model")
                if (model.isNotBlank() && provider.isNotBlank()) list.add(RemoteRow(model, model, provider))
                change { it.copy(models = list.distinctBy { row -> row.body to row.id }) }
            }
        }
    }

    private suspend fun loadSkills(client: RemoteConnection, tab: SkillTab, query: String = "") {
        require(mutable.value.skills.task == null && mutable.value.skills.taskUncertain == null) { "请先核实后台技能任务" }
        val epoch = generation
        change { it.copy(skills = SkillState(tab = tab, query = query)) }
        val result = withContext(Dispatchers.IO) { HermesSkills.load(client, tab, query) }
        checkCurrent(epoch)
        change { it.copy(skills = result) }
    }

    private fun persistSkillTask(taskScope: ChatScope, task: SkillTask?, uncertain: String? = null) {
        if (task == null && uncertain == null) {
            store.skillTask(taskScope.environmentId, taskScope.profile, null)
            return
        }
        val json = JSONObject()
        if (task != null) json.put("name", task.name).put("pid", task.pid).put("label", task.label)
        if (uncertain != null) json.put("uncertain", uncertain)
        store.skillTask(taskScope.environmentId, taskScope.profile, json)
    }

    private fun restoreSkillTask(taskScope: ChatScope) {
        val saved = runCatching { store.skillTask(taskScope.environmentId, taskScope.profile) }.getOrNull() ?: return
        if (saved.length() == 0) return
        val uncertain = saved.optString("uncertain")
        if (uncertain.isNotBlank()) {
            change { it.copy(skills = SkillState(taskUncertain = uncertain)) }
            return
        }
        val task = runCatching {
            SkillTask(saved.getString("name"), saved.getInt("pid"), saved.getString("label"))
        }.getOrNull()
        if (task == null) {
            runCatching { store.skillTask(taskScope.environmentId, taskScope.profile, null) }
            return
        }
        skillTasks[taskScope] = task
        change { it.copy(skills = SkillState(task = task, notice = "恢复了待核实的后台任务")) }
    }

    fun browseSkills(tab: SkillTab, query: String = "") = action { client ->
        require(client.dashboard != null && mutable.value.connected) { "请先连接 Dashboard" }
        loadSkills(client, tab, query)
    }

    fun previewSkill(skill: SkillEntry) = action { client ->
        val current = mutable.value.skills
        require(current.task == null && current.taskUncertain == null && skill in current.entries.orEmpty()) { "请重新刷新技能列表" }
        require(current.tab == SkillTab.INSTALLED || skill.identifier.isNotEmpty()) { "此技能缺少标识" }
        val epoch = generation
        change { it.copy(skills = current.copy(preview = null)) }
        val preview = if (client.dashboard == null) SkillPreview(skill, "") else {
            val dashboard = client.dashboard
            val content = withContext(Dispatchers.IO) { HermesSkills.preview(dashboard, skill) }
            checkCurrent(epoch)
            if (current.tab == SkillTab.INSTALLED || skill.installed) content
            else withContext(Dispatchers.IO) { HermesSkills.scan(dashboard, skill) }.copy(content = content.content)
        }
        checkCurrent(epoch)
        change { it.copy(skills = it.skills.copy(preview = preview)) }
    }

    fun closeSkillPreview() {
        if (!mutable.value.busy) change { it.copy(skills = it.skills.copy(preview = null)) }
    }

    fun submitSkill(expectedScope: ChatScope, command: SkillCommand, skill: SkillEntry?) = action { client ->
        val dashboard = client.dashboard ?: error("请先选择 Dashboard")
        val state = mutable.value
        require(state.connected && scope(client.environment) == expectedScope) { "运行环境已变化，请刷新技能列表" }
        if (command == SkillCommand.ENABLE || command == SkillCommand.DISABLE) {
            val selected = checkNotNull(skill) { "请先选择技能" }
            val epoch = generation
            withContext(Dispatchers.IO) { HermesSkills.submitToggle(dashboard, selected, expectedScope.profile, command) }
            checkCurrent(epoch)
            val refreshed = try {
                withContext(Dispatchers.IO) { HermesSkills.load(client, SkillTab.INSTALLED) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                change { it.copy(skills = SkillState(notice = "${selected.name} 已${command.label}，列表刷新失败，请重新刷新。")) }
                return@action
            }
            change { it.copy(skills = refreshed.copy(notice = "${selected.name} 已${command.label}")) }
            return@action
        }
        val epoch = generation
        val label = command.label + skill?.let { entry -> " ${entry.name}" }.orEmpty()
        val submissionStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        val task = try {
            withContext(Dispatchers.IO) {
                HermesSkills.submit(dashboard, expectedScope.profile, state.skills, command, skill) {
                    persistSkillTask(expectedScope, null, label)
                    submissionStarted.set(true)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: DashboardHttpException) {
            if (!submissionStarted.get()) throw failure
            if (failure.statusCode in 400..499 && failure.statusCode !in setOf(408, 429)) {
                runCatching { persistSkillTask(expectedScope, null) }
                throw failure
            }
            change { it.copy(skills = SkillState(taskUncertain = label)) }
            return@action
        } catch (_: IOException) {
            if (!submissionStarted.get()) throw IOException("无法保存技能任务状态，未提交请求")
            persistSkillTask(expectedScope, null, label)
            change { it.copy(skills = SkillState(taskUncertain = label)) }
            return@action
        } catch (_: org.json.JSONException) {
            if (!submissionStarted.get()) throw IllegalStateException("无法保存技能任务状态，未提交请求")
            persistSkillTask(expectedScope, null, label)
            change { it.copy(skills = SkillState(taskUncertain = label)) }
            return@action
        } catch (_: IllegalStateException) {
            if (!submissionStarted.get()) throw IllegalStateException("无法保存技能任务状态，未提交请求")
            persistSkillTask(expectedScope, null, label)
            change { it.copy(skills = SkillState(taskUncertain = label)) }
            return@action
        }
        checkCurrent(epoch)
        if (task == null) {
            refreshAfterSkillChange(client, "${skill?.name} 已${command.label}")
        } else {
            skillTasks[expectedScope] = task
            try {
                persistSkillTask(expectedScope, task)
            } catch (_: Exception) {
                change { it.copy(skills = SkillState(taskUncertain = task.label)) }
                return@action
            }
            change { it.copy(skills = SkillState(task = task)) }
            watchSkillTask(client, task)
        }
    }

    fun checkSkillTask() = action { client ->
        val state = mutable.value
        val task = state.skills.task ?: return@action
        require(state.connected && client.dashboard != null && !state.skills.polling)
        watchSkillTask(client, task)
    }

    fun refreshVerifiedSkills() = action { client ->
        val skills = mutable.value.skills
        require((skills.task != null || skills.taskUncertain != null) && !skills.polling &&
            client.dashboard != null && mutable.value.connected)
        val epoch = generation
        val result = withContext(Dispatchers.IO) { HermesSkills.load(client, SkillTab.INSTALLED) }
        checkCurrent(epoch)
        skillTasks.remove(scope(client.environment))
        persistSkillTask(scope(client.environment), null)
        change { it.copy(skills = result.copy(notice = result.notice.ifBlank { "已核实状态并刷新技能列表" })) }
    }

    fun clearVerifiedSkillTask() = action { client ->
        val skills = mutable.value.skills
        require(skills.taskUncertain != null && client.dashboard != null && mutable.value.connected)
        val epoch = generation
        val result = withContext(Dispatchers.IO) { HermesSkills.load(client, SkillTab.INSTALLED) }
        checkCurrent(epoch)
        skillTasks.remove(scope(client.environment))
        persistSkillTask(scope(client.environment), null)
        change { it.copy(skills = result.copy(notice = "已核实状态并刷新技能列表")) }
    }

    // Status requests use the captured connection and never block the chat or other settings pages.
    private fun watchSkillTask(client: RemoteConnection, task: SkillTask) {
        val epoch = generation
        val dashboard = checkNotNull(client.dashboard)
        change { it.copy(skills = SkillState(task = task, polling = true)) }
        skillWatcher = viewModelScope.launch {
            try {
                repeat(15) { attempt ->
                    if (attempt > 0) delay(1000)
                    val code = withContext(Dispatchers.IO) { HermesSkills.exitCode(dashboard, task) }
                    checkCurrent(epoch)
                    if (code != null) {
                        skillTasks.remove(scope(client.environment))
                        persistSkillTask(scope(client.environment), null)
                        val notice = if (code == 0) "${task.label}任务已完成" else "${task.label}失败，退出码 $code。请在 Dashboard 查看详情。"
                        refreshAfterSkillChange(client, notice)
                        return@launch
                    }
                }
                change { it.copy(skills = SkillState(task = task, notice = "任务仍在运行，可稍后继续查询。")) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (epoch == generation) change {
                    it.copy(skills = SkillState(task = task, notice = "暂时无法核实任务结果，请继续查询或在 Dashboard 核实。"))
                }
            }
        }
    }

    private suspend fun refreshAfterSkillChange(client: RemoteConnection, notice: String) {
        val epoch = generation
        val result = try {
            withContext(Dispatchers.IO) { HermesSkills.load(client, SkillTab.INSTALLED) }.copy(notice = notice)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            SkillState(notice = "$notice 列表刷新失败，请重新刷新。")
        }
        checkCurrent(epoch)
        change { it.copy(skills = result) }
    }

    fun chooseModel(model: String, provider: String) = action { client ->
        if (client.dashboard != null) request(client, "POST", "api/model/set",
            JSONObject().put("scope", "profile").put("provider", provider).put("model", model))
        change { it.copy(selectedModel = model, selectedProvider = provider) }; persist()
    }
    private suspend fun loadJobs(client: RemoteConnection) {
        val result = request(client, "GET", if (client.dashboard != null) "api/cron/jobs" else "api/jobs?include_disabled=true")
        val jobs = parseRemoteJobs(result, emptyOnMissing = true)
        change { it.copy(jobs = jobs, jobHistoryId = null, jobHistory = emptyList(), editingJob = null) }
    }
    fun jobAction(id: String, operation: String) = action { client ->
        require(!mutable.value.schedulerUnavailable || operation in setOf("pause", "delete")) { "本机调度服务未运行" }
        require(operation in setOf("pause", "resume", "run", "delete"))
        val root = if (client.dashboard != null) "api/cron/jobs" else "api/jobs"
        val verb = if (operation == "run" && client.dashboard != null) "trigger" else operation
        request(client, if (operation == "delete") "DELETE" else "POST", "$root/${HermesApi.segment(id)}" +
            if (operation == "delete") "" else "/$verb", if (operation == "delete") null else JSONObject())
        loadJobs(client)
    }
    fun createJob(name: String, schedule: String, prompt: String) = action { client ->
        require(!mutable.value.schedulerUnavailable) { "本机调度服务未运行" }
        require(name.isNotBlank() && schedule.isNotBlank() && prompt.isNotBlank()) { "请填写名称、时间表达式和任务" }
        request(client, "POST", if (client.dashboard != null) "api/cron/jobs" else "api/jobs",
            JSONObject().put("name", name).put("schedule", schedule).put("prompt", prompt).put("deliver", "local"))
        loadJobs(client)
    }

    fun editJob(draft: RemoteJob?) {
        if (!mutable.value.busy) change { it.copy(editingJob = draft) }
    }

    fun updateJob() = action { client ->
        require(!mutable.value.schedulerUnavailable) { "本机调度服务未运行" }
        val draft = checkNotNull(mutable.value.editingJob) { "请先选择定时任务" }
        val original = mutable.value.jobs.firstOrNull { it.id == draft.id } ?: error("请刷新定时任务列表")
        val updates = draft.changesFrom(original)
        val id = HermesApi.segment(draft.id)
        if (client.dashboard != null) {
            request(client, "PUT", "api/cron/jobs/$id", JSONObject().put("updates", updates))
        } else {
            request(client, "PATCH", "api/jobs/$id", updates)
        }
        change { it.copy(editingJob = null) }
        try {
            loadJobs(client)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            change { it.copy(jobs = emptyList(), jobHistoryId = null, jobHistory = emptyList(),
                error = "定时任务已保存，列表刷新失败，请重新刷新") }
        }
    }

    fun loadJobHistory(id: String) = action { client ->
        val path = if (client.dashboard != null) "api/cron/jobs/${HermesApi.segment(id)}/runs?limit=20"
            else "api/jobs/${HermesApi.segment(id)}"
        val result = try {
            request(client, "GET", path)
        } catch (failure: HermesApiException) {
            if (failure.statusCode != 404 && failure.statusCode != 405) throw failure
            if (client.dashboard == null) {
                change { it.copy(jobHistoryId = id, jobHistory = parseJobExecutions(JSONObject())) }
                return@action
            }
            request(client, "GET", "api/cron/jobs/${HermesApi.segment(id)}")
        } catch (failure: DashboardHttpException) {
            if (failure.statusCode != 404 && failure.statusCode != 405) throw failure
            request(client, "GET", "api/cron/jobs/${HermesApi.segment(id)}")
        }
        change { it.copy(jobHistoryId = id, jobHistory = parseJobExecutions(result)) }
    }

    private fun localStatus(block: (LocalRuntimeStatus) -> LocalRuntimeStatus) =
        change { it.copy(local = block(it.local)) }

    /** 从磁盘已安装状态同步初始阶段；不覆盖进行中的安装阶段。 */
    private fun syncLocalRuntime() {
        val installed = runCatching { engine.isInstalled() }.getOrDefault(false)
        localStatus { current ->
            if (current.busy) current
            else current.copy(
                phase = if (installed) LocalPhase.WaitingModel else LocalPhase.NotInstalled,
                detail = if (installed) "本机运行时已安装" else "尚未安装本机运行时",
                runtimeVersion = if (installed) runCatching { engine.installedVersion() }.getOrDefault("") else "",
            )
        }
        loadLocalLog()
        GatewayStatusStore.status.value?.let(::applyGatewayStatus)
    }

    /** 应用前台服务发布的真实阶段；未知状态绝不映射为 Running。 */
    private fun applyGatewayStatus(status: GatewayStatus) {
        localStatus { current ->
            when (status.phase) {
                LocalPhase.Downloading, LocalPhase.Verifying, LocalPhase.Extracting, LocalPhase.InstallingHermes ->
                    current.advance(status.phase, status.detail).appendLog("${status.phase.label} · ${status.detail}")
                LocalPhase.Starting -> current.copy(runtimeVersion = runCatching { engine.installedVersion() }.getOrDefault(""))
                    .advance(LocalPhase.Starting, status.detail.ifBlank { "启动网关" })
                LocalPhase.Running -> current.copy(apiOnly = engine.apiOnly(), runtimeVersion = engine.installedVersion()).let { running ->
                    val details = listOfNotNull(
                        status.detail.takeIf { it.isNotBlank() && it != "就绪" },
                        engine.runtimeWarning().takeIf { it.isNotBlank() },
                        if (running.apiOnly) "API 兼容模式，仅提供本机 API，不运行定时调度和消息平台" else null,
                    )
                    running.advance(LocalPhase.Running, details.joinToString(" · ").ifBlank { "就绪" })
                }
                LocalPhase.Stopping -> current.advance(LocalPhase.Stopping, status.detail.ifBlank { "正在停止" })
                LocalPhase.WaitingModel ->
                    if (status.running) current
                    else current.advance(LocalPhase.WaitingModel, status.detail.ifBlank { "已停止" })
                LocalPhase.NotInstalled -> current.advance(LocalPhase.NotInstalled, status.detail)
                LocalPhase.Failed -> current.fail(status.error ?: status.detail.ifBlank { "启动失败" })
            }
        }
        if (status.phase == LocalPhase.Failed) loadLocalLog()
        if (mutable.value.active?.local == true && status.phase in setOf(LocalPhase.Failed, LocalPhase.Stopping, LocalPhase.WaitingModel)) {
            detach()
            change { it.copy(connected = false, busy = false, features = emptySet(), status = status.error ?: "本机网关未连接") }
        }
        if (status.phase == LocalPhase.Running &&
            mutable.value.active?.local == true && !mutable.value.connected && !mutable.value.busy) connect()
    }

    /** 安装并启动本机 Hermes：下载/校验/解压/安装 → 前台服务启动。串行，失败 fail-closed。 */
    fun localInstall() {
        if (mutable.value.local.busy) return
        val env = mutable.value.active
        if (env == null || !env.local) { change { it.copy(error = "请先选择本机环境") }; return }
        val token = localToken(env) ?: return
        val phase = if (runCatching { engine.needsUpgrade() }.getOrDefault(false)) LocalPhase.Verifying
            else if (runCatching { engine.isInstalled() }.getOrDefault(false)) LocalPhase.Starting
            else LocalPhase.Verifying
        localStatus { it.advance(phase, when (phase) {
            LocalPhase.Starting -> "检查已安装的 Hermes 运行时"
            else -> "准备本机安装服务"
        }) }
        try {
            HermesRuntimeService.install(getApplication(), token)
        } catch (failure: Exception) {
            localStatus { it.fail("无法启动安装服务：${failure.message}") }
        }
    }

    /** 启动已安装的本机网关（打开小星时自动恢复也走这里）。未安装不启动。 */
    fun localStart() {
        if (mutable.value.local.busy) return
        val env = mutable.value.active ?: return
        if (!env.local) return
        if (!runCatching { engine.isInstalled() || engine.needsUpgrade() }.getOrDefault(false)) {
            localStatus { it.copy(phase = LocalPhase.NotInstalled, detail = "尚未安装本机运行时") }
            return
        }
        val token = localToken(env) ?: return
        if (token.length < 16) {
            change { it.copy(error = "本机 API Token 无效，无法启动网关") }
            localStatus { it.fail("Token 无效") }
            return
        }
        if (mutable.value.local.phase != LocalPhase.Running) {
            localStatus { it.advance(LocalPhase.Starting, "启动网关") }
        }
        HermesRuntimeService.start(getApplication(), token)
    }

    fun localStop() {
        if (mutable.value.active?.local != true) return
        // 不提前报告“已停止”：等待前台服务完成进程退出并发布真实阶段。
        localStatus { it.advance(LocalPhase.Stopping, "正在停止网关") }
        HermesRuntimeService.stop(getApplication())
    }

    /** 重启是一个 Service action：服务串行完成停止（等待退出）后再启动。 */
    fun localRestart() {
        val env = mutable.value.active ?: return
        if (!env.local) return
        if (!runCatching { engine.isInstalled() }.getOrDefault(false)) {
            localStatus { it.copy(phase = LocalPhase.NotInstalled, detail = "尚未安装本机运行时") }
            return
        }
        val token = localToken(env) ?: return
        if (token.length < 16) {
            change { it.copy(error = "本机 API Token 无效，无法重启网关") }
            localStatus { it.fail("Token 无效") }
            return
        }
        localStatus { it.advance(LocalPhase.Stopping, "正在重启网关") }
        HermesRuntimeService.restart(getApplication(), token)
    }

    private suspend fun loadSettings(client: RemoteConnection, kind: String) {
        val data = request(client, "GET", DashboardSettings.paths.getValue(kind))
        val rows = DashboardSettings.rows(kind, data)
        change { it.copy(settingsKind = kind, settingsRows = rows) }
    }

    private fun settingsAction(kind: String, expectedScope: ChatScope, write: (DashboardClient) -> String) = action { client ->
        val state = mutable.value
        val dashboard = client.dashboard ?: error("请先选择 Dashboard")
        require(state.connected && scope(client.environment) == expectedScope && state.settingsKind == kind) {
            "运行环境已变化，请重新刷新"
        }
        val epoch = generation
        change { it.copy(settingsNotice = "") }
        val notice = try {
            withContext(Dispatchers.IO) { write(dashboard) }
        } catch (failure: DashboardHttpException) {
            throw failure
        } catch (_: IOException) {
            error("暂时无法确认提交结果，请先刷新并核实服务端状态。")
        }
        checkCurrent(epoch)
        change { it.copy(settingsRows = emptyList(), settingsKind = "", settingsNotice = notice,
            settingsRevision = it.settingsRevision + 1, connectionCheck = null) }
        try {
            loadSettings(client, kind)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error("$notice 列表刷新失败，请重新刷新。")
        }
    }

    fun dashboardSettings(kind: String) = action { client ->
        require(client.dashboard != null && mutable.value.connected) { "请先连接 Dashboard" }
        change { it.copy(settingsKind = "", settingsRows = emptyList(), settingsNotice = "", connectionCheck = null) }
        loadSettings(client, kind)
    }

    fun dashboardUsage(days: Int, refresh: Boolean = false) = action { client ->
        val env = mutable.value.active ?: error("请先选择运行环境")
        require(client.dashboard != null && env.protocol == ConnectionProtocol.DASHBOARD && mutable.value.connected) {
            "请先连接 Hermes Dashboard"
        }
        val old = mutable.value.usage
        if (!refresh && old?.environmentId == env.id && old.profile == env.profile && old.days == days) return@action
        val epoch = generation
        val report = withContext(Dispatchers.IO) { DashboardUsage.load(client.dashboard, env.id, env.profile, days) }
        checkCurrent(epoch)
        change { it.copy(usage = report) }
    }

    fun testConnection(kind: String, row: SettingRow) = action { client ->
        val state = mutable.value
        val dashboard = client.dashboard ?: error("请先选择 Dashboard")
        require(state.connected && state.settingsKind == kind && row in state.settingsRows) { "请刷新当前列表" }
        change { it.copy(connectionCheck = null, settingsNotice = "") }
        val epoch = generation
        val result = withContext(Dispatchers.IO) { DashboardSettings.test(dashboard, kind, row) }
        checkCurrent(epoch)
        change { it.copy(connectionCheck = result) }
    }

    fun updateSetting(scope: ChatScope, kind: String, row: SettingRow, operation: SettingAction,
                      values: Map<String, String> = emptyMap(), filter: McpToolFilter? = null) =
        settingsAction(kind, scope) { dashboard ->
            require(row in mutable.value.settingsRows) { "记录已变化，请重新刷新" }
            DashboardSettings.update(dashboard, scope.profile, kind, row, values, operation, filter)
        }

    fun addMcpServer(scope: ChatScope, name: String, url: String, token: String) =
        settingsAction("apps", scope) { dashboard ->
            require(mutable.value.settingsRows.none { it.target == name.trim() }) { "该名称已存在" }
            DashboardMcp.create(dashboard, scope.profile, name, url, token)
            "已添加 ${name.trim()}，可测试连接。"
        }

    fun readDashboardModels() = action { client ->
        require(client.dashboard != null && mutable.value.connected) { "请先连接 Dashboard" }
        val models = DashboardModels.parse(request(client, "GET", DashboardModels.PATH))
        change { it.copy(localModels = models, modelNotice = "已读取当前 Profile 的第三方接口") }
    }

    fun refreshLocalModels() {
        if (mutable.value.active?.local != true) return
        val epoch = generation
        viewModelScope.launch {
            val saved = runCatching { withContext(Dispatchers.IO) { engine.models() } }
            if (generation == epoch) saved.onSuccess { models -> change { it.copy(localModels = models) } }
                .onFailure { change { it.copy(error = "无法读取本机 Hermes 配置") } }
        }
    }

    fun saveModel(row: ModelEndpoint, key: String, delete: Boolean = false) = action { client ->
        val state = mutable.value
        val dashboard = client.dashboard
        if (dashboard != null) {
            require(state.connected && state.taskSettled) { "请连接 Dashboard 并结束当前任务" }
            val epoch = generation
            val updated = withContext(Dispatchers.IO) { DashboardModels.save(dashboard, row, key, delete) }
            checkCurrent(epoch)
            change { it.copy(localModels = updated, selectedModel = updated.model, selectedProvider = updated.provider,
                models = emptyList(), modelNotice = "Dashboard 已确认保存，请用新会话验证模型") }
            persist()
            return@action
        }
        val env = state.active ?: error("请选择本机环境")
        require(env.local && !state.local.busy && state.taskSettled) { "请先结束当前任务并等待本机服务就绪" }
        val epoch = generation
        val models = withContext(Dispatchers.IO) { engine.saveModel(store.token(env.id), row, key, delete) }
        checkCurrent(epoch)
        // A previous per-run override must not mask the new Hermes default.
        change { it.copy(localModels = models, selectedModel = "", selectedProvider = "", models = emptyList(),
            modelNotice = if (delete) "已移除提供商及其密钥" else "已写入 Hermes 默认模型 · ${models.model}") }
        persist()
        if (state.local.phase == LocalPhase.Running) localRestart() else localStart()
    }

    fun useDefaultModel() = action {
        change { it.copy(selectedProvider = "", selectedModel = "") }
        persist()
    }

    override fun onCleared() {
        detach()
    }
}
private fun rows(array: JSONArray, convert: (JSONObject) -> RemoteRow): List<RemoteRow> = List(array.length()) { convert(array.getJSONObject(it)) }
