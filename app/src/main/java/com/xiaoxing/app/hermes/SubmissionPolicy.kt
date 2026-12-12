package com.xiaoxing.app.hermes

import org.json.JSONObject
import java.security.MessageDigest

/** A retry is another POST. Both admissions must share a durable key namespace and time window. */
internal object SubmissionPolicy {
    fun rejected(code: Int) = code in setOf(400, 401, 403, 404, 405, 413, 415, 422)

    fun retention(capabilities: JSONObject): Long {
        val spec = capabilities.optJSONObject("features")?.optJSONObject("runs_idempotency") ?: return 0
        if (!spec.optBoolean("supported") || !spec.optBoolean("durable")) return 0
        return spec.optLong("retention_seconds", 0).coerceIn(0L, 86400L) * 1000
    }

    fun identity(env: Environment, token: String): String {
        val scope = listOf(env.id, env.baseUrl, env.profile, token).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun record(retention: Long, scope: String, wall: Long, elapsed: Long): JSONObject =
        JSONObject().put("retention", retention).put("scope", scope).put("wall", wall).put("elapsed", elapsed)

    fun canReplay(record: JSONObject?, currentRetention: Long, scope: String, wall: Long, elapsed: Long): Boolean {
        if (record == null || scope.isEmpty() || record.optString("scope") != scope) return false
        val start = record.optLong("wall", -1)
        val uptime = record.optLong("elapsed", -1)
        if (start <= 0 || uptime < 0 || wall < start || elapsed < uptime) return false
        val age = wall - start
        val monotonicAge = elapsed - uptime
        val limit = minOf(record.optLong("retention", 0), currentRetention, 86400000L)
        // Fail closed after a reboot/clock adjustment and leave time for request delivery.
        return limit > 60_000 && kotlin.math.abs(age - monotonicAge) <= 5000 &&
            maxOf(age, monotonicAge) < limit - 60_000
    }
}
