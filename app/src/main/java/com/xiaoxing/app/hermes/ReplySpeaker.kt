package com.xiaoxing.app.hermes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Locale

internal enum class Playback { IDLE, PREPARING, PLAYING, PAUSED }

@Composable
internal fun rememberReplySpeaker(): ReplySpeaker {
    val context = LocalContext.current.applicationContext
    val speaker = remember(context) { ReplySpeaker(context) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { speaker.stop() }
    DisposableEffect(speaker) { onDispose { speaker.close() } }
    return speaker
}

/** One foreground player. Only the voice preferences survive leaving the screen. */
internal class ReplySpeaker(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var automatic by mutableStateOf(prefs.getBoolean("speechAutomatic", false))
        private set
    var rate by mutableFloatStateOf(prefs.getFloat("speechRate", 1f))
        private set
    var voiceName by mutableStateOf(prefs.getString("speechVoice", "").orEmpty())
        private set
    var voices by mutableStateOf<List<Voice>>(emptyList())
        private set
    var ready by mutableStateOf(false)
        private set
    var playback by mutableStateOf(Playback.IDLE)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) pause() }, main).build()
    private var focused = false
    private var engine: TextToSpeech? = null
    private var defaultVoice: Voice? = null
    private var cursor: SpeechCursor? = null
    private var finished: (() -> Unit)? = null
    private var sequence = 0L
    private val timeout = Runnable { unavailable() }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String) {
            main.post {
                val current = cursor ?: return@post
                if (current.activate(id)) playback = Playback.PLAYING
            }
        }

        override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) {
            main.post { cursor?.range(id, start) }
        }

        override fun onDone(id: String) {
            main.post {
                val current = cursor ?: return@post
                if (!current.matches(id)) return@post
                if (current.advance(id)) speakNext()
                else {
                    val onDone = finished
                    stop()
                    onDone?.invoke()
                }
            }
        }

        @Deprecated("Required by UtteranceProgressListener")
        override fun onError(id: String) = onError(id, TextToSpeech.ERROR)

        override fun onError(id: String, errorCode: Int) {
            main.post { if (cursor?.matches(id) == true) fail("朗读失败，请检查系统语音包或更换音色。") }
        }

        override fun onStop(id: String, interrupted: Boolean) {
            main.post { if (cursor?.matches(id) == true) stop() }
        }
    }

    fun prepare() {
        if (engine != null) return
        error = null
        main.postDelayed(timeout, 15_000)
        try {
            // Some engines call the init listener before the constructor returns.
            val instance = ++sequence
            engine = TextToSpeech(context) { status ->
                main.post {
                    if (sequence != instance) return@post
                    main.removeCallbacks(timeout)
                    val tts = engine ?: return@post
                    if (status != TextToSpeech.SUCCESS || tts.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) {
                        unavailable()
                        return@post
                    }
                    tts.setAudioAttributes(attributes)
                    defaultVoice = tts.voice ?: tts.defaultVoice
                    val language = Locale.getDefault().language
                    voices = tts.voices.orEmpty().filterNot {
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features.orEmpty()
                    }.sortedWith(compareBy({ it.locale.language != language }, { it.locale.language != "zh" },
                        { it.isNetworkConnectionRequired }, { it.name }))
                    ready = true
                    if (cursor != null) start()
                }
            }
        } catch (_: RuntimeException) {
            unavailable()
        }
    }

    fun changeAutomatic(value: Boolean) {
        automatic = value
        prefs.edit { putBoolean("speechAutomatic", value) }
    }

    fun changeRate(value: Float) {
        stop()
        rate = value
        prefs.edit { putFloat("speechRate", value) }
    }

    fun changeVoice(name: String) {
        stop()
        voiceName = name
        prefs.edit { putString("speechVoice", name) }
    }

    fun read(text: String, onDone: (() -> Unit)? = null) {
        stop()
        if (text.isBlank()) return
        cursor = SpeechCursor(text.trim())
        finished = onDone
        playback = Playback.PREPARING
        if (ready) start() else prepare()
    }

    private fun start() {
        val tts = engine ?: return
        val voice = if (voiceName.isEmpty()) defaultVoice else voices.find { it.name == voiceName }
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS ||
            tts.setSpeechRate(rate) != TextToSpeech.SUCCESS
        ) {
            fail("当前音色不可用，请在「语音与朗读」中选择其他音色。")
            return
        }
        focused = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (focused) speakNext() else fail("暂时无法播放声音，请稍后重试。")
    }

    private fun speakNext() {
        val id = (++sequence).toString()
        val text = cursor?.begin(id) ?: return
        if (engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            fail("无法开始朗读，请检查系统语音服务。")
        }
    }

    fun pause() {
        if (!focused) return
        cursor?.pause()
        playback = Playback.PAUSED
        releaseAudio()
    }

    fun resume() {
        if (playback != Playback.PAUSED) return
        playback = Playback.PREPARING
        start()
    }

    private fun releaseAudio() {
        if (!focused) return
        focused = false
        engine?.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun stop() {
        cursor = null
        finished = null
        playback = Playback.IDLE
        error = null
        releaseAudio()
    }

    private fun fail(message: String) {
        stop()
        error = message
    }

    private fun unavailable() {
        close()
        error = "系统朗读服务不可用，请检查文字转语音引擎。"
    }

    fun close() {
        stop()
        sequence++
        main.removeCallbacks(timeout)
        engine?.shutdown()
        engine = null
        ready = false
        voices = emptyList()
        defaultVoice = null
    }
}
