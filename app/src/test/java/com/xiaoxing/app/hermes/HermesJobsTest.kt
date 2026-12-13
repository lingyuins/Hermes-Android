package com.xiaoxing.app.hermes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesJobsTest {
    @Test fun parsesScheduleFieldsAndOptionalExecutionHistory() {
        val job = parseRemoteJobs(JSONObject("""{"jobs":[{"id":"job-1","name":"日报","schedule":"0 9 * * *","schedule_display":"每天 09:00","prompt":"整理日报","enabled":true,"next_run_at":"2026-12-14T09:00:00","last_run_at":"2026-12-13T09:00:00","last_status":"success"}]}""")).single()

        assertEquals("job-1", job.id)
        assertEquals("0 9 * * *", job.schedule)
        assertEquals("每天 09:00", job.scheduleDisplay)
        assertEquals("2026-12-14T09:00:00", job.nextRun)
        assertEquals("success", job.lastStatus)
    }

    @Test fun structuredSchedulesRemainEditableWithoutResubmittingUnaffectedFields() {
        val jobs = parseRemoteJobs(JSONObject("""{"items":[
            {"id":"a","schedule":{"kind":"cron","expr":"0 9 * * *","display":"每天 9 点"},"next_run_at":null},
            {"id":"b","schedule":{"kind":"interval","minutes":90}},
            {"id":"c","schedule":{"kind":"once","run_at":"2026-12-31T10:00:00+08:00"}}
        ]}"""))
        assertEquals(listOf("0 9 * * *", "every 90m", "2026-12-31T10:00:00+08:00"), jobs.map { it.schedule })
        assertEquals("每天 9 点", jobs.first().scheduleDisplay)
        assertEquals("", jobs.first().nextRun)
        val patch = jobs[1].copy(name = "间隔提醒").changesFrom(jobs[1])
        assertEquals(setOf("name"), patch.keys().asSequence().toSet())
        assertEquals("间隔提醒", patch.getString("name"))
    }

    @Test fun readsDashboardRunHistoryAndApiServerLastRunSummary() {
        val history = parseJobExecutions(JSONObject("""{"runs":[{"run_id":"r1","started_at":"09:00","completed_at":"09:01","status":"success","output":"完成"}]}"""))
        assertEquals(1, history.size)
        assertEquals("r1", history.single().id)
        assertEquals("完成", history.single().result)

        val summary = parseJobExecutions(JSONObject("""{"job":{"last_run_at":"09:00","last_status":"failed","last_error":"模型超时"}}"""))
        assertEquals("failed", summary.single().status)
        assertEquals("模型超时", summary.single().result)
        val row = parseJobExecutions(JSONObject("""{"runs":[{"started_at":1797210000.123,
            "ended_at":1797210030.1,"is_active":false,"preview":"定时执行摘要","status":null}]}""")).single()
        assertTrue(row.startedAt.startsWith("2026-12-"))
        assertTrue(row.finishedAt != row.startedAt)
        assertEquals("已结束", row.status)
        assertEquals("定时执行摘要", row.result)
        assertTrue(parseJobExecutions(JSONObject("""{"job":{"last_run_at":null,"last_status":null}}""")).isEmpty())
        assertTrue(parseJobExecutions(JSONObject()).isEmpty())
    }
}
