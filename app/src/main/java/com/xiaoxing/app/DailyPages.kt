package com.xiaoxing.app

import android.icu.util.Calendar
import android.icu.util.ChineseCalendar
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaoxing.app.data.Note
import com.xiaoxing.app.data.NoteKind
import com.xiaoxing.app.data.TaggedNotes
import com.xiaoxing.app.data.overdueTasks
import com.xiaoxing.app.data.postponedDate
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private val card = RoundedCornerShape(24.dp)
private val pagePadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 108.dp)

@Composable
internal fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(card).background(paper().copy(alpha = .76f))
        .border(1.dp, paper().copy(alpha = .36f), card).padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun ActionLabel(text: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(13.dp))
        .background(if (primary && enabled) Color(0xff009cde) else ink().copy(alpha = .07f))
        .clickable(enabled = enabled, onClick = click).heightIn(min = 42.dp).padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = if (!enabled) muted() else if (primary) Color.White else ink(), fontSize = 15.sp,
            fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun NoteTags(notes: TaggedNotes, select: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FilterChip(notes.selected.isEmpty(), { select("") }, label = { Text("全部") })
        }
        items(notes.tags) { tag ->
            FilterChip(notes.selected == tag, { select(tag) }, label = { Text(tag) })
        }
    }
}

@Composable
internal fun MemoryPage(notes: List<Note>, showHero: Boolean, hide: () -> Unit, add: () -> Unit,
                        importText: () -> Unit, apps: () -> Unit, chat: () -> Unit, open: (Note) -> Unit) {
    var selectedTag by rememberSaveable { mutableStateOf("") }
    val memories = remember(notes, selectedTag) { TaggedNotes(notes, NoteKind.MEMORY, selectedTag) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { HomeTitle("记忆", Icons.AutoMirrored.Outlined.NoteAdd, "添加记忆", add) }
        if (showHero) item {
            val shades = if (COUITheme.colorScheme.isDark) listOf(Color(0xff255c88), Color(0xff223b55))
                else listOf(Color(0xff62aff1), Color(0xffc8e3fa))
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(shades), card).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 36.dp), contentAlignment = Alignment.Center) {
                    Text("小星的记忆", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                    Box(Modifier.align(Alignment.CenterEnd).size(38.dp).clip(CircleShape).clickable(onClick = hide),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Close, "收起", Modifier.size(28.dp).background(Color.White.copy(.19f),
                            CircleShape).padding(5.dp), tint = Color.White)
                    }
                }
                Text("记下偏好和约定。导入的内容只保存在本机。", Modifier.padding(bottom = 5.dp),
                    fontSize = 12.sp, color = if (COUITheme.colorScheme.isDark) Color.White else Color(0xff153d60))
                MemoryAction(Icons.Outlined.UploadFile, Color(0xffebe6fb), "上传文件", importText)
                MemoryAction(Icons.Outlined.Route, Color(0xffe5f5e9), "管理 MCP 服务", apps)
                MemoryAction(Icons.Outlined.ChatBubbleOutline, Color(0xffe2effc), "和小星聊聊", chat)
                Spacer(Modifier.height(0.dp))
            }
        }
        if (memories.tags.isNotEmpty()) item { NoteTags(memories) { selectedTag = it } }
        if (memories.entries.isEmpty()) item {
            GlassCard {
                Crown()
                Text("我对你的了解", color = ink(), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text("从一件小事开始吧。比如，你喜欢怎样度过一个安静的早晨？", color = muted(), fontSize = 14.sp, lineHeight = 22.sp)
                ActionLabel("添加第一条记忆", Modifier.fillMaxWidth(), click = add)
            }
        }
        items(memories.entries, key = { it.id }) { note ->
            GlassCard(Modifier.clip(card).clickable { open(note) }) {
                Crown()
                if (note.pinned) Text("已置顶", color = accent(), fontSize = 12.sp)
                Text(note.title, color = ink(), fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (note.tags.isNotEmpty()) Text(note.tags.joinToString(" · "), color = accent(), fontSize = 13.sp)
                Text("更新于 ${note.updated}", color = muted(), fontSize = 12.sp)
                if (note.body.isNotEmpty()) {
                    Spacer(Modifier.fillMaxWidth().height(1.dp).background(ink().copy(.05f)))
                    Text(note.body, color = muted(), fontSize = 14.sp, lineHeight = 21.sp, maxLines = 10,
                        overflow = TextOverflow.Ellipsis)
                }
                Text("展开全文", color = accent(), fontSize = 14.sp)
            }
        }
        if (!showHero) item { ActionLabel("从文件导入记忆", Modifier.fillMaxWidth(), click = importText) }
    }
}

@Composable private fun Crown() {
    Canvas(Modifier.size(24.dp, 18.dp)) {
        drawPath(androidx.compose.ui.graphics.Path().apply {
            moveTo(0f, size.height * .2f); lineTo(size.width * .28f, size.height * .44f)
            lineTo(size.width * .5f, 0f); lineTo(size.width * .72f, size.height * .44f)
            lineTo(size.width, size.height * .2f); lineTo(size.width * .88f, size.height * .9f)
            lineTo(size.width * .12f, size.height * .9f); close()
        }, Color(0xfff8a052))
    }
}

@Composable
private fun MemoryAction(icon: ImageVector, shade: Color, title: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(paper().copy(.64f))
        .clickable(onClick = action).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(44.dp).background(Brush.verticalGradient(listOf(shade, paper().copy(.4f))),
            RoundedCornerShape(12.dp)).padding(11.dp), tint = Color(0xff2c3841))
        Text(title, Modifier.weight(1f), color = ink(), fontSize = 16.sp)
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = muted())
    }
}

private data class LunarDate(val month: String, val day: Int, val days: Int) {
    val label get() = month + when (day) {
        10 -> "初十"
        20 -> "二十"
        30 -> "三十"
        else -> listOf("初", "十", "廿")[day / 10] + "〇一二三四五六七八九"[day % 10]
    }
}

private fun lunarDate(date: LocalDate): LunarDate {
    val calendar = ChineseCalendar(android.icu.util.TimeZone.getTimeZone("Asia/Shanghai"))
    calendar.timeInMillis = date.atTime(12, 0).atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
    val month = (if (calendar.get(Calendar.IS_LEAP_MONTH) == 1) "闰" else "") +
        "正二三四五六七八九十冬腊"[calendar.get(Calendar.MONTH)] + "月"
    return LunarDate(month, calendar.get(Calendar.DAY_OF_MONTH), calendar.getActualMaximum(Calendar.DAY_OF_MONTH))
}

@Composable
internal fun TodayPage(notes: List<Note>, add: (String) -> Unit, toggle: (Note) -> Unit, open: (Note) -> Unit,
                       route: (String) -> Unit, ask: (String) -> Unit, reschedule: (Note) -> Unit) {
    val time by produceState(LocalDateTime.now()) {
        while (true) { value = LocalDateTime.now(); delay(30_000) }
    }
    val today = time.toLocalDate()
    var selectedDateValue by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var selectionFollowsToday by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(today) { if (selectionFollowsToday) selectedDateValue = today.toString() }
    val selectedDate = remember(selectedDateValue) { runCatching { LocalDate.parse(selectedDateValue) }.getOrDefault(today) }
    val index = selectedDate.dayOfWeek.value - 1
    val week = remember(selectedDate) { calendarWeek(selectedDate).map { it to lunarDate(it) } }
    val (day, lunar) = week[index]
    var all by rememberSaveable { mutableStateOf(false) }
    val tasks = remember(notes, day, all) { com.xiaoxing.app.data.tasksOn(notes, day, all) }
    val overdue = remember(notes, day, all, time) {
        if (!all && day == today) overdueTasks(notes, time) else emptyList()
    }
    val visibleTasks = remember(tasks, overdue) { tasks - overdue.toSet() }
    val done = tasks.count { it.done }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { HomeTitle("Today", Icons.Outlined.Tune, "管理定时任务") { route("jobs") } }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(today.format(DateTimeFormatter.ofPattern("M 月 d 日 · EEEE", Locale.CHINA)), color = muted(), fontSize = 13.sp)
                Text(when (time.hour) { in 5..11 -> "早间简报"; in 12..17 -> "午后简报"; else -> "晚间简报" },
                    color = ink(), fontSize = 15.sp)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().background(paper().copy(.66f), RoundedCornerShape(28.dp))
                .padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Checklist, null, tint = ink())
                Text((if (all) "全部" else shortDate(day)) + " · 已完成 $done / ${tasks.size}",
                    Modifier.weight(1f).padding(horizontal = 8.dp), fontSize = 14.sp, color = ink())
                Text(if (all) "按日" else "全部", Modifier.clickable { all = !all }.padding(8.dp), color = accent())
                Text("添加", Modifier.clip(CircleShape).background(Color(0xff009cde)).clickable { add(day.toString()) }
                    .padding(horizontal = 13.dp, vertical = 7.dp), fontSize = 14.sp, color = Color.White)
            }
        }
        item {
            GlassCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Icon(Icons.Outlined.ChevronLeft, "上一周", Modifier.clickable {
                        selectedDateValue = selectedDate.minusWeeks(1).toString()
                        selectionFollowsToday = false
                        all = false
                    }.padding(6.dp), tint = ink())
                    Text("${week.first().first.year} 年 · ${shortDate(week.first().first)} 至 ${shortDate(week.last().first)}",
                        modifier = Modifier.weight(1f), color = ink(), fontSize = 13.sp, textAlign = TextAlign.Center)
                    Icon(Icons.Outlined.ChevronRight, "下一周", Modifier.clickable {
                        selectedDateValue = selectedDate.plusWeeks(1).toString()
                        selectionFollowsToday = false
                        all = false
                    }.padding(6.dp), tint = ink())
                }
                if (day != today) ActionLabel("回到今天", Modifier.fillMaxWidth()) {
                    selectedDateValue = today.toString()
                    selectionFollowsToday = true
                    all = false
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val width = maxOf(41.dp * density.fontScale, (maxWidth - 24.dp) / 7)
                    val scroller = rememberScrollState()
                    LaunchedEffect(index, maxWidth) {
                        scroller.scrollTo(with(density) { ((width + 4.dp) * index - (maxWidth - width) / 2).roundToPx() }.coerceAtLeast(0))
                    }
                    Row(Modifier.horizontalScroll(scroller), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        week.forEachIndexed { position, (date, info) ->
                            val active = position == index
                            val highlight = if (COUITheme.colorScheme.isDark) Color(0xff75e5d1) else Color(0xff097b71)
                            val shape = RoundedCornerShape(6.dp)
                            Column(Modifier.width(width).clip(shape)
                                .background(if (active) Color(0x3339c6ad) else paper().copy(.75f))
                                .border(1.dp, if (active) Color(0xff58beaf) else ink().copy(.05f), shape)
                                .selectable(active) {
                                    selectedDateValue = date.toString()
                                    selectionFollowsToday = date == today
                                    all = false
                                }.padding(vertical = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("周${"一二三四五六日"[position]}", color = if (active) highlight else muted(), fontSize = 11.sp, lineHeight = 17.sp)
                                Text("${date.monthValue}/${date.dayOfMonth}", fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp, lineHeight = 19.sp, color = if (active) highlight else ink(), maxLines = 1)
                                Text(info.label, fontSize = 9.sp, lineHeight = 15.sp, color = if (active) highlight else muted(), maxLines = 1)
                                Text(if (date == today) "今天" else if (info.day == 1) "月首" else "·",
                                    fontSize = 9.sp, lineHeight = 15.sp, color = highlight)
                            }
                        }
                    }
                }
                Text("${day.monthValue} 月 ${day.dayOfMonth} 日是农历${lunar.label}，${lunar.month}共 ${lunar.days} 天。下个月从 ${shortDate(day.plusDays((lunar.days - lunar.day + 1).toLong()))} 开始。",
                    color = muted(), fontSize = 14.sp, lineHeight = 21.sp)
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionLabel("规划这一天", Modifier.weight(1.35f), true) {
                        ask("请帮我规划 $day 的日程，先问我这天有哪些必须完成的事。")
                    }
                    ActionLabel("问问 Today", Modifier.weight(1f)) { ask("关于 $day（农历${lunar.label}），我想了解") }
                }
            }
        }
        if (!all && notes.any { it.kind == NoteKind.TASK && it.dueDate.isBlank() }) item {
            ActionLabel("查看未设置日期的旧待办和全部安排", Modifier.fillMaxWidth()) { all = true }
        }
        if (overdue.isNotEmpty()) item {
            Text("逾期待办 · ${overdue.size} 项", color = Color(0xffb8472b), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        items(overdue, key = { it.id }) { note ->
            Row(Modifier.fillMaxWidth().clip(card).background(paper().copy(.78f)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.RadioButtonUnchecked, "标记完成", Modifier.size(48.dp).clip(CircleShape)
                    .clickable { toggle(note) }.padding(12.dp), tint = accent())
                Column(Modifier.weight(1f).clickable { open(note) }.padding(vertical = 4.dp)) {
                    Text(note.title, color = ink(), fontSize = 15.sp)
                    Text("${note.dueDate} ${note.dueTime}".trim(), color = muted(), fontSize = 12.sp)
                }
                ActionLabel(if (note.postponedDate(time) == today) "移到今天" else "延至明天") { reschedule(note) }
            }
        }
        if (overdue.isNotEmpty() && visibleTasks.isNotEmpty()) item {
            Text("今日安排", color = ink(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        items(visibleTasks, key = { it.id }) { note ->
            Row(Modifier.fillMaxWidth().clip(card).background(paper().copy(.78f)).clickable { open(note) }
                .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (note.done) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    if (note.done) "标记待完成" else "标记完成", Modifier.size(48.dp).clip(CircleShape)
                        .clickable { toggle(note) }.padding(12.dp), tint = accent())
                Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                    Text(if (all) "${note.dueDate.ifBlank { "未安排" }} · ${note.title}" else note.title,
                        color = if (note.done) muted() else ink(), fontSize = 16.sp)
                    if (note.dueTime.isNotBlank()) Text(note.dueTime, color = muted(), fontSize = 12.sp)
                }
                Icon(Icons.Outlined.ChevronRight, null, tint = muted())
            }
        }
        item {
            val start = day.minusDays((lunar.day - 1).toLong())
            GlassCard {
                Text("农历节律", color = accent(), fontSize = 12.sp)
                Text("${lunar.month}共 ${lunar.days} 天，${shortDate(day)} 是第 ${lunar.day} 天",
                    fontSize = 16.sp, color = ink(), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(ink().copy(.1f))) {
                    Spacer(Modifier.fillMaxHeight().fillMaxWidth(lunar.day.toFloat() / lunar.days)
                        .background(Brush.horizontalGradient(listOf(Color(0x6649c7c6), Color(0xff3fb6f2)))))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("初一", "初十", "二十", if (lunar.days == 30) "三十" else "廿九").forEach {
                        Text(it, fontSize = 12.sp, color = muted())
                    }
                }
                listOf("本月初一" to start, "本月最后一天" to start.plusDays(lunar.days - 1L),
                    "下月初一" to start.plusDays(lunar.days.toLong())).forEach { (label, date) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, fontSize = 13.sp, color = muted())
                        Text(date.toString(), fontSize = 13.sp, color = ink())
                    }
                }
            }
        }
        item {
            GlassCard {
                Text("Hermes 定时任务", color = ink(), fontSize = 17.sp)
                Text("本机待办可设置时间提醒。自动执行任务需要连接支持定时任务的 Hermes 服务。", color = muted(), fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionLabel("管理定时任务", Modifier.weight(1f)) { route("jobs") }
                    ActionLabel("运行环境", Modifier.weight(1f)) { route("service") }
                }
            }
        }
    }
}
