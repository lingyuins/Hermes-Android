package com.xiaoxing.app.hermes

import org.json.JSONObject

private fun JSONObject.identifier(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }
private fun JSONObject.generation(): Long? = when (val value = opt("execution_generation")) {
    is Int -> value.toLong()
    is Long -> value
    null -> null
    else -> null
}?.takeIf { it >= 0 }

data class UnknownRun(val runId: String, val admissionId: String, val generation: Long) {
    fun body() = JSONObject().put("admission_id", admissionId).put("execution_generation", generation)
}

/** An authority prompt belongs to one execution, even if a later turn reuses its text. */
data class RunPrompt(
    val kind: String, val id: String, val generation: Long, val text: String,
    val choices: List<String>, val multiple: Boolean,
) {
    fun matches(payload: JSONObject) = payload.identifier("prompt_id") == id && payload.generation() == generation

    fun body(value: String): JSONObject {
        require(kind == "clarify" || kind == "approval" && value in listOf("once", "deny") && value in choices)
        require(kind != "approval" || value != "once" || text.isNotBlank())
        return JSONObject().put("request_id", id).put("execution_generation", generation)
            .put(if (kind == "approval") "choice" else "answer", value)
    }

    companion object {
        fun parse(data: JSONObject): RunPrompt? {
            val kind = data.identifier("kind") ?: return null
            if (kind != "approval" && kind != "clarify") return null
            val choices = data.optJSONArray("choices")
            val text = if (kind == "clarify") data.identifier("question") else
                data.identifier("command") ?: data.identifier("description")
            return RunPrompt(kind, data.identifier("prompt_id") ?: return null, data.generation() ?: return null,
                text.orEmpty(), (0 until (choices?.length() ?: 0)).mapNotNull { choices?.opt(it) as? String },
                data.optBoolean("multi_select"))
        }
    }
}

internal fun HermesState.withRunSnapshot(data: JSONObject): HermesState {
    val id = data.identifier("run_id")
    require(id == null || id == runId) { "任务编号不匹配，请重新获取状态" }
    val status = data.identifier("status") ?: "unknown"
    val admission = data.identifier("admission_id")
    val generation = data.generation()
    val unknown = if (data.identifier("status") == "unknown" && id == runId && id.isNotBlank() &&
        admission != null && generation != null) UnknownRun(id, admission, generation) else null
    val active = RunPolicy.active(status)
    val pendingControls = data.optJSONArray("pending_controls")
    val prompts = if (!active || pendingControls == null) emptyList() else
        (0 until pendingControls.length()).mapNotNull { i ->
            pendingControls.optJSONObject(i)?.let(RunPrompt::parse)
        }.filter { it.generation == generation }.distinctBy { it.id }
    return copy(runStatus = status, unknownRun = unknown, prompts = prompts,
        output = (data.opt("output") as? String)?.takeUnless { active && it.isEmpty() } ?: output,
        approval = if (active && pendingControls == null) data.optJSONObject("approval")?.toString() else null)
}

internal val HermesState.canResolveUnknown: Boolean
    get() = connected && active?.protocol == ConnectionProtocol.API_SERVER && !pending &&
        runStatus == "unknown" && unknownRun?.runId == runId && "run_unknown_resolution" in features
