package com.xiaoxing.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaoxing.app.data.Note
import com.xiaoxing.app.data.NoteKind
import com.xiaoxing.app.data.TaggedNotes

private data class Idea(val symbol: String, val title: String, val caption: String, val prompt: String)

private val collections = linkedMapOf(
    "为你推荐" to listOf(
        Idea("🧭", "找到适合你的自媒体方向", "找到愿意持续表达的东西，从第一篇作品试起。", "请逐个问我关于兴趣、经验和时间的问题，再为我推荐三个自媒体方向和第一篇选题。"),
        Idea("🔬", "一起深入研究一个行业", "每周弄懂一个问题，慢慢看清一个行业", "请先问我想研究哪个行业，再和我制定四周的研究计划，每周聚焦一个问题。"),
        Idea("🌱", "身体数据变了，帮你看懂", "用最近的记录说清哪里变了", "请先问我想比较哪些身体数据，帮我整理变化趋势和需要向医生确认的问题。"),
        Idea("👤", "每天读一个真实人物故事", "从作品和人生选择里认识一个真实人物", "请讲一个真实人物的故事，从一次关键选择讲起，列出可核实的出处。")
    ),
    "Today 使用技巧" to listOf(
        Idea("🪞", "看看小星眼中的你", "从这段对话中，找找那些容易忽略的小习惯", "只根据当前对话，谈谈你观察到的我的偏好和习惯。信息不足时请先提问。"),
        Idea("🌅", "设置早晚报偏好", "挑出每天最想看到的几条信息", "请逐项询问我的作息和关注内容，帮我写一份适合早报、晚报的提示词。"),
        Idea("⏰", "提前安排明天的第一件事", "从出门时间倒推起床和准备时间", "请先问我明天的首个安排和路程，再帮我倒推起床和出门时间。")
    ),
    "效率与工作" to listOf(
        Idea("🗂️", "把会议记录变成待办", "提取负责人、截止时间和下一步", "请把接下来的会议记录整理为行动清单，未提到的负责人和日期标为待确认。\n"),
        Idea("🍅", "从最难开始的那一步入手", "把大任务拆成能在 25 分钟内完成的小事", "请先问我正在拖延的任务，帮我安排一个具体的 25 分钟起步计划。")
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InspirationSheet(notes: List<Note>, ready: Boolean, dismiss: () -> Unit, choose: (String) -> Unit,
                              add: () -> Unit, open: (Note) -> Unit) {
    val mine = "我的灵感"
    val categories = collections.keys.toList() + mine
    var filter by rememberSaveable { mutableStateOf(categories.first()) }
    var selectedTag by rememberSaveable { mutableStateOf("") }
    val ideas = remember(notes, selectedTag) { TaggedNotes(notes, NoteKind.IDEA, selectedTag) }
    val tabs = rememberLazyListState()
    val list = rememberLazyListState()
    LaunchedEffect(filter, selectedTag) {
        tabs.animateScrollToItem(categories.indexOf(filter))
        list.scrollToItem(0)
    }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = pageColor(), contentColor = ink(),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), dragHandle = null,
        scrimColor = Color.Black.copy(.26f)) {
        Column(Modifier.fillMaxHeight(.95f)) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                RoundAction(if (filter == mine) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (filter == mine) "查看推荐" else "查看我的灵感") {
                    filter = if (filter == mine) categories.first() else mine
                }
                Text("灵感", color = ink(), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                RoundAction(Icons.Outlined.Close, "关闭灵感", dismiss)
            }
            LazyRow(state = tabs, contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(categories) { label ->
                    val active = label == filter
                    Text(label, Modifier.clip(CircleShape).background(if (active) ink() else paper().copy(.7f))
                        .clickable { filter = label }.padding(16.dp, 10.dp), fontSize = 16.sp,
                        color = if (active) paper() else muted(), fontWeight = FontWeight.Medium)
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (filter == mine) {
                    if (ready) item { ActionLabel("＋  记下一个新想法", Modifier.fillMaxWidth(), click = add) }
                    if (ideas.tags.isNotEmpty()) item { NoteTags(ideas) { selectedTag = it } }
                    if (ideas.entries.isEmpty()) item { Text("你保存的想法会出现在这里。", Modifier.padding(12.dp), color = muted()) }
                    items(ideas.entries, key = { it.id }) { note ->
                        val description = note.tags.joinToString(" · ").ifEmpty { note.body.ifBlank { note.updated } }
                        IdeaRow(if (note.pinned) "📌" else "💡", note.title, description) { open(note) }
                    }
                } else {
                    collections.forEach { (label, rows) ->
                        if (filter == categories.first() || filter == label) {
                            if (filter != label) item {
                                Text(label, Modifier.padding(12.dp, 14.dp), fontSize = 12.sp, color = muted())
                            }
                            items(rows) { idea -> IdeaRow(idea.symbol, idea.title, idea.caption) { choose(idea.prompt) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IdeaRow(symbol: String, title: String, description: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(paper().copy(.72f))
        .clickable(onClick = onClick).heightIn(min = 74.dp).padding(end = 16.dp, top = 13.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(74.dp), contentAlignment = Alignment.Center) { Text(symbol, fontSize = 19.sp) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, color = ink(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(description, fontSize = 14.sp, lineHeight = 20.sp, color = muted().copy(.83f),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
