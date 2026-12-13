package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class RemoteJob(
    val id: String,
    val name: String,
    val schedule: String,
    val scheduleDisplay: String,
    val prompt: String,
    val enabled: Boolean,
    val nextRun: String,
    val lastRun: String,
    val lastStatus: String,
    val lastResult: String,
)

data class JobExecution(
    val id: String,
    val startedAt: String,
    val finishedAt: String,
    val status: String,
    val result: String,
)

private fun JSONObject.text(vararg fields: String): String =
    fields.firstNotNullOfOrNull { field -> (opt(field) as? String)?.takeIf { it.isNotBlank() } }.orEmpty()

private fun JSONObject.scheduleExpression(): String {
    val schedule = optJSONObject("schedule") ?: return text("schedule", "cron")
    return when (schedule.text("kind")) {
        "interval" -> schedule.optLong("minutes").takeIf { it > 0 }?.let { "every ${it}m" }.orEmpty()
        "once" -> schedule.text("run_at")
        else -> schedule.text("expr")
    }
}

internal fun parseRemoteJobs(response: JSONObject, emptyOnMissing: Boolean = false): List<RemoteJob> {
    // Both clients wrap top-level arrays in "items". API Server uses {"jobs": [...]}.
    val array = (response.opt("jobs") as? JSONArray) ?: (response.opt("items") as? JSONArray)
        ?: (response.opt("data") as? JSONArray) ?: response.opt("items")?.let { value ->
            if (value == JSONObject.NULL) JSONArray() else null
        } ?: if (emptyOnMissing) JSONArray() else error("服务端没有返回定时任务列表")
    return List(array.length()) { index ->
        val row = array.getJSONObject(index)
        RemoteJob(
            id = row.getString("id"),
            name = row.text("name"),
            schedule = row.scheduleExpression(),
            scheduleDisplay = row.text("schedule_display").ifBlank { row.optJSONObject("schedule")?.text("display").orEmpty() },
            prompt = row.text("prompt"),
            enabled = row.optBoolean("enabled"),
            nextRun = row.text("next_run_at"),
            lastRun = row.text("last_run_at", "last_run"),
            lastStatus = row.text("last_status"),
            lastResult = row.text("last_result", "last_error", "last_delivery_error"),
        )
    }
}

internal fun RemoteJob.changesFrom(original: RemoteJob): JSONObject = JSONObject().apply {
    require(id == original.id)
    if (name != original.name) put("name", name.trim())
    if (prompt != original.prompt) put("prompt", prompt)
    // Resubmitting an unchanged schedule can reset an interval or a one-shot job.
    if (schedule != original.schedule) {
        require(schedule.isNotBlank()) { "请填写时间表达式" }
        put("schedule", schedule.trim())
    }
    require(length() > 0) { "请先修改任务内容" }
}

internal fun parseJobExecutions(response: JSONObject): List<JobExecution> {
    val job = response.optJSONObject("job") ?: response
    val rows = response.optJSONArray("runs") ?: response.optJSONArray("items") ?: response.optJSONArray("history")
        ?: response.optJSONArray("executions") ?: job.optJSONArray("runs")
        ?: job.optJSONArray("history") ?: job.optJSONArray("executions")
    if (rows != null) return List(rows.length()) { index -> execution(rows.getJSONObject(index)) }

    val lastRun = job.text("last_run_at", "last_run")
    val status = job.text("last_status")
    val result = job.text("last_result", "last_error", "last_delivery_error")
    return if (lastRun.isBlank() && status.isBlank() && result.isBlank()) emptyList()
    else listOf(JobExecution(job.text("last_run_id"), lastRun, "", status, result))
}

private fun JSONObject.time(vararg fields: String): String {
    for (field in fields) {
        when (val value = opt(field)) {
            is String -> if (value.isNotBlank()) return value
            is Number -> return Instant.ofEpochMilli((value.toDouble() * 1000).toLong())
                .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX"))
        }
    }
    return ""
}

private fun execution(row: JSONObject) = JobExecution(
    id = row.text("id", "run_id", "session_id"),
    startedAt = row.time("started_at", "created_at"),
    finishedAt = row.time("ended_at", "finished_at", "completed_at"),
    status = row.text("status", "state").ifBlank {
        when {
            row.optBoolean("is_active") -> "执行中"
            !row.isNull("ended_at") -> "已结束"
            else -> "状态未提供"
        }
    },
    result = row.text("result", "output", "error", "preview", "title"),
)
