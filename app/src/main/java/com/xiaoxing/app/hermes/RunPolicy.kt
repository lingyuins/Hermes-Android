package com.xiaoxing.app.hermes

import org.json.JSONObject

/** Persisted run state is authoritative; unrecognised outcomes never permit a new admission. */
object RunPolicy {
    private val terminal = setOf("completed", "failed", "cancelled", "interrupted")
    fun active(status: String): Boolean = status.isNotBlank() && status !in terminal && status != "unknown"
    fun canSend(status: String, pending: Boolean): Boolean = !pending && (status.isBlank() || status in terminal)
    fun applyEvent(current: HermesState, event: String, payload: JSONObject): HermesState {
        if (payload.has("run_id") && payload.optString("run_id") != current.runId) return current
        val seq = payload.optLong("seq", -1)
        if(seq >= 0 && seq <= current.lastSeq) return current
        val next = current.copy(lastSeq = if(seq >= 0) seq else current.lastSeq)
        return when(event) {
            "message.delta", "assistant.delta" -> next.copy(output = next.output + payload.optString("delta", payload.optString("text")))
            "tool.started", "tool.completed", "tool.failed", "message.interim", "subagent.start", "subagent.complete" -> next.copy(events = (next.events + "$event · ${payload.optString("tool", payload.optString("text"))}").takeLast(50))
            "approval.request", "clarify.request" -> {
                val prompt = RunPrompt.parse(payload)
                when {
                    prompt != null && event == "${prompt.kind}.request" ->
                        next.copy(prompts = next.prompts.filterNot { it.id == prompt.id } + prompt)
                    event == "approval.request" && !payload.has("prompt_id") ->
                        next.copy(approval = payload.toString(), runStatus = "waiting_for_approval")
                    else -> next
                }
            }
            "approval.settled", "clarify.settled" -> {
                val remaining = next.prompts.filterNot { event == "${it.kind}.settled" && it.matches(payload) }
                next.copy(prompts = remaining, runStatus = if (remaining.size < next.prompts.size &&
                    next.runStatus == "waiting_for_approval" && remaining.none { it.kind == "approval" }) "running" else next.runStatus)
            }
            "approval.responded" -> next.copy(approval = null, runStatus = "running")
            // Only an authenticated GET of the run settles its status; EOF is never success.
            else -> next
        }
    }
}
