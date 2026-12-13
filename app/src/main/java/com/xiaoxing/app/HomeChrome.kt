package com.xiaoxing.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable internal fun pageColor() = if (COUITheme.colorScheme.isDark) Color(0xff121317) else Color(0xfff2f2f5)
@Composable internal fun paper() = if (COUITheme.colorScheme.isDark) Color(0xff292b32) else Color.White
@Composable internal fun ink() = if (COUITheme.colorScheme.isDark) Color(0xfff5f5f7) else Color(0xff292a2d)
@Composable internal fun muted() = if (COUITheme.colorScheme.isDark) Color(0xffbec3cc) else Color(0xff62656a)
@Composable internal fun accent() = if (COUITheme.colorScheme.isDark) Color(0xff70ceff) else Color(0xff057daf)
@Composable internal fun skyBrush() = if (COUITheme.colorScheme.isDark)
    Brush.verticalGradient(0f to Color(0xff162d45), .6f to Color(0xff1a1c26), 1f to Color(0xff382a27))
else Brush.verticalGradient(0f to Color(0xffadcdec), .59f to Color(0xffe4e9f3),
    .78f to Color(0xffefe7df), 1f to Color(0xffffdeba))

@Composable
internal fun RoundAction(icon: ImageVector, label: String, action: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp).background(paper(), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(23.dp), tint = ink())
        }
    }
}

@Composable
internal fun PageHeader(title: String, back: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 52.dp),
        contentAlignment = Alignment.CenterStart) {
        RoundAction(Icons.Outlined.ChevronLeft, "返回", back)
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 52.dp), color = ink(),
            fontWeight = FontWeight.Medium, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun HomeTitle(title: String, icon: ImageVector, label: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = ink(), fontSize = 33.sp, lineHeight = 40.sp)
        RoundAction(icon, label, action)
    }
}

@Composable
internal fun HomeDock(current: Tab, select: (Tab) -> Unit, ideas: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    val panel = Modifier.shadow(5.dp, shape, ambientColor = Color.Black.copy(.18f),
        spotColor = Color.Black.copy(.2f)).background(paper(), shape)
    val selected = if (COUITheme.colorScheme.isDark) Color(0xff41444c) else Color(0xfff0f0f0)
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).then(panel).padding(4.dp).selectableGroup()) {
                Tab.entries.forEach { tab ->
                    val active = current == tab
                    DockItem(tab.label, if (active) ink() else muted(), Modifier.weight(1f)
                        .clip(shape).background(if (active) selected else Color.Transparent)
                        .selectable(active, role = Role.Tab) { select(tab) }, tab)
                }
            }
            DockItem("灵感", ink(), Modifier.width(60.dp).fillMaxHeight().then(panel).clip(shape)
                .clickable(role = Role.Button, onClick = ideas), null)
        }
        Text("内容由 AI 生成，请注意核实", Modifier.padding(top = 5.dp, bottom = 3.dp),
            color = ink().copy(alpha = .51f), fontSize = 10.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun DockItem(label: String, tint: Color, modifier: Modifier, tab: Tab?) {
    Column(modifier.heightIn(min = 52.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        when (tab) {
            Tab.TODAY -> Icon(Icons.Outlined.Today, null, Modifier.size(25.dp), tint)
            Tab.MEMORY -> Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(23.dp), tint)
            else -> Canvas(Modifier.size(24.dp)) {
                scale(size.width / 24f, pivot = Offset.Zero) {
                    val line = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    if (tab == Tab.CHAT) {
                        drawPath(Path().apply {
                            moveTo(2f, 21f); lineTo(4f, 17f)
                            cubicTo(0f, 11f, 3f, 3f, 12f, 3f)
                            cubicTo(25f, 3f, 26f, 22f, 10f, 21f)
                            lineTo(7f, 20f); close()
                        }, tint, style = line)
                        for (x in listOf(7f,12f,17f)) drawCircle(tint, 1.05f, Offset(x, 12f))
                    } else {
                        drawPath(Path().apply {
                            moveTo(12f, 1f); quadraticTo(13f, 11f, 23f, 12f)
                            quadraticTo(13f, 13f, 12f, 23f); quadraticTo(11f, 13f, 1f, 12f)
                            quadraticTo(11f, 11f, 12f, 1f)
                        }, tint, style = line)
                    }
                }
            }
        }
        Text(label, color = tint, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1)
    }
}
