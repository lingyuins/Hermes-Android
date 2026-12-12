package com.xiaoxing.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoxing.app.data.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import android.app.Activity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.xiaoxing.app.hermes.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { XiaoxingApp() }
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

private enum class Tab(val label: String, val symbol: String) {
    CHAT("聊天", "☏"), TODAY("Today", "▣"), MEMORY("记忆", "✧"), IDEA("灵感", "✦")
}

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
    var editing by remember { mutableStateOf<Note?>(null) }
    var detail by remember { mutableStateOf<Note?>(null) }
    var input by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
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
        when { editing != null -> editing = null; detail != null -> detail = null
            route == "settings" -> route = ""; else -> route = "settings" }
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
    Scaffold(
        topBar = {
            TopAppBar(title = title, subtitle = if (route.isEmpty() && editing == null && detail == null && tab == Tab.CHAT) "你的生活搭子，随时都在" else "",
                navigationIcon = {
                    if (route.isNotEmpty() || editing != null || detail != null) IconButton(onClick = {
                        when { editing != null -> editing = null; detail != null -> detail = null
                            route == "settings" -> route = ""; else -> route = "settings" }
                    }) { Text("‹", fontSize = 32.sp) }
                    else IconButton(onClick = { route = "settings" }) { Text("⚙", fontSize = 24.sp) }
                }, actions = {
                    if (route.isEmpty() && detail == null && editing == null) {
                        IconButton(onClick = { route = "search" }) { Text("⌕", fontSize = 28.sp) }
                        if (ready && tab != Tab.CHAT) IconButton(onClick = {
                            editing = Note(kind = when(tab) { Tab.TODAY -> NoteKind.TASK; Tab.MEMORY -> NoteKind.MEMORY; else -> NoteKind.IDEA }, title = "")
                        }) { Text("+", fontSize = 28.sp) }
                    }
                }, showDivider = false)
        },
        bottomBar = {
            if (route.isEmpty() && editing == null && detail == null) Column(Modifier.imePadding()) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (ready) IconButton(onClick = { picker.launch(arrayOf("text/plain", "text/markdown")) }) { Text("+", fontSize = 26.sp) }
                    Field(if (tab == Tab.CHAT && remote.active != null) remote.draft else input,
                        { if (tab == Tab.CHAT && remote.active != null) hermes.setDraft(it) else input = it }, when(tab) {
                        Tab.CHAT -> "和小星说点什么…"; Tab.TODAY -> "添加今天的安排…"
                        Tab.MEMORY -> "记住一件小事…"; Tab.IDEA -> "想到什么，随手记…"
                    }, Modifier.weight(1f))
                    IconButton(onClick = {
                        val text = if (tab == Tab.CHAT && remote.active != null) remote.draft else input
                        if (text.isNotBlank() && (if (tab == Tab.CHAT && remote.active != null) hermes.canSubmit() else ready)) {
                            if(tab == Tab.CHAT && remote.active != null) hermes.send(text.trim())
                            else {
                                val kind = when(tab) { Tab.CHAT -> NoteKind.MESSAGE; Tab.TODAY -> NoteKind.TASK; Tab.MEMORY -> NoteKind.MEMORY; Tab.IDEA -> NoteKind.IDEA }
                                vm.save(Note(kind = kind, title = input.trim()))
                                if(kind == NoteKind.MESSAGE) notice = "当前使用本地笔记模式，消息未发送给 AI。"
                            }
                            input = ""
                        }
                    }) { Text("↑", color = colors.primary, fontSize = 26.sp) }
                }
                FloatingNavigationBar {
                    Tab.entries.forEach { target ->
                        FloatingNavigationBarItem(selected = tab == target, onClick = { tabName = target.name },
                            icon = when(target) { Tab.CHAT -> Icons.Outlined.ChatBubbleOutline; Tab.TODAY -> Icons.Outlined.CalendarToday; Tab.MEMORY -> Icons.Outlined.AutoAwesome; Tab.IDEA -> Icons.Outlined.Lightbulb },
                            label = target.label)
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                editing != null -> Editor(editing!!, { vm.save(it); editing = null }, { editing = null })
                detail != null -> NoteDetail(detail!!, { editing = detail; detail = null }, { vm.delete(detail!!.id); detail = null })
                route == "search" -> SearchPage(notes, { detail = it })
                route == "service" -> HermesConnectionPage(hermes)
                route in setOf("model", "skills", "jobs") -> HermesInventoryPage(route, hermes)
                route.isEmpty() && tab == Tab.CHAT && remote.active != null -> HermesChatPage(hermes)
                route.isNotEmpty() -> SettingsPage(route, vm, notes, { route = it }, { notice = it })
                readFailed -> Column(Modifier.padding(24.dp)) {
                    Text("无法读取笔记，已暂停写入以保护原始数据。")
                    TextButton(text = "重新读取", onClick = { vm.reload() })
                    if (hasBackup) {
                        Text("恢复会保留损坏文件。备份可能缺少最近一次修改。")
                        TextButton(text = "恢复上一份备份", onClick = { vm.reload(recover = true) })
                    }
                }
                !ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("正在打开你的笔记…") }
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when(tab) {
                        Tab.CHAT -> {
                            item { Panel { Text("$name，你好。\n从现在起我就叫小星了。", fontSize = 21.sp, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(10.dp)); Text("想安排事情、记下灵感，或者只是想说说话，随时来找我。", lineHeight = 27.sp) } }
                            item { Panel {
                                Text("从一件小事开始", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                                Entry("📅", "每天的安排，帮你理清楚", "先做什么，提前准备什么，一眼就清楚。") { tabName = Tab.TODAY.name }
                                Entry("📡", "不错过你关心的重要资讯", "配置 Hermes 后接收你的早报与提醒。") { route = "service" }
                                Entry("📝", "随手说，我帮你记下来", "琐事和灵感，随时找得到。") { tabName = Tab.IDEA.name }
                                Entry("✧", "看看小星记得什么", "把值得记住的小事，好好收起来。") { tabName = Tab.MEMORY.name }
                            } }
                            items(notes.filter { it.kind == NoteKind.MESSAGE }, key = { it.id }) { note -> Panel { Text(note.title); Caption("${note.updated} · 仅本机保存"); TextButton(text = "查看消息", onClick = { detail = note }) } }
                            item { Caption("内容由 AI 生成时请注意核实 · 当前未连接 AI") }
                        }
                        Tab.TODAY -> {
                            item { Text(LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)), fontSize = 26.sp, fontWeight = FontWeight.Bold); Caption("慢慢来，$name。今天也可以很从容。") }
                            item { Panel {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("📅 今日安排", fontWeight = FontWeight.SemiBold); Caption("${notes.count { it.kind == NoteKind.TASK && !it.done }} 件待办") }
                                if (notes.none { it.kind == NoteKind.TASK }) EmptyCopy("今天还没有安排", "点右上角 +，或者在下方输入一件要做的事。")
                                notes.filter { it.kind == NoteKind.TASK }.forEach { note ->
                                    SwitchPreference(checked = note.done, onCheckedChange = { vm.save(note.copy(done = it, updated = now())) }, title = note.title, summary = if(note.done) "已完成" else "待完成 · 点此查看详情")
                                    TextButton(text = "查看安排", onClick = { detail = note })
                                }
                            } }
                            item { Panel { Text("Hermes 定时任务", fontWeight = FontWeight.SemiBold); Caption("本地待办与服务端自动任务分别管理。手机本机实例停止时不保证定时执行。"); TextButton(text = "管理定时任务", onClick = { route = "jobs" }); TextButton(text = "运行环境", onClick = { route = "service" }) } }
                            item { Panel { Text("今天不用赶。做完一件事，也记得给自己留一点休息时间。", lineHeight = 26.sp) } }
                        }
                        Tab.MEMORY -> {
                            if (showHero) item { Panel {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("小星的记忆", fontSize = 22.sp, fontWeight = FontWeight.Bold); TextButton(text = "收起", onClick = vm::hideHero) }
                                Text("给小星一些可参考的信息。\n它知道得越多，就越能帮到你。", lineHeight = 26.sp)
                                Entry("↥", "上传文件", "导入纯文本或 Markdown，不超过 1 MB") { picker.launch(arrayOf("text/plain", "text/markdown")) }
                                Entry("⌘", "设置连接应用", "管理小星可以访问的来源") { route = "apps" }
                                Entry("☏", "和小星聊聊", "从一次对话开始") { tabName = Tab.CHAT.name }
                            } }
                            if (notes.none { it.kind == NoteKind.MEMORY }) item { Panel { EmptyCopy("故事，从这里开始", "添加关于你的偏好、约定和值得记住的小事。内容只保存在本机。"); TextButton(text = "添加第一条记忆", onClick = { editing = Note(kind = NoteKind.MEMORY, title = "") }) } }
                            items(notes.filter { it.kind == NoteKind.MEMORY }, key = { it.id }) { NoteCard(it) { detail = it } }
                        }
                        Tab.IDEA -> {
                            item { TextButton(text = "+  记下一个新想法", onClick = { editing = Note(kind = NoteKind.IDEA, title = "") }, modifier = Modifier.fillMaxWidth()) }
                            if(notes.none { it.kind == NoteKind.IDEA }) item { Panel { EmptyCopy("灵感，不必马上有答案", "一个念头、一句喜欢的话、一个以后想做的项目，都可以放在这里。") } }
                            items(notes.filter { it.kind == NoteKind.IDEA }, key = { it.id }) { NoteCard(it) { detail = it } }
                        }
                    }
                }
            }
        }
        if (notice != null || error != null) WindowNotice(notice ?: error.orEmpty()) { notice = null; vm.error.value = null }
        if(remote.error != null) WindowNotice(remote.error.orEmpty(), hermes::clearError)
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
private fun DiagnosticsPanel() {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val text = remember { buildDiagnostics(context) }
    Panel {
        Text("诊断日志", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Caption("已脱敏（token/key 不显示）。长按选择复制，或点下方按钮整体复制后发给开发者。")
        SelectionContainer {
            Text(text, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
        TextButton(text = "复制全部", onClick = {
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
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
    val text = process.inputStream.bufferedReader().readText()
    process.waitFor()
    com.xiaoxing.app.hermes.runtime.LocalRuntimeStatus.redact(text).ifBlank { "（无）" }
} catch (e: Exception) {
    "读取失败：${e.message}"
}
@Composable
private fun Entry(symbol: String, title: String, summary: String, action: () -> Unit) {
    ArrowPreference(title = title, summary = summary, startAction = { Text(symbol, fontSize = 22.sp) }, onClick = action)
}
@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if (field.text != value) field = field.copy(text = value)
    TextField(value = field, onValueChange = { field = it; change(it.text) }, label = label, modifier = modifier.fillMaxWidth())
}
@Composable
private fun NoteCard(note: Note, action: () -> Unit) {
    Panel { Text(if(note.kind == NoteKind.MEMORY) "♛" else "✦", fontSize = 24.sp, color = COUITheme.colorScheme.primary)
        Text(note.title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Caption("更新于 ${note.updated}")
        if(note.body.isNotEmpty()) Text(note.body, maxLines = 4, lineHeight = 27.sp)
        TextButton(text = "展开全文", onClick = action)
    }
}
@Composable
private fun Editor(note: Note, save: (Note) -> Unit, cancel: () -> Unit) {
    var title by rememberSaveable(note.id) { mutableStateOf(note.title) }
    var body by rememberSaveable(note.id) { mutableStateOf(note.body) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Panel { Field(title, { title = it }, "标题（必填）"); Field(body, { body = it }, if(note.kind == NoteKind.TASK) "时间、备注与准备事项" else "写下更多细节…"); Caption("保存在此设备，不会自动上传。") } }
        item { TextButton(text = "保存", enabled = title.isNotBlank(), onClick = { save(note.copy(title = title.trim(), body = body.trim(), updated = now())) }, modifier = Modifier.fillMaxWidth()) }
        item { TextButton(text = "取消", onClick = cancel, modifier = Modifier.fillMaxWidth()) }
    }
}
@Composable
private fun NoteDetail(note: Note, edit: () -> Unit, delete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Panel { Text(note.title, fontSize = 26.sp, fontWeight = FontWeight.Bold); Caption(note.updated); SelectionContainer { Text(note.body.ifEmpty { note.title }, lineHeight = 28.sp) } } }
        item { TextButton(text = "编辑", onClick = edit, modifier = Modifier.fillMaxWidth()) }
        item { TextButton(text = "删除", onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) }
        if(confirm) item { Panel { Text("确定删除这条内容？此操作无法撤销。"); TextButton(text = "确认删除", onClick = delete); TextButton(text = "保留内容", onClick = { confirm = false }) } }
    }
}
@Composable
private fun SearchPage(notes: List<Note>, open: (Note) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(notes, query) { searchNotes(notes, query) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Field(query, { query = it }, "搜索聊天、安排、记忆和灵感") }
        item { Caption(if(query.isBlank()) "输入关键词，搜索本机内容" else "找到 ${results.size} 条内容") }
        items(results, key = { it.id }) { NoteCard(it) { open(it) } }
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
    "usage" -> "用量"; "apps" -> "连接应用"; "devices" -> "连接设备"; "skills" -> "技能"
    "tools" -> "连接聊天工具"; "appearance" -> "外观"; "background" -> "后台优化"
    "shares" -> "分享链接管理"; "about" -> "关于小星"; "support" -> "联系支持"
    "search" -> "搜索"; "service" -> "运行环境"; "jobs" -> "Hermes 定时任务"; "logs" -> "诊断日志"; else -> "设置"
}

@Composable
private fun SettingsPage(route: String, vm: AppViewModel, notes: List<Note>, open: (String) -> Unit, notice: (String) -> Unit) {
    val context = LocalContext.current
    val name by vm.name.collectAsStateWithLifecycle()
    val mode by vm.theme.collectAsStateWithLifecycle()
    var newName by rememberSaveable { mutableStateOf(name) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when(route) {
            "settings" -> {
                item { PreferenceCategory(title = "账号"); Card { CardListGroup { item { ArrowPreference(title = name, summary = "本机个人资料 · 未登录云端账号", onClick = { open("account") }) } } } }
                item { Panel { Text("和小星一起，把生活理清楚", fontSize = 18.sp, fontWeight = FontWeight.SemiBold); Caption("本地优先，连接由你决定。"); TextButton(text = "配置 Hermes 服务", onClick = { open("service") }) } }
                item { PreferenceCategory(title = "订阅"); Card { CardListGroup {
                    item { ArrowPreference(title = "订阅", summary = "未连接账号服务", onClick = { open("subscription") }) }
                    item { ArrowPreference(title = "模型", summary = "未配置", onClick = { open("model") }) }
                    item { ArrowPreference(title = "用量与重置", summary = "以服务端记录为准", onClick = { open("usage") }) }
                } } }
                item { PreferenceCategory(title = "连接器"); Card { CardListGroup {
                    item { ArrowPreference(title = "连接应用", onClick = { open("apps") }) }
                    item { ArrowPreference(title = "连接设备", onClick = { open("devices") }) }
                    item { ArrowPreference(title = "技能", onClick = { open("skills") }) }
                    item { ArrowPreference(title = "连接聊天工具", onClick = { open("tools") }) }
                } } }
                item { PreferenceCategory(title = "通用"); Card { CardListGroup {
                    item { ArrowPreference(title = "外观", summary = when(mode) { "light" -> "浅色"; "dark" -> "深色"; else -> "跟随系统" }, onClick = { open("appearance") }) }
                    item { ArrowPreference(title = "消息通知", summary = "在系统设置中管理通知权限", onClick = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) }
                    item { ArrowPreference(title = "后台服务与优化", summary = "当前没有运行后台连接", onClick = { open("background") }) }
                    item { ArrowPreference(title = "分享链接管理", onClick = { open("shares") }) }
                } } }
                item { PreferenceCategory(title = "其他"); Card { CardListGroup {
                    item { ArrowPreference(title = "诊断日志", summary = "查看并复制运行日志，便于反馈问题", onClick = { open("logs") }) }
                    item { ArrowPreference(title = "关于小星", onClick = { open("about") }) }
                    item { ArrowPreference(title = "联系支持", summary = "查看反馈所需信息", onClick = { open("support") }) }
                } } }
                item { Caption("小星 ${BuildConfig.VERSION_NAME} · Hermes Android") }
            }
            "account" -> {
                item { Panel { Field(newName, { newName = it }, "你的称呼"); Caption("仅修改此设备的称呼，不代表云端登录。") } }
                item { TextButton(text = "保存称呼", enabled = newName.isNotBlank(), onClick = { vm.setName(newName.trim()); notice("称呼已保存") }, modifier = Modifier.fillMaxWidth()) }
                item { Panel { EmptyCopy("尚未登录", "账号、邀请和退出登录需要 Hermes 账号服务。当前没有远程登录状态，不展示虚构手机号或会员信息。"); TextButton(text = "查看服务接入", onClick = { open("service") }) } }
            }
            "appearance" -> item { Card { CardListGroup {
                listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (value, label) -> item { SwitchPreference(title = label, checked = mode == value, onCheckedChange = { vm.setTheme(value) }) } }
            } } }
            "subscription", "usage" -> item { Panel { EmptyCopy("没有账号计费接口", "Hermes 服务连接不代表订阅或额度服务。当前不提供虚构用量或重置操作。"); TextButton(text = "运行环境", onClick = { open("service") }) } }
            "apps", "devices", "skills", "tools" -> {
                item { Panel { EmptyCopy("还没有${routeTitle(route).removePrefix("连接")}", "接入 Hermes 后，这里将显示已授权的连接、状态与管理入口。当前没有建立任何远程连接。"); TextButton(text = "查看服务接入", onClick = { open("service") }) } }
                if(route == "tools") item { Panel { Text("聊天工具", fontWeight = FontWeight.Bold); Caption("Telegram · QQ\n需要服务端提供绑定与推送能力，当前均未连接。") } }
            }
            "logs" -> item { DiagnosticsPanel() }
            "background" -> item { Panel { Text("后台连接未启动", fontSize = 20.sp, fontWeight = FontWeight.Bold); Text("接入服务后，后台持续连接需要前台服务和常驻通知。当前版本不会悄悄启动后台任务。", lineHeight = 27.sp); TextButton(text = "打开应用系统设置", onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))) }) } }
            "shares" -> item { Panel { EmptyCopy("还没有分享链接", "本机笔记未上传，也未生成公开链接。接入分享服务后才能创建、查看和撤销链接。") } }
            "about" -> item { Panel { Text("✦ 小星", fontSize = 32.sp, fontWeight = FontWeight.Bold); Text("Hermes Android", fontSize = 18.sp); Caption("版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"); Text("一个安静、亲切的生活搭子。\n聊天、安排、记忆和灵感，都有自己的位置。", lineHeight = 28.sp); Caption("界面使用 COUI 2.1.0（Apache-2.0）\n本机已保存 ${notes.size} 条内容。\n当前为本地应用骨架，远程能力尚未接入。") } }
            "support" -> item { Panel { EmptyCopy("反馈与支持", "项目尚未配置公开支持渠道。报告问题时，请附上版本号、复现步骤、预期结果和实际结果，不要附带密钥或私人笔记。"); TextButton(text = "分享诊断信息", onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "小星 ${BuildConfig.VERSION_NAME}\nAndroid ${android.os.Build.VERSION.RELEASE}\n问题描述：\n复现步骤：\n预期结果：\n实际结果："), "分享诊断信息")) }) } }
        }
    }
}
