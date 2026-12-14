package com.xiaoxing.app.hermes

import android.speech.tts.Voice
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiaoxing.app.ActionLabel
import com.xiaoxing.app.ink
import com.xiaoxing.app.muted
import com.xiaoxing.app.paper
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.SwitchPreference

@Composable
internal fun SpeechBar(speaker: ReplySpeaker, interrupt: (() -> Unit)? = null) {
    val state = speaker.playback
    val error = speaker.error
    if (state == Playback.IDLE && error == null) return
    Row(Modifier.fillMaxWidth().background(paper(), RoundedCornerShape(18.dp)).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (error == null) {
            Icon(Icons.Outlined.VolumeUp, null, tint = ink())
            Spacer(Modifier.width(8.dp))
        }
        Text(error ?: when (state) {
            Playback.PREPARING -> "准备朗读…"
            Playback.PAUSED -> "朗读已暂停"
            else -> "正在朗读"
        }, Modifier.weight(1f).padding(vertical = 8.dp), color = ink(), fontSize = 14.sp)
        if (state == Playback.PLAYING) ChatIcon(Icons.Outlined.Pause, "暂停朗读", onClick = speaker::pause)
        if (state == Playback.PAUSED) ChatIcon(Icons.Outlined.PlayArrow, "继续朗读", onClick = speaker::resume)
        if (interrupt != null && error == null) ChatIcon(Icons.Outlined.Mic, "打断并说话", onClick = interrupt)
        ChatIcon(Icons.Outlined.Close, if (error == null) "停止朗读" else "关闭朗读提示", onClick = speaker::stop)
    }
}

@Composable
internal fun SpeechSettingsPage(speaker: ReplySpeaker) {
    var choosing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(speaker) { speaker.prepare() }
    val selected = speaker.voices.find { it.name == speaker.voiceName }
    val description = when {
        speaker.voiceName.isEmpty() -> "系统默认"
        selected != null -> selected.displayName()
        speaker.ready -> "原音色不可用，请重新选择"
        else -> speaker.voiceName
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card { CardListGroup {
                item { SwitchPreference(title = "自动朗读新回复", checked = speaker.automatic,
                    onCheckedChange = speaker::changeAutomatic) }
            } }
            Text("仅在聊天页处于前台时朗读新回复。语音识别和在线音色可能使用网络。",
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = muted(), fontSize = 13.sp)
        }
        item { RemotePanel {
            Text("朗读语速", color = ink(), fontSize = 17.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (rate in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
                    FilterChip(selected = speaker.rate == rate, onClick = { speaker.changeRate(rate) },
                        label = { Text("${rate.toString().removeSuffix(".0")}×", color = ink()) })
                }
            }
            Text("音色", color = ink(), fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text(description, color = muted(), fontSize = 14.sp)
            if (speaker.ready) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionLabel(if (choosing) "收起音色" else "选择音色", Modifier.weight(1f)) {
                        choosing = !choosing
                        query = ""
                    }
                    ActionLabel("试听", Modifier.weight(1f), primary = true) {
                        speaker.read("你好，我是小星。这是你选择的朗读音色和语速。")
                    }
                }
                SpeechBar(speaker)
            } else if (speaker.error == null) {
                Text("正在读取系统音色…", color = muted(), fontSize = 14.sp)
            } else {
                Text(speaker.error.orEmpty(), color = ink(), fontSize = 14.sp)
                ActionLabel("重试", click = speaker::prepare)
            }
        } }
        if (choosing && speaker.ready) {
            item {
                RemoteField(query, { query = it }, "搜索语言或音色")
                VoiceOption("系统默认", speaker.voiceName.isEmpty()) {
                    speaker.changeVoice("")
                    choosing = false
                }
            }
            val matches = speaker.voices.filter { it.displayName().contains(query.trim(), ignoreCase = true) }
            if (matches.isEmpty()) item { Text("没有匹配的可用音色", color = muted()) }
            items(matches, key = { it.name }) { voice ->
                VoiceOption(voice.displayName(), speaker.voiceName == voice.name) {
                    speaker.changeVoice(voice.name)
                    choosing = false
                }
            }
        }
    }
}

private fun Voice.displayName(): String =
    "${locale.displayName} · $name · ${if (isNetworkConnectionRequired) "在线" else "本机"}"

@Composable
private fun VoiceOption(label: String, selected: Boolean, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(paper())
        .clickable(onClick = select).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = ink(), fontSize = 15.sp)
        if (selected) Icon(Icons.Outlined.Check, "当前音色", tint = ink())
    }
}
