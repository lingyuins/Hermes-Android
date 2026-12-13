package com.xiaoxing.app.hermes

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.xiaoxing.app.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun ChatIcon(icon: ImageVector, label: String, enabled: Boolean = true,
                      tint: Color = COUITheme.colorScheme.labelPrimary, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(23.dp), tint = if (enabled) tint else tint.copy(alpha = .35f))
    }
}

@Composable
internal fun ChatHeader(state: HermesState, vm: HermesViewModel, compact: Boolean,
                        settings: () -> Unit, search: () -> Unit, environment: () -> Unit) {
    val c = COUITheme.colorScheme
    val env = state.active
    var sessions by remember(env?.id, env?.profile) { mutableStateOf(false) }
    val sky = if (c.isDark) Color(0xff162d45) else Color(0xffadcdec)
    val status = when {
        env == null -> "仅本机记录"
        state.connected -> "已连接 · ${state.selectedModel.ifBlank { state.localModels.model.ifBlank { env.name } }}"
        else -> "未连接 · ${env.name}"
    }
    Box(Modifier.fillMaxWidth().height(if (compact) 54.dp else 96.dp)
        .background(Brush.verticalGradient(listOf(sky.copy(.9f), sky.copy(.58f), sky.copy(0f))))
        .padding(horizontal = 16.dp, vertical = 2.dp)) {
        Box(Modifier.padding(top = if (compact) 0.dp else 8.dp)) {
            RoundAction(Icons.Outlined.Settings, "设置", settings)
        }
        Column(Modifier.align(Alignment.TopCenter).clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClickLabel = "运行环境", onClick = environment)
            .semantics { contentDescription = "小星，$status，运行环境" },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(if (compact) 46.dp else 54.dp).shadow(3.dp, CircleShape)
                .background(Color.White, CircleShape)) {
                CatAvatar(Modifier.fillMaxSize())
                if (env != null) Box(Modifier.align(Alignment.BottomEnd).padding(5.dp)
                    .size(10.dp).background(if (state.connected) c.success else c.error, CircleShape))
            }
            if (!compact) Text("小星", Modifier.background(paper(), CircleShape).padding(22.dp, 4.dp),
                color = ink(), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 17.sp)
        }
        Box(Modifier.align(Alignment.TopEnd).padding(top = if (compact) 0.dp else 8.dp)) {
            if (env == null) RoundAction(Icons.Outlined.Search, "搜索本地记录", search)
            else RoundAction(Icons.Outlined.Search, "历史会话") { sessions = true }
        }
    }
    if (sessions) SessionSheet(state, vm, search) { sessions = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionSheet(state: HermesState, vm: HermesViewModel, search: () -> Unit, dismiss: () -> Unit) {
    val c = COUITheme.colorScheme
    val searchField = remember { TextFieldState() }
    val query = searchField.text.toString()
    val rows = remember(state.sessions, query) { state.sessions.matchingSessions(query) }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = c.cardBackground, contentColor = c.labelPrimary,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("历史会话", fontWeight = FontWeight.SemiBold, fontSize = 21.sp, modifier = Modifier.weight(1f))
                if (state.connected) ChatIcon(Icons.Outlined.Sync, "重新验证连接", !state.busy) {
                    dismiss()
                    vm.connect()
                }
                ChatIcon(Icons.Outlined.Refresh, "刷新会话", !state.busy) {
                    if (state.connected) vm.sessions() else vm.connect()
                }
                ChatIcon(Icons.Outlined.Close, "关闭", onClick = dismiss)
            }
            Text(state.active?.name.orEmpty() + " · " + state.status, fontSize = 13.sp, color = c.labelSecondary)
            Text("模型 · " + state.selectedModel.ifBlank { state.localModels.model.ifBlank { "服务默认" } }, color = c.labelSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionLabel("新建会话", Modifier.weight(1f), primary = true, enabled = state.canSwitchChat) {
                    dismiss()
                    vm.newSession()
                }
                ActionLabel("搜索本地记录", Modifier.weight(1f)) { dismiss(); search() }
            }
            if (state.sessionId.isNotEmpty()) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text("当前会话 · ${state.sessionId}", fontSize = 12.sp, color = c.labelSecondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (state.active?.protocol == ConnectionProtocol.DASHBOARD && state.sessionId.isNotEmpty()) {
                io.github.suqi8.coui.kmp.basic.TextButton(text = "恢复原会话", enabled = !state.busy, onClick = {
                    dismiss()
                    vm.recover()
                })
            }
            if (!state.canSwitchChat && !state.busy) {
                Text(if (!state.connected) "连接后可切换会话" else "请先处理当前任务，再切换会话",
                    color = c.labelSecondary, fontSize = 13.sp)
            }
            Row(Modifier.padding(vertical = 12.dp).fillMaxWidth().background(c.background, RoundedCornerShape(16.dp))
                .padding(start = 14.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Search, null, tint = c.labelSecondary)
                BasicTextField(searchField, Modifier.weight(1f).padding(horizontal = 10.dp)
                    .semantics { contentDescription = "搜索已加载的会话" }, lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(c.primary), textStyle = TextStyle(color = c.labelPrimary, fontSize = 16.sp),
                    decorator = { field ->
                        Box {
                            if (query.isEmpty()) Text("搜索标题或会话 ID", color = c.labelSecondary)
                            field()
                        }
                    })
                if (query.isNotEmpty()) ChatIcon(Icons.Outlined.Close, "清空搜索") { searchField.clearText() }
            }
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (rows.isEmpty()) item {
                    Text(when {
                        state.busy -> "正在加载…"
                        query.isNotBlank() -> "没有匹配的会话"
                        else -> "暂无会话"
                    }, Modifier.padding(vertical = 18.dp), color = c.labelSecondary)
                }
                items(rows, key = { it.id }) { row ->
                    val current = row.id == state.sessionId
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (current) c.primary.copy(alpha = .09f) else Color.Transparent)
                        .clickable(enabled = current || state.canSwitchChat) {
                            if (!current) vm.openSession(row.id)
                            dismiss()
                        }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.title.ifBlank { "未命名会话" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontSize = 16.sp, color = if (current) c.primary else c.labelPrimary)
                            if (row.title != row.id) Text(row.id, fontSize = 12.sp, color = c.labelSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (current) Icon(Icons.Outlined.Check, "当前会话", tint = c.primary)
                    }
                }
                if (state.hasMoreSessions) item {
                    Text("加载更多会话", Modifier.fillMaxWidth().clickable(enabled = !state.busy && state.connected) {
                        vm.sessions(true)
                    }.padding(16.dp), color = c.primary)
                }
            }
        }
    }
}

@Composable
internal fun ChatComposer(state: HermesState, vm: HermesViewModel, ready: Boolean, localText: String,
                          changeLocal: (String) -> Unit, save: () -> Unit, importText: () -> Unit, model: () -> Unit) {
    val c = COUITheme.colorScheme
    val local = state.active == null
    val text = if (local) localText else state.draft
    val stop = !local && state.canStopChat
    val enabled = stop || (text.isNotBlank() && if (local) ready else vm.canSubmit())
    val context = LocalContext.current
    val speechIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "和小星说点什么")
    }
    val speechAvailable = remember(context) { speechIntent.resolveActivity(context.packageManager) != null }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var voice by rememberSaveable { mutableStateOf(speechAvailable && text.isEmpty()) }
    var speechTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val target = "${state.active?.id}/${state.active?.profile}/${state.sessionId}"
    var focusAfterSwitch by remember { mutableStateOf(false) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !words.isNullOrBlank() && speechTarget == target) {
            if (local) changeLocal(text + words) else vm.setDraft(text + words)
            voice = false
        }
        speechTarget = null
    }
    val hint = when {
        local -> "写下想法，仅存本机"
        !state.connected -> "先写草稿，连接后发送"
        "run_submission" !in state.features -> "当前连接不支持发送"
        !vm.canSubmit() -> "写下下一条消息…"
        else -> "给小星发消息…"
    }
    val showVoice = voice && speechAvailable && text.isEmpty() && !stop && (ready || !local)
    val shape = RoundedCornerShape(26.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
        .shadow(5.dp, shape, ambientColor = Color.Black.copy(.2f), spotColor = Color.Black.copy(.16f))
        .background(paper(), shape).padding(2.dp), verticalAlignment = Alignment.Bottom) {
        if (local) ChatIcon(Icons.Outlined.Add, "导入文本到本地记忆", ready, onClick = importText)
        else ChatIcon(Icons.Outlined.Tune, "选择模型", onClick = model)
        if (showVoice) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).clickable {
                speechTarget = target
                try { speech.launch(speechIntent) }
                catch (_: android.content.ActivityNotFoundException) { voice = false; speechTarget = null }
                catch (_: SecurityException) { voice = false; speechTarget = null }
            }, contentAlignment = Alignment.Center) {
                Text("点按说话", color = ink(), fontWeight = FontWeight.Medium, fontSize = 16.sp)
            }
            ChatIcon(Icons.Outlined.Keyboard, "键盘输入") { voice = false; focusAfterSwitch = true }
        } else {
            key(state.active?.id, state.active?.profile) {
                val draft = remember { TextFieldState(text) }
                val writeDraft by rememberUpdatedState(if (local) changeLocal else vm::setDraft)
                val external by rememberUpdatedState(text)
                LaunchedEffect(draft) {
                    snapshotFlow { draft.text.toString() }.collect { value ->
                        if (value != external && draft.text.toString() == value) writeDraft(value)
                    }
                }
                LaunchedEffect(text) {
                    if (draft.text.toString() != text) draft.setTextAndPlaceCursorAtEnd(text)
                }
                BasicTextField(draft,
                    modifier = Modifier.weight(1f).focusRequester(focus).padding(vertical = 12.dp)
                        .semantics { contentDescription = hint },
                    enabled = !local || ready, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5), cursorBrush = SolidColor(c.primary),
                    textStyle = TextStyle(color = ink(), fontSize = 16.sp, lineHeight = 24.sp),
                    decorator = { field ->
                        Box {
                            if (text.isEmpty()) Text(hint, fontSize = 15.sp, lineHeight = 24.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted())
                            field()
                        }
                    })
            }
            LaunchedEffect(focusAfterSwitch) {
                if (focusAfterSwitch) { focus.requestFocus(); keyboard?.show(); focusAfterSwitch = false }
            }
            if (!stop && text.isEmpty() && speechAvailable) {
                ChatIcon(Icons.Outlined.MicNone, "切换到语音输入") { keyboard?.hide(); voice = true }
            } else {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button) {
                    when { stop -> vm.stop(); local -> save(); else -> vm.send(text.trim()) }
                }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp).background(if (enabled) c.primary else ink().copy(.08f),
                        CircleShape), contentAlignment = Alignment.Center) {
                        Icon(when { stop -> Icons.Outlined.Stop; local -> Icons.Outlined.Check; else -> Icons.Outlined.ArrowUpward },
                            when { stop -> "停止任务"; local -> "保存到本机"; else -> "发送消息" },
                            tint = if (enabled) c.onPrimary else muted())
                    }
                }
            }
        }
    }
}
