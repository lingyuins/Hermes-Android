package com.xiaoxing.app.hermes

/** Display-only echo. Never add a speculative message to the server transcript. */
data class SentPrompt(val text: String, val previousRowId: String?)

internal val HermesState.taskSettled: Boolean
    get() = approval == null && prompts.isEmpty() && RunPolicy.canSend(runStatus, pending)

internal val HermesState.canSwitchChat: Boolean
    get() = connected && !busy && taskSettled

internal val HermesState.canStopChat: Boolean
    get() = connected && !busy && "run_stop" in features && runStatus != "stopping" &&
        (runId.isNotBlank() || active?.protocol == ConnectionProtocol.DASHBOARD && runtimeSessionId.isNotBlank()) &&
        (RunPolicy.active(runStatus) || runStatus == "unknown" && active?.protocol == ConnectionProtocol.DASHBOARD)

internal fun List<RemoteRow>.matchingSessions(query: String): List<RemoteRow> {
    val term = query.trim()
    return if (term.isEmpty()) this else filter {
        it.title.contains(term, ignoreCase = true) || it.id.contains(term, ignoreCase = true)
    }
}

internal fun quotedDraft(current: String, body: String): String {
    val quote = body.trim()
    val formatted = if (quote.startsWith("> ")) quote else quote.lineSequence().joinToString("\n") { "> $it" }
    return if (current.isBlank()) "$formatted\n\n" else "$current\n\n$formatted\n\n"
}

internal data class ChatTail(val prompt: String?, val reply: String?)

internal fun HermesState.chatTail(): ChatTail {
    // The last message before send is an anchor, even for two identical questions in a row.
    val echo = sentPrompt
    val waiting = echo != null && messages.lastOrNull()?.id == echo.previousRowId
    val last = messages.lastOrNull()
    val synced = !waiting && last?.title == "assistant" && last.body == output
    return ChatTail(if (waiting) echo.text else null, output.takeUnless { it.isBlank() || synced })
}

internal fun HermesState.taskLabel(): String = when {
    prompts.any { it.kind == "clarify" } -> "等待你补充信息"
    prompts.isNotEmpty() || approval != null || runStatus == "waiting_for_approval" -> "等待你的确认"
    pending && !busy -> "发送结果待确认"
    runStatus == "submitting" -> "正在发送"
    runStatus == "queued" -> "正在排队"
    runStatus == "stopping" -> "正在停止"
    runStatus == "unknown" -> "任务结果待确认"
    runStatus == "failed" -> "任务失败"
    runStatus == "interrupted" -> "任务中断"
    runStatus == "cancelled" -> "已停止"
    runStatus == "completed" -> "已完成"
    !connected -> "等待重新连接"
    output.isNotEmpty() -> "正在回复"
    else -> "正在处理"
}
