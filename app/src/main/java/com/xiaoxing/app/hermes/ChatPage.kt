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
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import com.xiaoxing.app.*
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
internal fun ChatPage(state: HermesState, vm: HermesViewModel, name: String, notes: List<Note>, compact: Boolean,
                      read: (String) -> Unit, reply: (String) -> Unit, capture: (String, String, NoteKind) -> Boolean,
                      openNote: (Note) -> Unit, environment: () -> Unit) {
    val local = state.active == null
    val records = remember(notes, local) {
        if (local) notes.filter { it.kind == NoteKind.MESSAGE }.asReversed() else emptyList()
    }
    val tail = state.chatTail()
    val hasTask = state.pending || state.prompts.isNotEmpty() || state.approval != null || state.runId.isNotEmpty() ||
        state.active?.protocol == ConnectionProtocol.DASHBOARD && state.sessionId.isNotEmpty() &&
            (state.runStatus.isNotBlank() && state.runStatus != "completed" || state.events.isNotEmpty())
    val empty = records.isEmpty() && state.messages.isEmpty() && tail.prompt == null && tail.reply == null && !hasTask
    val c = COUITheme.colorScheme
    val header = if (compact) 56.dp else 96.dp
    val offline = !local && !state.connected
    Column(Modifier.fillMaxSize()) {
        if (offline) {
            Spacer(Modifier.height(header))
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
                if (!offline) Spacer(Modifier.height(header))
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
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (offline) 10.dp else header, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Top)) {
                    if (hasTask) item("task") {
                        CompositionLocalProvider(LocalContentColor provides c.labelPrimary) { TaskPanel(state, vm) }
                    }
                    tail.reply?.let { body -> item("reply") {
                        Message("assistant", body, read = read, reply = reply, capture = capture)
                    } }
                    tail.prompt?.let { body -> item("prompt") { Message("user", body, reply = reply, capture = capture) } }
                    items(state.messages.asReversed(), key = { "message:${it.id}" }) { row ->
                        Message(row.title, row.body, read = read, reply = reply, capture = capture)
                    }
                    items(records, key = { "local:${it.id}" }) { note ->
                        Message("user", note.title, note.updated, open = { openNote(note) }, source = "本机记录",
                            reply = reply, capture = capture)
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
        if (!local && hasTask && !state.taskSettled) Text("断网不会停止远端任务", Modifier.fillMaxWidth(),
            color = c.labelSecondary, textAlign = TextAlign.Center, fontSize = 11.sp)
    }
}

@Composable
private fun ColumnScope.Welcome(name: String, local: Boolean, connected: Boolean, blank: Boolean,
                                environment: () -> Unit, fill: (String) -> Unit) {
    val c = COUITheme.colorScheme
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Column(Modifier.fillMaxWidth().padding(end = 18.dp)
                .background(paper(), RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp))
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("你好，$name", color = ink(), fontWeight = FontWeight.Medium, fontSize = 19.sp)
                Text(when {
                    local -> "我是小星。现在写下的内容只保存在这台手机上。连接 Hermes 后，就可以和我对话了。"
                    !connected -> "你可以先写下草稿，连接后再发给我。"
                    else -> "今天想聊点什么？"
                }, color = ink(), fontSize = 16.sp, lineHeight = 26.sp)
                if (local || !connected) {
                    ActionLabel(if (local) "配置 Hermes" else "查看运行环境", primary = true, click = environment)
                }
            }
        }
        if (!local && connected && blank) {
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
private fun Message(role: String, body: String, time: String? = null, open: (() -> Unit)? = null,
                    source: String = if (role == "user") "我说" else "小星回复",
                    read: ((String) -> Unit)? = null,
                    reply: (String) -> Unit, capture: (String, String, NoteKind) -> Boolean) {
    val mine = role == "user"
    val bubble = if (!mine) paper() else if (COUITheme.colorScheme.isDark) Color(0xff225580) else Color(0xffd6efff)
    var menu by remember(body, role) { mutableStateOf(false) }
    fun saveAs(kind: NoteKind) {
        if (capture(body, source, kind)) menu = false
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        if (time != null && open != null) {
            Text(time, Modifier.align(Alignment.CenterHorizontally).clip(CircleShape)
                .clickable(onClickLabel = "查看记录", onClick = open).padding(12.dp, 8.dp),
                color = muted(), fontSize = 12.sp)
        }
        if (!mine && role != "assistant") {
            Text(when (role) { "tool" -> "工具"; "system" -> "系统"; else -> role },
                Modifier.padding(bottom = 5.dp), color = muted(), fontSize = 13.sp)
        }
        Box(Modifier.align(if (mine) Alignment.End else Alignment.Start)) {
            Box(Modifier
                .padding(start = if (mine) 32.dp else 0.dp, end = if (mine) 0.dp else 32.dp)
                .then(if (open == null) Modifier else Modifier.clip(RoundedCornerShape(20.dp))
                    .clickable(onClickLabel = "查看记录", onClick = open))
                .drawBehind {
                    val edge = if (mine) size.width else 0f
                    val unit = if (mine) -1.dp.toPx() else 1.dp.toPx()
                    val h = size.height
                    drawPath(Path().apply {
                        moveTo(edge + 6 * unit, h - 10.dp.toPx())
                        quadraticTo(edge + 12 * unit, h - 3.dp.toPx(), edge + 7 * unit, h + 4.dp.toPx())
                        lineTo(edge + 23 * unit, h - 2.dp.toPx())
                        close()
                    }, bubble)
                }.background(bubble, RoundedCornerShape(20.dp))
                .padding(horizontal = 13.dp, vertical = 10.dp)) {
                SelectionContainer {
                    Text(body.ifBlank { "（没有可显示的文本）" }, color = ink(), fontSize = 16.sp, lineHeight = 26.sp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement =
                if (mine) Arrangement.End else Arrangement.Start) {
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = null,
                            tint = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.size(18.dp).semantics { contentDescription = "消息操作" })
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("复制") }, onClick = {
                            menu = false
                            scope.launch { runCatching { copyReply(body, clipboard) } }
                        })
                        DropdownMenuItem(text = { Text("引用到草稿") }, onClick = {
                            menu = false
                            reply(quotedDraft("", body))
                        })
                        if (body.isNotBlank()) {
                            DropdownMenuItem(text = { Text("保存为记忆") }, onClick = { saveAs(NoteKind.MEMORY) })
                            DropdownMenuItem(text = { Text("转为待办") }, onClick = { saveAs(NoteKind.TASK) })
                            DropdownMenuItem(text = { Text("保存为灵感") }, onClick = { saveAs(NoteKind.IDEA) })
                        }
                    }
                }
            }
        }
        if (!mine && body.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
            CopyReply(body, clipboard)
            if (role == "assistant" && read != null) {
                val color = COUITheme.colorScheme.labelSecondary
                Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable { read(body) }
                    .padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.VolumeUp, null, Modifier.size(16.dp), tint = color)
                    Text("朗读", Modifier.padding(start = 5.dp), fontSize = 12.sp, color = color)
                }
            }
        }
    }
}

@Composable
private fun CopyReply(body: String, clipboard: androidx.compose.ui.platform.Clipboard) {
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1600); copied = false } }
    val color = COUITheme.colorScheme.labelSecondary
    Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable {
        scope.launch { copyReply(body, clipboard); copied = true }
    }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(15.dp), tint = color)
        Text(if (copied) "已复制" else "复制", Modifier.padding(start = 5.dp), fontSize = 12.sp, color = color)
    }
}

internal suspend fun copyReply(body: String, clipboard: androidx.compose.ui.platform.Clipboard) {
    clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("小星", body)))
}

@Composable
private fun TaskPanel(state: HermesState, vm: HermesViewModel) {
    val c = COUITheme.colorScheme
    val dashboard = state.active?.protocol == ConnectionProtocol.DASHBOARD
    val uncertain = state.runStatus == "unknown" || state.pending && !state.busy
    val progress = !uncertain && state.connected && vm.running() && state.prompts.isEmpty() && state.approval == null &&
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
                val target = state.unknownRun
                if (state.canResolveUnknown && target != null) {
                    var confirming by remember(target) { mutableStateOf(false) }
                    if (confirming) {
                        Text("确认后服务端会将本次执行标为中断，后续排队任务可能继续。已产生的操作不会撤销。")
                        TextButton(text = "我已核实，标记中断且不重发", enabled = !state.busy,
                            onClick = { confirming = false; vm.resolveUnknown(target) })
                        TextButton(text = "取消", onClick = { confirming = false })
                    } else TextButton(text = "处理未知任务", enabled = !state.busy, onClick = { confirming = true })
                } else if (!dashboard && state.connected) {
                    Text("无法确认本次执行的身份或服务端不支持处理，请在 Hermes 上核实后刷新。")
                }
            }
        }
        state.approval?.let { ApprovalCard(it, state, vm) }
        state.prompts.forEach { prompt ->
            key(state.runId, prompt.id, prompt.generation) {
                val enabled = state.connected && !state.busy
                if (prompt.kind == "clarify") ClarifyCard(prompt, enabled) { vm.answerPrompt(prompt, it) }
                else ApprovalActions(prompt.text, prompt.choices, enabled) { vm.answerPrompt(prompt, it) }
            }
        }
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
    ApprovalActions(description, allowed.filterNotNull(), enabled) { vm.approve(it) }
}

@Composable
private fun ApprovalActions(description: String, allowed: List<String>, enabled: Boolean, respond: (String) -> Unit) {
    val c = COUITheme.colorScheme
    Column(Modifier.fillMaxWidth().background(c.cardBackground, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("需要你确认工具操作", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        SelectionContainer { Text(description.ifBlank { "未提供操作说明" }) }
        Text("这项操作来自远端。请核对内容和影响后再授权。", fontSize = 14.sp, color = c.labelSecondary)
        TextButton(text = "仅允许这一次", enabled = enabled && "once" in allowed && description.isNotBlank(),
            onClick = { respond("once") })
        TextButton(text = "拒绝操作", enabled = enabled && "deny" in allowed, onClick = { respond("deny") })
    }
}

@Composable
private fun ClarifyCard(prompt: RunPrompt, enabled: Boolean, respond: (String) -> Unit) {
    var answer by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().background(COUITheme.colorScheme.cardBackground, RoundedCornerShape(18.dp))
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(prompt.text.ifBlank { "请补充信息" }, fontWeight = FontWeight.SemiBold)
        if (prompt.multiple) Text("可选择多项，提交前可以修改回答。", fontSize = 13.sp)
        prompt.choices.forEach { choice ->
            val selected = choice in answer.lines()
            TextButton(text = if (selected) "✓ $choice" else choice, enabled = enabled, onClick = {
                answer = when {
                    !prompt.multiple -> choice
                    selected -> answer.lines().filterNot { it == choice }.joinToString("\n")
                    else -> listOf(answer, choice).filter { it.isNotBlank() }.joinToString("\n")
                }
            })
        }
        OutlinedTextField(value = answer, onValueChange = { answer = it }, enabled = enabled,
            modifier = Modifier.fillMaxWidth(), label = { Text("补充回答") }, maxLines = 5)
        TextButton(text = "提交回答", enabled = enabled && answer.isNotBlank(), onClick = { respond(answer.trim()) })
        TextButton(text = "跳过这个问题", enabled = enabled, onClick = { respond("") })
    }
}
