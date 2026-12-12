package com.xiaoxing.app.hermes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
internal fun ChatHeader(state: HermesState, vm: HermesViewModel, settings: () -> Unit,
                        search: () -> Unit, environment: () -> Unit) {
    val c = COUITheme.colorScheme
    val env = state.active
    var sessions by remember(env?.id, env?.profile) { mutableStateOf(false) }
    val title = remember(state.sessions, state.sessionId) {
        state.sessions.firstOrNull { it.id == state.sessionId && it.title != it.id }?.title
    }
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ChatIcon(Icons.Outlined.Settings, "设置", onClick = settings)
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "运行环境", onClick = environment)
            .padding(horizontal = 6.dp, vertical = 4.dp)) {
            Text(title?.takeIf { it.isNotBlank() } ?: "小星", color = c.labelPrimary,
                fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(when {
                    env == null -> c.labelSecondary
                    state.connected -> c.success
                    else -> c.error
                }, CircleShape))
                Spacer(Modifier.width(6.dp))
                val status = when {
                    env == null -> "仅本机记录"
                    state.connected -> "已连接 · ${state.selectedModel.ifBlank { env.name }}"
                    env.local -> "未连接 · ${state.local.phase.label}"
                    else -> "未连接 · ${env.name}"
                }
                Text(status, color = c.labelSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (env == null) {
            ChatIcon(Icons.Outlined.Search, "搜索本地记录", onClick = search)
            ChatIcon(Icons.Outlined.Link, "连接 Hermes", onClick = environment)
        } else {
            ChatIcon(Icons.Outlined.History, "历史会话") { sessions = true }
            ChatIcon(Icons.Outlined.Edit, "新建会话", state.canSwitchChat, onClick = vm::newSession)
        }
    }
    if (sessions) SessionSheet(state, vm) { sessions = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionSheet(state: HermesState, vm: HermesViewModel, dismiss: () -> Unit) {
    val c = COUITheme.colorScheme
    var query by remember { mutableStateOf("") }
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
                BasicTextField(query, { query = it }, Modifier.weight(1f).padding(horizontal = 10.dp)
                    .semantics { contentDescription = "搜索已加载的会话" }, singleLine = true,
                    cursorBrush = SolidColor(c.primary), textStyle = TextStyle(color = c.labelPrimary, fontSize = 16.sp),
                    decorationBox = { field ->
                        Box {
                            if (query.isEmpty()) Text("搜索标题或会话 ID", color = c.labelSecondary)
                            field()
                        }
                    })
                if (query.isNotEmpty()) ChatIcon(Icons.Outlined.Close, "清空搜索") { query = "" }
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
    val hint = when {
        local -> "写下想法，仅存本机"
        !state.connected -> "先写草稿，连接后发送"
        "run_submission" !in state.features -> "当前连接不支持发送"
        !vm.canSubmit() -> "写下下一条消息…"
        else -> "给小星发消息…"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
        .background(c.cardBackground, RoundedCornerShape(27.dp)).padding(3.dp),
        verticalAlignment = Alignment.Bottom) {
        if (local) ChatIcon(Icons.Outlined.Add, "导入文本到本地记忆", ready, onClick = importText)
        else ChatIcon(Icons.Outlined.Tune, "选择模型", onClick = model)
        key(state.active?.id, state.active?.profile) {
            BasicTextField(text, if (local) changeLocal else vm::setDraft,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp).semantics { contentDescription = hint },
                enabled = !local || ready, maxLines = 5, cursorBrush = SolidColor(c.primary),
                textStyle = TextStyle(color = c.labelPrimary, fontSize = 16.sp, lineHeight = 24.sp),
                decorationBox = { field ->
                    Box {
                        if (text.isEmpty()) Text(hint, fontSize = 15.sp, lineHeight = 24.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = c.labelSecondary)
                        field()
                    }
                })
        }
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button) {
            when {
                stop -> vm.stop()
                local -> save()
                else -> vm.send(text.trim())
            }
        }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(39.dp).background(if (enabled) c.primary else c.labelPrimary.copy(alpha = .08f),
                CircleShape), contentAlignment = Alignment.Center) {
                Icon(when { stop -> Icons.Outlined.Stop; local -> Icons.Outlined.Check; else -> Icons.Outlined.ArrowUpward },
                    when { stop -> "停止任务"; local -> "保存到本机"; else -> "发送消息" },
                    tint = if (enabled) c.onPrimary else c.labelSecondary)
            }
        }
    }
}
