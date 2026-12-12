package com.xiaoxing.app.hermes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaoxing.app.data.Note
import com.xiaoxing.app.data.NoteKind
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ChatPage(state: HermesState, vm: HermesViewModel, name: String, notes: List<Note>,
                      openNote: (Note) -> Unit, environment: () -> Unit) {
    val local = state.active == null
    val records = remember(notes, local) {
        if (local) notes.filter { it.kind == NoteKind.MESSAGE }.asReversed() else emptyList()
    }
    val tail = state.chatTail()
    val hasTask = state.pending || state.approval != null || state.runId.isNotEmpty() ||
        state.active?.protocol == ConnectionProtocol.DASHBOARD && state.sessionId.isNotEmpty() &&
            (state.runStatus.isNotBlank() && state.runStatus != "completed" || state.events.isNotEmpty())
    val empty = records.isEmpty() && state.messages.isEmpty() && tail.prompt == null && tail.reply == null && !hasTask
    val c = COUITheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        if (!local && !state.connected) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(c.cardBackground, RoundedCornerShape(18.dp))
                .padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    state.busy -> "正在连接…"
                    state.messages.isNotEmpty() -> "离线 · 正在显示缓存"
                    else -> "连接后即可发送消息"
                }, Modifier.weight(1f), color = c.labelSecondary, fontSize = 14.sp)
                TextButton(text = "连接", enabled = !state.busy, onClick = vm::connect)
            }
        }
        key(state.active?.id, state.active?.profile, state.sessionId) {
            if (empty && !state.hasOlderMessages) {
                Welcome(name, local, state.connected, state.draft.isBlank(), environment, vm::setDraft)
            } else Box(Modifier.weight(1f).fillMaxWidth()) {
                // Index zero is the live edge. Growing replies stay pinned until the reader scrolls away.
                val list = rememberLazyListState()
                val scope = rememberCoroutineScope()
                val away by remember { derivedStateOf { list.canScrollBackward } }
                val newest = records.firstOrNull()?.id
                LaunchedEffect(newest, state.sentPrompt) {
                    if (newest != null || state.sentPrompt != null) list.scrollToItem(0)
                }
                LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Top)) {
                    if (hasTask) item("task") {
                        CompositionLocalProvider(LocalContentColor provides c.labelPrimary) { TaskPanel(state, vm) }
                    }
                    tail.reply?.let { item("reply") { Message("assistant", it) } }
                    tail.prompt?.let { item("prompt") { Message("user", it) } }
                    items(state.messages.asReversed(), key = { "message:${it.id}" }) { row ->
                        Message(row.title, row.body)
                    }
                    items(records, key = { "local:${it.id}" }) { note ->
                        Message("user", note.title, note.updated) { openNote(note) }
                    }
                    if (state.hasOlderMessages) item("older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(text = "加载更早的消息", enabled = state.connected && !state.busy, onClick = vm::olderMessages)
                        }
                    }
                }
                if (away) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    .background(c.cardBackground, CircleShape)) {
                    ChatIcon(Icons.Outlined.ArrowDownward, "回到最新消息", tint = c.primary) {
                        scope.launch { list.animateScrollToItem(0) }
                    }
                }
            }
        }
        if (!local) Text("AI 回复请核实 · 断网不会停止远端任务", Modifier.fillMaxWidth(),
            color = c.labelSecondary, textAlign = TextAlign.Center, fontSize = 11.sp)
    }
}

@Composable
private fun ColumnScope.Welcome(name: String, local: Boolean, connected: Boolean, blank: Boolean,
                                environment: () -> Unit, fill: (String) -> Unit) {
    val c = COUITheme.colorScheme
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Box(Modifier.size(76.dp).background(Brush.linearGradient(listOf(c.primary.copy(alpha = .2f),
                c.primary.copy(alpha = .04f))), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(38.dp), tint = c.primary)
            }
        }
        item {
            Text(if (local) "你好，$name" else "今天想聊点什么？", color = c.labelPrimary,
                fontWeight = FontWeight.SemiBold, fontSize = 25.sp, textAlign = TextAlign.Center)
        }
        if (local || !connected) {
            item {
                Text(if (local) "在这里写下的内容只保存在手机上。\n连接 Hermes 后，就能和小星对话。"
                    else "可以先写草稿，或检查当前的运行环境。", color = c.labelSecondary,
                    fontSize = 15.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
            }
            item { TextButton(text = if (local) "配置 Hermes" else "查看运行环境", onClick = environment) }
        } else if (blank) {
            item { Text("选择一个开头，编辑后再发送", fontSize = 14.sp, color = c.labelSecondary) }
            items(listOf("帮我安排今天的待办事项", "帮我把这段文字整理成要点", "和我一起想几个新点子")) { prompt ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.cardBackground)
                    .clickable { fill(prompt) }.padding(horizontal = 16.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(prompt, Modifier.weight(1f), fontSize = 15.sp, color = c.labelPrimary)
                    Icon(Icons.Outlined.NorthWest, null, Modifier.size(18.dp), tint = c.labelSecondary)
                }
            }
        }
    }
}

@Composable
private fun Message(role: String, body: String, time: String? = null, open: (() -> Unit)? = null) {
    val c = COUITheme.colorScheme
    val mine = role == "user"
    val shape = if (mine) RoundedCornerShape(20.dp, 20.dp, 5.dp, 20.dp)
        else RoundedCornerShape(5.dp, 20.dp, 20.dp, 20.dp)
    val label = when (role) {
        "assistant" -> "小星"
        "tool" -> "工具"
        "system" -> "系统"
        else -> role
    }
    Column(Modifier.fillMaxWidth().padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 14.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (!mine) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (role == "assistant") Icons.Outlined.AutoAwesome else Icons.Outlined.Terminal, null,
                Modifier.size(17.dp), tint = c.primary)
            Text(label, Modifier.padding(start = 6.dp), fontSize = 13.sp, color = c.labelSecondary)
        }
        Spacer(Modifier.height(4.dp))
        Box(Modifier.clip(shape).background(if (mine) c.primary.copy(alpha = if (c.isDark) .22f else .12f) else c.cardBackground)
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            SelectionContainer {
                Text(body.ifBlank { "（没有可显示的文本）" }, color = c.labelPrimary, fontSize = 16.sp, lineHeight = 25.sp)
            }
        }
        if (open != null) {
            Text("$time · 查看记录", Modifier.clip(RoundedCornerShape(8.dp)).clickable { open() }
                .padding(vertical = 10.dp, horizontal = 6.dp), color = c.labelSecondary, fontSize = 12.sp)
        } else if (!mine && body.isNotBlank()) CopyReply(body)
    }
}

@Composable
private fun CopyReply(body: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1600); copied = false } }
    val color = COUITheme.colorScheme.labelSecondary
    Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable {
        scope.launch {
            clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("小星", body)))
            copied = true
        }
    }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(15.dp), tint = color)
        Text(if (copied) "已复制" else "复制", Modifier.padding(start = 5.dp), fontSize = 12.sp, color = color)
    }
}

@Composable
private fun TaskPanel(state: HermesState, vm: HermesViewModel) {
    val c = COUITheme.colorScheme
    val dashboard = state.active?.protocol == ConnectionProtocol.DASHBOARD
    val uncertain = state.runStatus == "unknown" || state.pending && !state.busy
    val progress = !uncertain && state.connected && vm.running() && state.approval == null &&
        state.runStatus != "waiting_for_approval"
    var details by remember(state.runId, state.streamTurn) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { details = !details }
            .padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (progress) CircularProgressIndicator(Modifier.size(15.dp), color = c.primary, strokeWidth = 2.dp)
            Text(state.taskLabel(), Modifier.padding(start = if (progress) 8.dp else 0.dp).weight(1f),
                color = if (uncertain || state.runStatus == "failed") c.error else c.labelSecondary, fontSize = 14.sp)
            Text(if (details) "收起" else "任务详情", color = c.primary, fontSize = 13.sp)
            Icon(if (details) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = c.primary)
        }
        if (details) {
            Text(state.status, color = c.labelSecondary, fontSize = 13.sp)
            state.events.forEach { Text(it, fontSize = 13.sp, color = c.labelSecondary) }
        }
        if (uncertain || details || state.streamGap || state.runStatus == "failed") {
            if (state.pending && !state.busy) {
                if (dashboard) {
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
            if (state.runId.isNotEmpty() || dashboard) {
                TextButton(text = "恢复任务状态", enabled = !state.busy, onClick = vm::recover)
                if (state.runStatus == "unknown" && dashboard) {
                    Text("请先检查服务端历史与执行状态，确认原提交后才能解除发送锁定。")
                    TextButton(text = "我已核实原提交，解除发送锁定", enabled = !state.busy, onClick = vm::confirmDashboardOutcome)
                }
            }
            if (state.runStatus == "unknown" && !state.pending) {
                Text("执行结果不确定，请先核实原任务，避免重复提交。", color = c.labelPrimary)
            }
        }
        state.approval?.let { ApprovalCard(it, state, vm) }
    }
}

@Composable
private fun ApprovalCard(raw: String, state: HermesState, vm: HermesViewModel) {
    val c = COUITheme.colorScheme
    val approval = remember(raw) { runCatching { JSONObject(raw) }.getOrNull() }
    if (approval == null) {
        Text("无法读取审批内容，请恢复任务状态。", color = c.error)
        TextButton(text = "恢复任务状态", enabled = !state.busy, onClick = vm::recover)
        return
    }
    val description = approval.optString("command").ifBlank { approval.optString("description") }
    val choices = approval.optJSONArray("choices")
    val allowed = List(choices?.length() ?: 0) { choices?.optString(it) }
    val requestKey = if (state.active?.protocol == ConnectionProtocol.DASHBOARD) "rpc_id" else "request_id"
    val enabled = !state.busy && state.connected && !approval.isNull(requestKey) && approval.optString(requestKey).isNotBlank()
    Column(Modifier.fillMaxWidth().background(c.cardBackground, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("需要你确认工具操作", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        SelectionContainer { Text(description.ifBlank { "未提供操作说明" }) }
        Text("这项操作来自远端。请核对内容和影响后再授权。", fontSize = 14.sp, color = c.labelSecondary)
        TextButton(text = "仅允许这一次", enabled = enabled && "once" in allowed && description.isNotBlank(),
            onClick = { vm.approve("once") })
        TextButton(text = "拒绝操作", enabled = enabled && "deny" in allowed, onClick = { vm.approve("deny") })
    }
}
