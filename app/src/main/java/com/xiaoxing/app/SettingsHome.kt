package com.xiaoxing.app

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoxing.app.hermes.HermesState
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun SettingsHome(name: String, remote: HermesState, vm: AppViewModel, open: (String) -> Unit) {
    val context = LocalContext.current
    val theme by vm.theme.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(24.dp)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item {
            SettingsGroup("账号") {
                Setting(Icons.Outlined.PersonOutline, name, "本机资料") { open("account") }
            }
            Spacer(Modifier.height(16.dp))
            val colors = if (COUITheme.colorScheme.isDark) listOf(Color(0xff234257), Color(0xff253246))
                else listOf(Color(0xffceebf8), Color(0xffe8f5ff), Color(0xffd4eef9))
            Row(Modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(colors))
                .clickable { open("service") }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Hub, null, tint = ink(), modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text("配置 Hermes 服务", color = ink(), fontSize = 16.sp)
                    Text(when {
                        remote.connected -> "已连接 · ${remote.active?.name.orEmpty()}"
                        remote.active != null -> "未连接 · ${remote.active.name}"
                        else -> "本机运行或远端连接"
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = accent(), fontSize = 13.sp)
                }
                Text("去设置", Modifier.background(ink(), CircleShape).padding(15.dp, 8.dp),
                    color = paper(), fontSize = 14.sp)
            }
        }
        item {
            SettingsGroup("订阅") {
                Setting(Icons.Outlined.CreditCard, "订阅", "未接入账号服务") { open("subscription") }
                DividerLine()
                Setting(Icons.Outlined.Memory, "模型", remote.selectedModel.ifBlank { remote.localModels.model.ifBlank { "跟随 Hermes" } }) { open("model") }
                DividerLine()
                Setting(Icons.Outlined.BarChart, "用量", "近 30 天") { open("usage") }
            }
        }
        item {
            SettingsGroup("连接器") {
                Setting(Icons.Outlined.Widgets, "连接应用") { open("apps") }
                DividerLine()
                Setting(Icons.Outlined.Devices, "连接设备") { open("devices") }
                DividerLine()
                Setting(Icons.Outlined.Memory, "长期记忆服务") { open("memoryService") }
                DividerLine()
                Setting(Icons.Outlined.Extension, "技能") { open("skills") }
                DividerLine()
                Setting(Icons.Outlined.Forum, "连接聊天工具") { open("tools") }
            }
        }
        item {
            SettingsGroup("通用") {
                Setting(Icons.Outlined.Contrast, "外观", when (theme) {
                    "light" -> "浅色"; "dark" -> "深色"; else -> "跟随系统"
                }) { open("appearance") }
                DividerLine()
                Setting(Icons.Outlined.Notifications, "消息通知") {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                DividerLine()
                Setting(Icons.Outlined.BatterySaver, "后台服务与优化", remote.local.summary) { open("background") }
                DividerLine()
                Setting(Icons.Outlined.Link, "分享链接管理") { open("shares") }
            }
        }
        item {
            SettingsGroup("其他") {
                Setting(Icons.AutoMirrored.Outlined.Article, "诊断日志") { open("logs") }
                DividerLine()
                Setting(Icons.Outlined.Info, "关于小星", BuildConfig.VERSION_NAME) { open("about") }
                DividerLine()
                Setting(Icons.AutoMirrored.Outlined.HelpOutline, "联系支持") { open("support") }
            }
        }
    }
}

@Composable
private fun SettingsGroup(label: String, content: @Composable ColumnScope.() -> Unit) {
    Text(label, Modifier.padding(start = 16.dp, bottom = 8.dp), color = muted(), fontSize = 13.sp)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(paper().copy(.74f)), content = content)
}

@Composable private fun DividerLine() {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(ink().copy(.05f)))
}

@Composable
private fun Setting(icon: ImageVector, title: String, summary: String = "", click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 64.dp).padding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = ink())
        Text(title, Modifier.weight(1f), color = ink(), fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (summary.isNotBlank()) Text(summary, Modifier.weight(1.25f), textAlign = TextAlign.End, color = muted(),
            fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = muted().copy(.68f))
    }
}
