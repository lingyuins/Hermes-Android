package com.xiaoxing.app

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.xiaoxing.app.data.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.*
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import android.app.Activity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.xiaoxing.app.hermes.*

class MainActivity : ComponentActivity() {
    internal var notificationTarget by mutableStateOf<Uri?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveNotification(intent)
        else notificationTarget = savedInstanceState.getString("notificationTarget")?.let(Uri::parse)
        enableEdgeToEdge()
        setContent { XiaoxingApp() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("notificationTarget", notificationTarget?.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveNotification(intent)
    }

    internal fun receiveNotification(intent: Intent) {
        if (intent.action == NotificationCenter.ACTION_OPEN && intent.data?.scheme == "xiaoxing") {
            notificationTarget = intent.data
        }
    }

    internal fun consumeNotification(target: Uri) {
        if (notificationTarget == target) notificationTarget = null
    }
}

@Composable
fun XiaoxingApp(vm: AppViewModel = viewModel()) {
    val mode by vm.theme.collectAsStateWithLifecycle()
    val controller = remember(mode) { ThemeController(when (mode) {
        "light" -> ColorSchemeMode.Light; "dark" -> ColorSchemeMode.Dark; else -> ColorSchemeMode.System
    }) }
    COUITheme(controller = controller) { AppContent(vm) }
}

internal enum class Tab(val label: String) { CHAT("聊天"), TODAY("Today"), MEMORY("记忆") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppContent(vm: AppViewModel) {
    val hermes: HermesViewModel = viewModel()
    val remote by hermes.state.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val readFailed by vm.readFailed.collectAsStateWithLifecycle()
    val hasBackup by vm.hasBackup.collectAsStateWithLifecycle()
    val ready by vm.ready.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    val showHero by vm.hero.collectAsStateWithLifecycle()
    var tabName by rememberSaveable { mutableStateOf(Tab.CHAT.name) }
    val tab = Tab.valueOf(tabName)
    var route by rememberSaveable { mutableStateOf("") }
    var fromHome by rememberSaveable { mutableStateOf(false) }
    fun homeRoute(target: String) {
        fromHome = true
        route = target
    }
    fun navigateBack() {
        if (fromHome || route == "settings") {
            route = ""
            fromHome = false
        } else route = "settings"
    }
    var editing by vm.editing
    val saving by vm.saving
    var detail by vm.detail
    var ideas by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val activity = LocalView.current.context.let { viewContext ->
        generateSequence(viewContext) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<MainActivity>().firstOrNull()
    }
    val target = activity?.notificationTarget
    val inForm = editing != null || detail != null ||
        route in setOf("account", "service", "jobs", "model", "skills", "speech", "usage") || route in DashboardSettings.paths
    var deferredNoticeFor by remember { mutableStateOf<Uri?>(null) }
    LaunchedEffect(target, inForm) {
        if (target != null && inForm && target != deferredNoticeFor) {
            deferredNoticeFor = target
            notice = "请先完成当前操作，退出此页后将打开通知。"
        }
    }
    LaunchedEffect(target, inForm, saving, ready, notes, remote.active?.id, remote.active?.profile,
        remote.busy, remote.connected, remote.sessionId, remote.canSwitchChat, remote.draft, remote.sessions) {
        if (target == null || inForm || saving) return@LaunchedEffect
        if (target.host == "chat" && (remote.busy || route == "service" && remote.active?.id == target.pathSegments.firstOrNull())) {
            return@LaunchedEffect
        }
        val ids = target.pathSegments
        when (target.host) {
            "task" -> {
                if (!ready) return@LaunchedEffect
                val task = notes.find { it.kind == NoteKind.TASK && it.id == ids.singleOrNull() }
                if (task == null) notice = "这项待办已删除。"
                tabName = Tab.TODAY.name
                detail = task
                route = ""
                activity.consumeNotification(target)
            }
            "chat" -> {
                if (ids.size != 3 || remote.active?.id != ids[0] || remote.active?.profile != ids[1]) {
                    if (ids.size != 3) {
                        notice = "这条 Hermes 通知信息无效，请从会话历史中打开对应任务。"
                        activity.consumeNotification(target)
                    } else {
                        notice = "这条通知来自其他运行环境或 Profile，请先切换到原环境。"
                        homeRoute("service")
                    }
                } else {
                    tabName = Tab.CHAT.name
                    route = ""
                    when {
                        remote.sessionId == ids[2] -> {
                            if (!remote.connected && !remote.busy && remote.active?.local == false) hermes.connect()
                            else if (remote.connected && !remote.busy) activity.consumeNotification(target)
                        }
                        remote.canSwitchChat && remote.draft.isBlank() && remote.sessions.any { it.id == ids[2] } ->
                            hermes.openSession(ids[2])
                        else -> {
                            notice = "当前会话已切换，请从历史会话打开原任务。"
                            activity.consumeNotification(target)
                        }
                    }
                }
                detail = null
            }
            "runtime" -> {
                detail = null
                homeRoute("service")
                activity.consumeNotification(target)
            }
            else -> {
                notice = "无法打开此通知，请返回小星后重试。"
                activity.consumeNotification(target)
            }
        }
        ideas = false
    }
    LaunchedEffect(remote.active?.id) {
        if (remote.active != null) NotificationCenter.createChannels(context)
    }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                if (size > 1_048_576) notice = "请选择小于 1 MB 的文本文件"
                else {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val buffer = CharArray(100_001)
                        var count = 0
                        while (count < buffer.size) {
                            val read = reader.read(buffer, count, buffer.size - count)
                            if (read < 0) break
                            count += read
                        }
                        String(buffer, 0, count)
                    }.orEmpty()
                    if (text.length > 100_000) notice = "文本过长，请控制在 10 万字以内"
                    else if (text.isBlank()) notice = "文件没有可导入的文本"
                    else editing = Note(kind = NoteKind.MEMORY, title = "导入的记忆", body = text)
                }
            } catch (e: Exception) { notice = "无法读取文件：${e.localizedMessage}" }
        }
    }
    BackHandler(route.isNotEmpty() || detail != null || editing != null) {
        if (saving && (editing != null || detail != null)) return@BackHandler
        when { editing != null -> editing = null; detail != null -> detail = null
            else -> navigateBack() }
    }
    val colors = COUITheme.colorScheme
    val view = LocalView.current
    SideEffect {
        val window = (view.context as Activity).window
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !colors.isDark
            isAppearanceLightNavigationBars = !colors.isDark
        }
    }
    val title = when {
        editing != null -> if (notes.any { it.id == editing?.id }) "编辑内容" else "添加内容"
        detail != null -> "详情"
        route.isNotEmpty() -> routeTitle(route)
        tab == Tab.CHAT -> "小星"
        else -> tab.label
    }
    val home = route.isEmpty() && editing == null && detail == null
    val speaker = rememberReplySpeaker()
    DisposableEffect(route, home, tab, ideas, remote.active?.id, remote.active?.profile, remote.sessionId) {
        onDispose { speaker.stop() }
    }
    val localChatDraft by vm.localDraft.collectAsStateWithLifecycle()
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun showChat() {
        detail = null
        route = ""
        fromHome = false
        ideas = false
        pages.removeState("ideas")
        tabName = Tab.CHAT.name
    }
    fun prompt(text: String) {
        val draft = if (remote.active == null) localChatDraft else remote.draft
        val next = if (draft.isBlank()) text else "$draft\n$text"
        if (remote.active == null) vm.localDraft.value = next else hermes.setDraft(next)
        showChat()
    }
    fun add(kind: NoteKind) { editing = Note(kind = kind, title = "") }
    fun importText() { picker.launch(arrayOf("text/plain", "text/markdown")) }
    val ime = WindowInsets.isImeVisible
    val compact = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() < 480.dp
    }
    Box(Modifier.fillMaxSize().then(if (home) Modifier.background(skyBrush()) else Modifier.background(pageColor()))) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding().navigationBarsPadding().imePadding()) {
            if (!home) PageHeader(title) {
                if (saving && (editing != null || detail != null)) return@PageHeader
                when {
                    editing != null -> editing = null
                    detail != null -> detail = null
                    else -> navigateBack()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    editing != null -> Editor(editing!!, saving, { editing = it }, vm::saveEditor, { editing = null })
                    detail != null -> NoteDetail(detail!!, saving, { editing = detail; detail = null },
                        { vm.delete(detail!!.id) }, change = { updated ->
                            vm.save(updated) {
                                if (detail?.id == updated.id) detail = updated.takeUnless { it.kind == NoteKind.TASK }
                            }
                        },
                        postpone = vm::postpone, prompt = ::prompt)
                    route == "search" -> pages.SaveableStateProvider("search") {
                        SearchPage(notes, remote, hermes, open = { detail = it }) { id ->
                            if (id != remote.sessionId) hermes.openSession(id)
                            showChat()
                        }
                    }
                    route == "service" -> HermesConnectionPage(hermes, { route = "model" }, { route = "logs" })
                    route == "speech" -> SpeechSettingsPage(speaker)
                    route == "usage" -> UsagePage(hermes) { route = "service" }
                    route == "logs" -> DiagnosticsPanel(hermes) { route = "service" }
                    route == "skills" -> SkillsPage(hermes) { route = "service" }
                    route in setOf("model", "jobs") -> HermesInventoryPage(route, hermes)
                    route in DashboardSettings.paths -> DashboardSettingsPage(route, hermes) { route = "service" }
                    route == "settings" -> SettingsHome(name, remote, vm, { route = it })
                    route.isNotEmpty() -> SettingsPage(route, vm, remote, notes, { route = it }, { notice = it })
                    tab == Tab.CHAT && (remote.active != null || ready || notes.isNotEmpty()) -> pages.SaveableStateProvider(tab.name) {
                        val small = compact || ime
                        ChatPage(remote, hermes, name, notes, small, read = { speaker.read(it) },
                            reply = ::prompt, capture = vm::captureMessage,
                            openNote = { detail = it }, environment = { homeRoute("service") })
                        ChatHeader(remote, hermes, small, settings = { route = "settings" },
                            search = { pages.removeState("search"); homeRoute("search") },
                            environment = { homeRoute("service") })
                    }
                    readFailed -> Column(Modifier.padding(24.dp)) {
                        Text("无法读取笔记，已暂停写入以保护原始数据。")
                        TextButton(text = "重新读取", onClick = { vm.reload() })
                        if (hasBackup) {
                            Text("恢复会保留损坏文件。备份可能缺少最近一次修改。")
                            TextButton(text = "恢复上一份备份", onClick = { vm.reload(recover = true) })
                        }
                    }
                    !ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("正在打开你的笔记…") }
                    else -> pages.SaveableStateProvider(tab.name) {
                        if (tab == Tab.TODAY) TodayPage(notes, add = { editing = Note(kind = NoteKind.TASK, title = "", dueDate = it) },
                            toggle = { vm.save(it.copy(done = !it.done, updated = now())) },
                            open = { detail = it }, route = ::homeRoute, ask = ::prompt,
                            reschedule = vm::postpone)
                        else MemoryPage(notes, showHero, vm::hideHero, add = { add(NoteKind.MEMORY) },
                            importText = ::importText, apps = { homeRoute("apps") },
                            chat = { tabName = Tab.CHAT.name }, open = { detail = it })
                    }
                }
                if (home && tab != Tab.CHAT && !ime) {
                    HomeDock(tab, { tabName = it.name }, { ideas = true }, Modifier.align(Alignment.BottomCenter))
                }
            }
            if (home && tab == Tab.CHAT && (remote.active != null || ready || notes.isNotEmpty())) {
                ChatComposer(remote, hermes, speaker, !ideas, ready && !saving, localChatDraft, { vm.localDraft.value = it },
                    save = vm::saveLocalMessage, importText = ::importText, model = { homeRoute("model") })
                if (!ime) HomeDock(tab, { tabName = it.name }, { ideas = true })
            }
        }
        if (ideas && home) pages.SaveableStateProvider("ideas") {
            InspirationSheet(notes, ready, dismiss = {
                ideas = false
                pages.removeState("ideas")
            }, choose = ::prompt, add = { add(NoteKind.IDEA) }, open = { detail = it })
        }
        if (notice != null || error != null) WindowNotice(notice ?: error.orEmpty()) { notice = null; vm.error.value = null }
        if (remote.error != null) WindowNotice(remote.error.orEmpty(), hermes::clearError)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) }
}
@Composable
private fun Caption(text: String) { Text(text, fontSize = 13.sp, color = COUITheme.colorScheme.labelSecondary) }
@Composable
private fun EmptyCopy(title: String, description: String) {
    Spacer(Modifier.height(12.dp)); Text(title, fontSize = 18.sp, fontWeight = FontWeight.Medium); Caption(description); Spacer(Modifier.height(8.dp))
}
@Composable
private fun DiagnosticsPanel(vm: HermesViewModel, openRuntime: () -> Unit) {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val scope = rememberCoroutineScope()
    val state by vm.state.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    val text by produceState("正在读取诊断日志…", context, refresh) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { buildDiagnostics(context) }
    }
    Panel {
        Text("诊断日志", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Caption("诊断日志已限制大小并脱敏。分享前请检查内容，避免包含私人信息。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(text = "刷新日志", onClick = { refresh++ })
            TextButton(text = "运行环境", onClick = openRuntime)
            TextButton(text = "运行自检", enabled = state.active?.local == true &&
                state.local.phase == com.xiaoxing.app.hermes.runtime.LocalPhase.Running &&
                !state.local.busy && !state.busy, onClick = vm::checkLocalRuntime)
        }
        state.active?.takeIf { it.local }?.let {
            Caption("自检状态 · ${state.local.detail.ifBlank { state.local.summary }}")
        }
        state.error?.let { Text(it, color = COUITheme.colorScheme.error) }
        SelectionContainer {
            Text(text, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
        TextButton(text = "复制全部", onClick = {
            scope.launch { clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("小星诊断", text))) }
        }, modifier = Modifier.fillMaxWidth())
    }
}

/** 汇总设备、运行时状态、运行时日志与近期 logcat；全部经脱敏。 */
private fun buildDiagnostics(context: android.content.Context): String = buildString {
    val engine = com.xiaoxing.app.hermes.runtime.LocalRuntimeEngine(context)
    appendLine("== 设备 ==")
    appendLine("版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · targetSdk 28")
    appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MODEL}")
    appendLine("ABI ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
    appendLine("运行时版本 ${engine.installedVersion().ifBlank { "未安装" }}")
    appendLine()
    appendLine("== 本机运行时日志 ==")
    val runtimeLog = engine.logTail(200)
    if (runtimeLog.isEmpty()) appendLine("（无）") else runtimeLog.forEach { appendLine(it) }
    appendLine()
    appendLine("== 应用日志（近期） ==")
    appendLine(logcatTail())
}

/** 读本进程近期 logcat；失败返回原因。已脱敏。 */
private fun logcatTail(lines: Int = 300): String = try {
    val process = ProcessBuilder("logcat", "-d", "-t", lines.toString(), "--pid=${android.os.Process.myPid()}")
        .redirectErrorStream(true).start()
    val text = process.inputStream.use { com.xiaoxing.app.hermes.runtime.DiagnosticLog.readTail(it) }
    if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
        process.destroyForcibly()
        "读取超时"
    } else com.xiaoxing.app.hermes.runtime.LocalRuntimeStatus.redact(text).ifBlank { "（无）" }
} catch (e: Exception) {
    "无法读取本机应用日志"
}
@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if (field.text != value) field = field.copy(text = value)
    TextField(value = field, onValueChange = { field = it; change(it.text) }, label = label, modifier = modifier.fillMaxWidth())
}
private val NoteKind.searchLabel: String
    get() = when (this) {
        NoteKind.MEMORY -> "记忆"
        NoteKind.IDEA -> "灵感"
        NoteKind.TASK -> "待办"
        NoteKind.MESSAGE -> "聊天"
    }

@Composable
private fun NoteCard(note: Note, term: String, action: () -> Unit) {
    val kind = note.kind.searchLabel
    Panel {
        Caption(if (note.pinned) "$kind · 已置顶" else kind)
        Text(searchPreview(note.title, note.title.indexOf(term, ignoreCase = true)),
            fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 3)
        Caption("更新于 ${note.updated}")
        if (note.tags.isNotEmpty()) Caption(note.tags.joinToString(" · "))
        if (note.body.isNotEmpty()) {
            Text(searchPreview(note.body, note.body.indexOf(term, ignoreCase = true)), maxLines = 4, lineHeight = 27.sp)
        }
        TextButton(text = "展开全文", onClick = action)
    }
}
@Composable
private fun Editor(note: Note, saving: Boolean, change: (Note) -> Unit, save: () -> Unit, cancel: () -> Unit) {
    var tagInput by rememberSaveable(note.id) { mutableStateOf(note.tags.joinToString(", ")) }
    val bodyLabel = when (note.kind) {
        NoteKind.TASK -> "时间、备注与准备事项"
        NoteKind.IDEA -> "提示词，可用 {{主题}} 填写变量"
        else -> "写下更多细节…"
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Panel {
            Field(note.title, { if (!saving) change(note.copy(title = it)) }, "标题（必填）")
            Field(note.body, { if (!saving) change(note.copy(body = it)) }, bodyLabel)
            if (note.kind == NoteKind.MEMORY || note.kind == NoteKind.IDEA) {
                Field(tagInput, { value ->
                    if (!saving) {
                        tagInput = value
                        change(note.copy(tags = parseTags(value)))
                    }
                }, "标签，用逗号分隔")
                TextButton(text = if (note.pinned) "取消置顶" else "置顶", enabled = !saving,
                    onClick = { change(note.copy(pinned = !note.pinned)) })
            }
            if (note.kind == NoteKind.TASK) {
                val context = LocalContext.current
                TextButton(text = "安排日期 · ${note.dueDate.ifBlank { "选择日期" }}", enabled = !saving, onClick = {
                    val d = runCatching { java.time.LocalDate.parse(note.dueDate) }.getOrDefault(java.time.LocalDate.now())
                    android.app.DatePickerDialog(context, { _, y, m, day ->
                        change(note.copy(dueDate = java.time.LocalDate.of(y, m + 1, day).toString()))
                    }, d.year, d.monthValue - 1, d.dayOfMonth).show()
                })
                val selectedTime = runCatching { java.time.LocalTime.parse(note.dueTime) }.getOrDefault(java.time.LocalTime.NOON)
                TextButton(text = if (note.dueTime.isBlank()) "设置提醒时间" else "提醒时间 · ${note.dueTime}", enabled = !saving, onClick = {
                    android.app.TimePickerDialog(context, { _, hour, minute ->
                        change(note.copy(dueDate = note.dueDate.ifBlank { java.time.LocalDate.now().toString() },
                            dueTime = java.time.LocalTime.of(hour, minute).toString()))
                    }, selectedTime.hour, selectedTime.minute, true).show()
                })
                if (note.dueTime.isNotBlank()) {
                    TextButton(text = "取消提醒时间", enabled = !saving, onClick = { change(note.copy(dueTime = "")) })
                    if (!note.done) NotificationSettings(remindersOnly = true)
                }
                Caption("提醒按本机时区触发。Android 可能因省电策略延后通知。")
            }
            Caption("保存在此设备，不会自动上传。")
        } }
        item { TextButton(text = if (saving) "保存中…" else "保存", enabled = !saving && note.title.isNotBlank(),
            onClick = save, modifier = Modifier.fillMaxWidth()) }
        item { TextButton(text = "取消", enabled = !saving, onClick = cancel, modifier = Modifier.fillMaxWidth()) }
    }
}
@Composable
private fun NoteDetail(note: Note, saving: Boolean, edit: () -> Unit, delete: () -> Unit,
                       change: (Note) -> Unit, postpone: (Note) -> Unit, prompt: (String) -> Unit) {
    var confirm by remember(note.id) { mutableStateOf(false) }
    val content = note.body.ifBlank { note.title }
    val fields = remember(note.kind, content) {
        if (note.kind == NoteKind.IDEA) promptFields(content) else emptyList()
    }
    var values by rememberSaveable(note.id) { mutableStateOf(emptyMap<String, String>()) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Panel { Text(note.title, fontSize = 26.sp, fontWeight = FontWeight.Bold); Caption(note.updated)
            if (note.pinned) Caption("已置顶")
            if (note.tags.isNotEmpty()) Caption("标签 · ${note.tags.joinToString(" · ")}")
            if (note.dueDate.isNotBlank()) Caption("安排日期 · ${note.dueDate}${note.dueTime.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}")
            SelectionContainer { Text(content, lineHeight = 28.sp) } } }
        if (note.kind == NoteKind.MEMORY || note.kind == NoteKind.IDEA) {
            items(fields, key = { it }) { field ->
                Field(values[field].orEmpty(), { values = values + (field to it) }, field)
            }
            item {
                TextButton(text = "加入聊天草稿", enabled = !saving && fields.all { !values[it].isNullOrBlank() },
                    onClick = { prompt(if (fields.isEmpty()) content else fillPrompt(content, values)) },
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                TextButton(text = if (note.pinned) "取消置顶" else "置顶", enabled = !saving,
                    onClick = { change(note.copy(pinned = !note.pinned, updated = now())) })
            }
        }
        if (note.kind == NoteKind.TASK) item { Panel {
            TextButton(text = if (note.done) "标记待完成" else "标记完成", enabled = !saving,
                onClick = { change(note.copy(done = !note.done, updated = now())) })
            if (!note.done) {
                TextButton(text = "延期至 ${note.postponedDate(java.time.LocalDateTime.now())}", enabled = !saving,
                    onClick = { postpone(note) })
                if (note.dueTime.isNotBlank()) TextButton(text = "取消提醒", enabled = !saving,
                    onClick = { change(note.copy(dueTime = "", updated = now())) })
            }
        } }
        item { TextButton(text = "编辑", enabled = !saving, onClick = edit, modifier = Modifier.fillMaxWidth()) }
        item { TextButton(text = "删除", onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) }
        if(confirm) item { Panel { Text("确定删除这条内容？此操作无法撤销。"); TextButton(text = "确认删除", enabled = !saving, onClick = delete); TextButton(text = "保留内容", enabled = !saving, onClick = { confirm = false }) } }
    }
}
@Composable
private fun SearchPage(notes: List<Note>, state: HermesState, vm: HermesViewModel,
                       open: (Note) -> Unit, openSession: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<NoteKind?>(null) }
    val term = query.trim()
    val results = remember(notes, term, category) {
        searchNotes(notes, term).filter { category == null || it.kind == category }
    }
    val includeChat = category == null || category == NoteKind.MESSAGE
    val sessions = remember(state.sessions, state.connected, term, includeChat) {
        if (includeChat && state.connected && term.isNotEmpty()) state.sessions.matchingSessions(term) else emptyList()
    }
    val searchScope = state.active?.takeIf { includeChat }?.let { ChatScope(it.id, it.profile) }
    var cached by remember(term, searchScope) { mutableStateOf<CachedSearch?>(null) }
    LaunchedEffect(term, searchScope) {
        if (term.isEmpty() || searchScope == null) return@LaunchedEffect
        delay(250)
        cached = vm.searchCachedMessages(searchScope, term)
    }
    val search = cached
    val canSwitch = !state.busy && state.taskSettled
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Field(query, { query = it }, "搜索聊天、安排、记忆、标签和灵感") }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(category == null, { category = null }, label = { Text("全部") }) }
                items(listOf(NoteKind.MESSAGE, NoteKind.TASK, NoteKind.MEMORY, NoteKind.IDEA)) { kind ->
                    FilterChip(category == kind, { category = kind }, label = { Text(kind.searchLabel) })
                }
            }
        }
        item {
            val count = results.size + sessions.size + search?.matches.orEmpty().size
            Caption(when {
                term.isEmpty() -> "输入关键词，搜索本机内容"
                searchScope != null && search == null -> "正在搜索本机内容…"
                search?.truncated == true -> "显示 $count 条内容，其中缓存消息仅显示前 ${search.matches.size} 条"
                else -> "找到 $count 条内容"
            })
        }
        items(results, key = { "note:${it.id}" }) { NoteCard(it, term) { open(it) } }
        if (sessions.isNotEmpty()) item { Caption("已加载的会话") }
        items(sessions, key = { "session:${it.id}" }) { session ->
            Panel {
                Text(session.title, fontWeight = FontWeight.Medium)
                if (session.title != session.id) Caption(session.id)
                TextButton(text = "打开会话", enabled = session.id == state.sessionId || canSwitch,
                    onClick = { openSession(session.id) })
            }
        }
        if (term.isNotEmpty() && search != null) {
            item { Caption("已缓存的会话消息") }
            if (search.incomplete) item { Caption("部分聊天缓存无法读取，搜索结果可能不完整。") }
            else if (search.matches.isEmpty()) {
                item { Caption("没有匹配的已缓存消息") }
            }
            items(search.matches, key = { "chat:${it.sessionId.length}:${it.sessionId}:${it.messageId}" }) { result ->
                Panel {
                    val title = state.sessions.find { it.id == result.sessionId }?.title ?: result.sessionId
                    Text("会话 · $title", fontSize = 15.sp,
                        fontWeight = FontWeight.Medium)
                    Text(result.preview, maxLines = 5)
                    TextButton(text = if (state.connected) "打开会话" else "查看缓存会话",
                        enabled = result.sessionId == state.sessionId || canSwitch,
                        onClick = { openSession(result.sessionId) })
                }
            }
        }
    }
}

@Composable
private fun WindowNotice(message: String, dismiss: () -> Unit) {
    OverlayDialog(show = true, title = "小星", summary = message, onDismissRequest = dismiss) {
        TextButton(text = "知道了", onClick = dismiss, modifier = Modifier.fillMaxWidth().padding(16.dp))
    }
}

private fun routeTitle(route: String): String = when(route) {
    "settings" -> "设置"; "account" -> "个人资料"; "subscription" -> "订阅"; "model" -> "模型"
    "memoryService" -> "长期记忆服务"; "usage" -> "用量"; "apps" -> "MCP 服务"; "devices" -> "平台用户授权"; "skills" -> "技能"
    "tools" -> "聊天平台"; "appearance" -> "外观"; "background" -> "后台优化"
    "shares" -> "分享链接管理"; "about" -> "关于小星"; "support" -> "联系支持"
    "search" -> "搜索"; "service" -> "运行环境"; "jobs" -> "Hermes 定时任务"; "logs" -> "诊断日志"
    "speech" -> "语音与朗读"; "notifications" -> "消息通知"; else -> "设置"
}

@Composable
private fun NotificationSettings(remindersOnly: Boolean = false) {
    val context = LocalContext.current
    val channel = if (remindersOnly) NotificationCenter.CHANNEL_REMINDERS else null
    var enabled by remember(channel) { mutableStateOf(NotificationCenter.canPost(context, channel)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        NotificationCenter.createChannels(context)
        enabled = NotificationCenter.canPost(context, channel)
    }
    if (remindersOnly && enabled) return
    Text(when {
        remindersOnly -> "待办通知已关闭。开启后才能收到提醒。"
        enabled -> "通知已开启。可在系统设置中分别调整待办、Hermes 任务和本机服务异常通知。"
        else -> "通知已关闭。开启后才能收到待办提醒和 Hermes 状态通知。"
    }, lineHeight = 25.sp)
    TextButton(text = "打开系统通知设置", onClick = {
        val settings = if (channel != null && NotificationCenter.canPost(context)) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
        } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        context.startActivity(settings.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    })
}

@Composable
private fun SettingsPage(route: String, vm: AppViewModel, remote: HermesState, notes: List<Note>, open: (String) -> Unit, notice: (String) -> Unit) {
    val context = LocalContext.current
    val name by vm.name.collectAsStateWithLifecycle()
    val mode by vm.theme.collectAsStateWithLifecycle()
    var newName by rememberSaveable { mutableStateOf(name) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when(route) {
            "account" -> {
                item { Panel { Field(newName, { newName = it }, "你的称呼"); Caption("仅修改此设备的称呼，不代表云端登录。") } }
                item { TextButton(text = "保存称呼", enabled = newName.isNotBlank(), onClick = { vm.setName(newName.trim()); notice("称呼已保存") }, modifier = Modifier.fillMaxWidth()) }
                item { Panel { EmptyCopy("尚未登录", "账号、邀请和退出登录需要 Hermes 账号服务。当前没有远程登录状态，不展示虚构手机号或会员信息。"); TextButton(text = "查看服务接入", onClick = { open("service") }) } }
            }
            "appearance" -> item { Card { CardListGroup {
                listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (value, label) -> item { SwitchPreference(title = label, checked = mode == value, onCheckedChange = { vm.setTheme(value) }) } }
            } } }
            "subscription" -> item { Panel { EmptyCopy("没有账号计费接口", "Hermes 服务连接不代表订阅或额度服务。当前不提供虚构用量或重置操作。"); TextButton(text = "运行环境", onClick = { open("service") }) } }
            "notifications" -> item { Panel { NotificationSettings() } }
            "background" -> item { Panel {
                Text("本机网关 · ${remote.local.summary}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (remote.local.detail.isNotBlank()) Text(remote.local.detail)
                if (remote.active?.local == false) Text("当前使用远端环境，连接状态与本机网关相互独立。")
                Text("本机网关通过前台服务运行。系统省电策略可能中断服务，熄屏时无法保证持续运行。", lineHeight = 27.sp)
                TextButton(text = "查看运行环境", onClick = { open("service") })
                TextButton(text = "打开应用系统设置", onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")))
                })
            } }
            "shares" -> item { Panel { EmptyCopy("还没有分享链接", "本机笔记未上传，也未生成公开链接。接入分享服务后才能创建、查看和撤销链接。") } }
            "about" -> item { Panel { Text("✦ 小星", fontSize = 32.sp, fontWeight = FontWeight.Bold); Text("Hermes Android", fontSize = 18.sp); Caption("版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"); Text("一个安静、亲切的生活搭子。\n聊天、安排、记忆和灵感，都有自己的位置。", lineHeight = 28.sp); Caption("界面使用 COUI 2.1.0（Apache-2.0）\n本机已保存 ${notes.size} 条内容。\n可在运行环境中管理 Hermes 连接。") } }
            "support" -> item { Panel { EmptyCopy("反馈与支持", "项目尚未配置公开支持渠道。报告问题时，请附上版本号、复现步骤、预期结果和实际结果，不要附带密钥或私人笔记。"); TextButton(text = "分享诊断信息", onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "小星 ${BuildConfig.VERSION_NAME}\nAndroid ${android.os.Build.VERSION.RELEASE}\n问题描述：\n复现步骤：\n预期结果：\n实际结果："), "分享诊断信息")) }) } }
        }
    }
}
