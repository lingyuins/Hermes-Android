package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject

/** Maps server-owned transcript identities, never content, onto stable UI keys. */
object Transcript {
    fun rows(data: JSONArray, offset: Int = 0): List<RemoteRow> = buildList {
        for (index in 0 until data.length()) {
            val row = data.getJSONObject(index)
            if (row.optString("display_kind") == "hidden") continue
            val id = row.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString()
                ?: row.opt("row_id")?.takeUnless { it == JSONObject.NULL }?.toString()
                ?: "position:${offset + index}"
            val content = when {
                row.has("display_content") && !row.isNull("display_content") -> text(row.opt("display_content"))
                row.has("text") && !row.isNull("text") -> row.optString("text")
                else -> text(row.opt("content"))
            }
            add(RemoteRow(id, row.optString("role", "assistant"), content))
        }
    }

    fun text(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> (0 until value.length()).mapNotNull { index ->
            value.optJSONObject(index)?.takeIf { it.optString("type", "text") == "text" }?.optString("text")
        }.joinToString("\n")
        else -> ""
    }
}

/** Session and replay identities are independent from API Server run IDs. */
object DashboardEvents {
    fun apply(state: HermesState, type: String, envelope: JSONObject): HermesState {
        val payload = envelope.optJSONObject("payload") ?: envelope
        val session = envelope.optString("session_id", payload.optString("session_id"))
        if (session.isNotBlank() && session != state.runtimeSessionId && session != state.sessionId) return state
        val seq = envelope.optLong("seq", -1)
        if (seq >= 0 && seq <= state.lastSeq) return state
        val next = state.copy(lastSeq = if (seq >= 0) seq else state.lastSeq)
        return when (type) {
            "message.start" -> {
                val turn = payload.optString("turn_id")
                if (turn.isNotBlank() && turn == next.streamTurn) next
                else next.copy(runStatus = "running", output = "", events = emptyList(), streamTurn = turn, streamGap = false, pending = false)
            }
            "message.delta", "message.token" -> {
                if (next.streamGap || next.runStatus == "completed") return next
                val text = payload.optString("text")
                val turn = payload.optString("turn_id")
                if (next.streamTurn.isNotBlank() && turn.isNotBlank() && turn != next.streamTurn) return next
                val stamp = "$turn:${payload.optString("segment")}"
                val offset = payload.optInt("offset", -1)
                val previous = next.segmentOffsets[stamp] ?: 0
                when {
                    offset > previous -> next.copy(streamGap = true, error = "回复事件有缺口，暂停拼接；正在等待服务端完整回复，可恢复原会话。")
                    offset >= 0 && offset + text.length <= previous -> next
                    else -> {
                        val tail = if (offset >= 0) text.substring((previous - offset).coerceAtLeast(0)) else text
                        next.copy(output = next.output + tail,
                            segmentOffsets = if (offset >= 0) (next.segmentOffsets + (stamp to offset + text.length)).toList().takeLast(100).toMap() else next.segmentOffsets,
                            pending = false)
                    }
                }
            }
            "message.complete" -> next.copy(output = payload.optString("text", next.output), streamGap = false,
                runStatus = if (payload.optBoolean("paused")) "waiting_for_approval" else "completed", pending = false)
            "message.done" -> if (next.approval != null || next.runStatus == "waiting_for_approval") next else next.copy(runStatus = "completed", pending = false)
            "tool.start", "tool.complete", "tool.progress", "subagent.start", "subagent.complete" ->
                next.copy(events = (next.events + "$type · ${payload.optString("name", payload.optString("text"))}").takeLast(50))
            "request.cancel" -> {
                val current = next.approval?.let(::JSONObject)
                if (current?.optString("rpc_id") == payload.optString("id")) next.copy(approval = null) else next
            }
            else -> next
        }
    }

    fun approval(frame: JSONObject): String {
        val payload = JSONObject(frame.getJSONObject("params").toString())
        payload.put("rpc_id", frame.getString("id"))
        if (!payload.has("choices")) payload.put("choices", JSONArray().put("once").put("deny"))
        return payload.toString()
    }
}
