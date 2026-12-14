package com.xiaoxing.app.hermes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoxing.app.ink
import com.xiaoxing.app.muted
import com.xiaoxing.app.paper
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first

private val tokenFormat = NumberFormat.getIntegerInstance(Locale.getDefault())
private val moneyFormat = NumberFormat.getCurrencyInstance(Locale.US)
private val dayFormat = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)

@Composable
internal fun UsagePage(vm: HermesViewModel, connect: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val env = state.active
    var days by remember(env?.id, env?.profile) { mutableIntStateOf(30) }
    val report = state.usage?.takeIf {
        it.environmentId == env?.id && it.profile == env.profile && it.days == days
    }

    LaunchedEffect(env, state.connected, days) {
        val ready = vm.state.first { !it.busy }
        if (ready.active == env && ready.connected && env?.protocol == ConnectionProtocol.DASHBOARD) {
            vm.dashboardUsage(days)
        }
    }

    if (env == null || env.protocol != ConnectionProtocol.DASHBOARD || !state.connected) {
        Column(Modifier.padding(16.dp)) { RemotePanel {
            Text("用量统计需要已连接的 Hermes Dashboard。")
            TextButton(text = "运行环境", onClick = connect)
        } }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel {
            Text("${env.baseUrl} · ${env.profile}", fontSize = 14.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(7, 30, 90).forEach { period ->
                    FilterChip(selected = days == period, onClick = { days = period }, enabled = !state.busy,
                        label = { Text("近 $period 天") })
                }
                TextButton(text = if (state.busy) "正在刷新…" else "刷新统计",
                    enabled = !state.busy, onClick = { vm.dashboardUsage(days, refresh = true) })
            }
            if (report != null) {
                Text("统计期 · 最近 $days 天" + report.latestDay.takeIf(String::isNotBlank)?.let { " · 更新至 $it" }.orEmpty(),
                    color = muted(), fontSize = 13.sp)
            }
            state.error?.let { Text(it) }
        } }

        if (report == null) {
            item { RemotePanel {
                Text(if (state.busy) "正在读取 Dashboard 统计…" else "此 Profile 尚无用量数据，或服务端暂未返回统计结果。")
            } }
            return@LazyColumn
        }

        item { RemotePanel {
            Text("会话 ${count(report.sessions)}  ·  API 调用 ${count(report.apiCalls)}", fontSize = 18.sp)
            Text("输入 ${count(report.input)}  ·  输出 ${count(report.output)}", fontSize = 16.sp)
            Text("缓存读取 ${count(report.cached)}  ·  推理 ${count(report.reasoning)}", color = muted(), fontSize = 14.sp)
            Text("预估费用 ${money(report.estimatedUsd)} USD  ·  服务端报告的实际费用 ${money(report.actualUsd)} USD",
                color = muted(), fontSize = 14.sp)
            Text("用量与费用均来自当前 Dashboard 的本地会话统计。实际账单可能受服务商价格和计费规则影响。",
                color = muted(), fontSize = 13.sp)
        } }

        item { DailyUsageCard(report.daily) }
        items(report.daily.asReversed(), key = { "day:${it.day}" }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(row.day.toLocalDay(), color = ink(), fontSize = 13.sp)
                Text("${count(row.input)} 入 · ${count(row.output)} 出 · ${count(row.sessions)} 会话",
                    color = muted(), fontSize = 12.sp)
            }
        }

        item { RemotePanel {
            Text("模型用量", fontSize = 19.sp)
            if (report.models.isEmpty()) Text("当前时段没有模型用量记录。", color = muted())
        } }
        items(report.models, key = { "model:${it.name}" }) { model -> RemotePanel {
            Text(model.name, fontSize = 16.sp)
            Text("输入 ${count(model.input)}  ·  输出 ${count(model.output)}", color = muted(), fontSize = 14.sp)
            Text("会话 ${count(model.sessions)}  ·  API 调用 ${count(model.apiCalls)}  ·  预估 ${money(model.estimatedUsd)} USD",
                color = muted(), fontSize = 13.sp)
        } }

        item { RemotePanel {
            Text("技能使用", fontSize = 19.sp)
            if (report.skills.isEmpty()) Text("当前时段没有技能使用记录。", color = muted())
        } }
        items(report.skills, key = { "skill:${it.name}" }) { skill -> RemotePanel {
            Text(skill.name, fontSize = 16.sp)
            Text("查看 ${count(skill.views)} 次  ·  管理 ${count(skill.edits)} 次  ·  合计 ${count(skill.actions)} 次",
                color = muted(), fontSize = 14.sp)
        } }
    }
}

@Composable
private fun DailyUsageCard(daily: List<UsageDaily>) {
    RemotePanel {
        Text("每日 Token 用量", fontSize = 19.sp)
        if (daily.isEmpty()) {
            Text("当前时段没有每日用量记录。", color = muted())
            return@RemotePanel
        }
        val color = COUITheme.colorScheme.primary
        val secondary = COUITheme.colorScheme.labelSecondary
        val maximum = (daily.maxOfOrNull { it.input + it.output } ?: 0L).coerceAtLeast(1L).toFloat()
        Canvas(Modifier.fillMaxWidth().height(148.dp)
            .semantics { contentDescription = "每日输入和输出 Token 用量图，共 ${daily.size} 天" }) {
            val slot = size.width / daily.size
            val bar = (slot * .62f).coerceAtMost(12.dp.toPx())
            val bottom = size.height - 8.dp.toPx()
            daily.forEachIndexed { index, row ->
                val x = slot * index + (slot - bar) / 2f
                val inputHeight = (bottom - 4.dp.toPx()) * (row.input.toFloat() / maximum)
                val outputHeight = (bottom - 4.dp.toPx()) * (row.output.toFloat() / maximum)
                drawRect(secondary, Offset(x, bottom - inputHeight), Size(bar, inputHeight))
                drawRect(color, Offset(x, bottom - inputHeight - outputHeight), Size(bar, outputHeight))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(daily.first().day.toLocalDay(), color = muted(), fontSize = 12.sp)
            Text("输入", color = COUITheme.colorScheme.labelSecondary, fontSize = 12.sp)
            Text("输出", color = COUITheme.colorScheme.primary, fontSize = 12.sp)
            Text(daily.last().day.toLocalDay(), color = muted(), fontSize = 12.sp)
        }
    }
}

private fun count(value: Long) = tokenFormat.format(value.coerceAtLeast(0L))
private fun money(value: Double) = moneyFormat.format(value.coerceAtLeast(0.0))
private fun String.toLocalDay() = runCatching {
    LocalDate.parse(this).format(dayFormat)
}.getOrDefault(this)
