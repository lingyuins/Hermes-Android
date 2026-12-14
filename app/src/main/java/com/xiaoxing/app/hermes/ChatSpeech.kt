package com.xiaoxing.app.hermes

import java.security.MessageDigest

/** Match a returning recognizer to its original editor without saving a second copy of the draft. */
internal fun HermesState.dictationKey(draft: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in listOf(active?.id.orEmpty(), active?.profile.orEmpty(), sessionId, draft)) {
        digest.update("${part.length}:".toByteArray())
        digest.update(part.toByteArray())
    }
    return java.util.Base64.getEncoder().encodeToString(digest.digest())
}

internal data class Dictation(val prefix: String, val words: String) {
    val text = prefix + words
}

internal fun HermesState.continuousDictationText(session: String?, dictation: Dictation): String? {
    if (session == null || active == null || !connected || sessionId != session || busy ||
        !taskSettled || "run_submission" !in features
    ) return null
    return dictation.text.trim().takeIf(String::isNotEmpty)
}

internal fun HermesState.recognizedDraft(
    key: String?, draft: String, replaceFrom: Int, results: List<String>?,
): Dictation? {
    if (key != dictationKey(draft) || replaceFrom !in 0..draft.length) return null
    val words = results?.firstOrNull { it.isNotBlank() } ?: return null
    return Dictation(draft.take(replaceFrom), words.trim())
}

internal data class LiveReply(val scope: ChatScope, val session: String, val text: String)

/** One admission can finish via both a stream and a history sync. Ignore replays and restored runs. */
internal class LiveReplyTracker {
    private var waiting: SentPrompt? = null

    fun update(before: HermesState, after: HermesState, replaying: Boolean): LiveReply? {
        val env = after.active
        if (replaying || env == null || !after.connected || before.active != env ||
            after.sessionId.isBlank() || before.sessionId != after.sessionId
        ) {
            waiting = null
            return null
        }
        if (after.runStatus == "submitting" && after.pending && !before.pending) {
            waiting = after.sentPrompt
        }
        val prompt = waiting ?: return null
        if (after.runStatus != "completed") {
            if (!RunPolicy.active(after.runStatus) || after.runStatus == "stopping") waiting = null
            return null
        }
        if (!after.taskSettled || after.streamGap) return null
        val text = after.output.ifBlank {
            // Some servers supply the final reply only in the refreshed transcript.
            val last = after.messages.lastOrNull() ?: return null
            if (last.title != "assistant" || last.id == prompt.previousRowId || last.body.isBlank()) return null
            last.body
        }
        waiting = null
        return LiveReply(ChatScope(env.id, env.profile), after.sessionId, text)
    }
}

/** Track offsets in UTF-16, the same units as TextToSpeech range callbacks. */
internal class SpeechCursor(private val text: String) {
    private var start = 0
    private var end = 0
    private var resumeAt = 0
    private var furthestPlayed = 0
    private var currentId: String? = null

    fun begin(id: String): String {
        currentId = id
        start = resumeAt
        furthestPlayed = 0
        // Short passages also bound how much a voice without timing callbacks has to repeat.
        end = minOf(text.length, start + 160)
        if (end < text.length) {
            if (text[end].isLowSurrogate()) end--
            val boundary = (end - 1 downTo start).firstOrNull { text[it] in breaks }
            if (boundary != null) end = boundary + 1
        }
        return text.substring(start, end)
    }

    fun range(id: String, offset: Int) {
        if (currentId != id || offset !in 0 until (end - start) || offset < furthestPlayed) return
        furthestPlayed = offset
        val position = start + offset
        if (position <= resumeAt || text[position].isLowSurrogate()) return
        val beginning = if (text[position] in breaks) position else {
            val boundary = (position - 1 downTo start).firstOrNull { text[it] in breaks }
            (boundary?.plus(1) ?: start).coerceAtLeast(resumeAt)
        }
        resumeAt = beginning
    }

    fun pause() { currentId = null }

    fun activate(id: String): Boolean {
        if (currentId != id) return false
        val position = (start + furthestPlayed).coerceAtMost(end)
        resumeAt = if (position >= end || text[position] in breaks) position
        else {
            val boundary = (position downTo start).firstOrNull { text[it] in breaks }
            (boundary?.plus(1) ?: start).coerceAtLeast(resumeAt)
        }
        return true
    }

    fun matches(id: String) = currentId == id

    fun advance(id: String): Boolean {
        if (!matches(id)) return false
        currentId = null
        resumeAt = end
        return end < text.length
    }

    companion object {
        private val breaks = "。！？；.!?;\n，, ".toCharArray()
    }
}
