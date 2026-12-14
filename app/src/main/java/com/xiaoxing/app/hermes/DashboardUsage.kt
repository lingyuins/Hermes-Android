package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject

data class UsageDaily(
    val day: String,
    val input: Long,
    val output: Long,
    val cached: Long,
    val reasoning: Long,
    val sessions: Long,
    val apiCalls: Long,
    val estimatedUsd: Double,
    val actualUsd: Double,
)

data class UsageModel(
    val name: String,
    val input: Long,
    val output: Long,
    val sessions: Long,
    val apiCalls: Long,
    val estimatedUsd: Double,
)

data class UsageSkill(val name: String, val views: Long, val edits: Long) {
    val actions: Long get() = views + edits
}

data class DashboardUsageReport(
    val environmentId: String,
    val profile: String,
    val days: Int,
    val input: Long,
    val output: Long,
    val cached: Long,
    val reasoning: Long,
    val sessions: Long,
    val apiCalls: Long,
    val estimatedUsd: Double,
    val actualUsd: Double,
    val daily: List<UsageDaily>,
    val models: List<UsageModel>,
    val skills: List<UsageSkill>,
    val latestDay: String,
)

internal object DashboardUsage {
    private const val PATH = "api/analytics/usage"

    fun load(client: DashboardClient, environmentId: String, profile: String, days: Int): DashboardUsageReport {
        require(days in setOf(7, 30, 90)) { "请选择 7、30 或 90 天" }
        val json = client.request("GET", "$PATH?days=$days")
        return parse(json, environmentId, profile, days)
    }

    fun parse(json: JSONObject, environmentId: String, profile: String, days: Int): DashboardUsageReport {
        require(days in setOf(7, 30, 90))
        val totals = json.optJSONObject("totals") ?: JSONObject()
        val dailyRows = json.optJSONArray("daily") ?: JSONArray()
        val daily = List(dailyRows.length()) { dailyRows.getJSONObject(it) }.mapNotNull { row ->
            row.text("day").takeIf(String::isNotBlank)?.let { day ->
                UsageDaily(day, row.long("input_tokens"), row.long("output_tokens"),
                    row.long("cache_read_tokens"), row.long("reasoning_tokens"),
                    row.long("sessions"), row.long("api_calls"), row.double("estimated_cost"),
                    row.double("actual_cost"))
            }
        }.sortedBy { it.day }
        val modelRows = json.optJSONArray("by_model") ?: JSONArray()
        val models = List(modelRows.length()) { modelRows.getJSONObject(it) }
            .mapNotNull { row -> row.text("model").takeIf(String::isNotBlank)?.let { name ->
                UsageModel(name, row.long("input_tokens"), row.long("output_tokens"), row.long("sessions"),
                    row.long("api_calls"), row.double("estimated_cost"))
            } }.sortedByDescending { it.input + it.output }
        val skillRows = json.optJSONObject("skills")?.optJSONArray("top_skills") ?: JSONArray()
        val skills = List(skillRows.length()) { skillRows.getJSONObject(it) }
            .mapNotNull { row -> row.text("skill").takeIf(String::isNotBlank)?.let { name ->
                UsageSkill(name, row.long("view_count"), row.long("manage_count"))
            } }.sortedByDescending { it.actions }
        return DashboardUsageReport(environmentId, profile, days,
            totals.long("total_input"), totals.long("total_output"), totals.long("total_cache_read"),
            totals.long("total_reasoning"), totals.long("total_sessions"), totals.long("total_api_calls"),
            totals.double("total_estimated_cost"), totals.double("total_actual_cost"),
            daily, models, skills, daily.lastOrNull()?.day.orEmpty())
    }

    private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim().orEmpty()
    private fun JSONObject.long(key: String) = (opt(key) as? Number)?.toLong() ?: 0L
    private fun JSONObject.double(key: String) = (opt(key) as? Number)?.toDouble() ?: 0.0
}
