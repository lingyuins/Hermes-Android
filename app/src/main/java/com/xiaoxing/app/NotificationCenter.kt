package com.xiaoxing.app

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.xiaoxing.app.data.LocalNotebook
import com.xiaoxing.app.data.Note
import com.xiaoxing.app.data.reminderTime
import com.xiaoxing.app.hermes.HermesState
import com.xiaoxing.app.hermes.RunPolicy
import java.time.ZoneId

internal object NotificationCenter {
    const val EXTRA_TASK_ID = "com.xiaoxing.app.reminder.TASK_ID"
    const val ACTION_OPEN = "com.xiaoxing.app.notification.OPEN"
    const val CHANNEL_REMINDERS = "task-reminders"
    const val CHANNEL_ACTIVITY = "hermes-activity"
    const val CHANNEL_RUNTIME = "runtime-alerts"

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_REMINDERS, "待办提醒", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "本机待办到达安排时间时提醒" },
            NotificationChannel(CHANNEL_ACTIVITY, "Hermes 任务通知", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Hermes 回复完成或需要你处理时通知" },
            NotificationChannel(CHANNEL_RUNTIME, "本机服务异常", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "本机 Hermes 网关异常退出时通知" },
        ))
    }

    fun canPost(context: Context, channel: String? = null): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return manager.areNotificationsEnabled() && (channel == null ||
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    internal fun taskTarget(id: String): Uri = "xiaoxing://task".toUri().buildUpon().appendPath(id).build()

    internal fun chatTarget(environmentId: String, profile: String, sessionId: String): Uri =
        "xiaoxing://chat".toUri().buildUpon().appendPath(environmentId).appendPath(profile)
            .appendPath(sessionId).build()

    fun reminder(context: Context, note: Note) =
        post(context, CHANNEL_REMINDERS, taskTarget(note.id), "待办时间到了", "打开小星查看这项安排")

    fun clearReminder(context: Context, id: String) {
        context.getSystemService(NotificationManager::class.java).cancel(taskTarget(id).toString(), 0)
    }

    fun chatChanged(context: Context, before: HermesState, after: HermesState) {
        val env = after.active ?: return
        if (before.active != env || after.sessionId.isBlank() || before.sessionId != after.sessionId) return
        if (before.approval == after.approval && before.prompts == after.prompts && before.runStatus == after.runStatus) return
        val target = chatTarget(env.id, env.profile, after.sessionId)
        val newRequest = after.approval != null && after.approval != before.approval || after.prompts.any { prompt ->
            before.prompts.none { it.id == prompt.id && it.generation == prompt.generation }
        }
        val finished = RunPolicy.active(before.runStatus) && after.runStatus in setOf("completed", "failed", "interrupted")
        if ((before.approval != null || before.prompts.isNotEmpty()) && after.approval == null && after.prompts.isEmpty()) {
            context.getSystemService(NotificationManager::class.java).cancel(target.toString(), 0)
        }
        if (isForeground()) return
        when {
            newRequest -> post(context, CHANNEL_ACTIVITY, target, "Hermes 等待你的确认", "打开小星查看聊天中的审批或补充问题")
            finished && after.runStatus == "completed" -> post(context, CHANNEL_ACTIVITY, target, "Hermes 回复已完成", "打开小星查看新的回复")
            finished -> post(context, CHANNEL_ACTIVITY, target, "Hermes 任务需要处理", "打开小星查看任务状态和处理选项")
        }
    }

    fun runtimeFailed(context: Context) {
        if (isForeground()) return
        post(context, CHANNEL_RUNTIME, "xiaoxing://runtime".toUri(), "本机 Hermes 服务异常", "打开小星查看运行状态和诊断日志")
    }

    fun openIntent(context: Context, target: Uri): Intent = Intent(context, MainActivity::class.java)
        .setAction(ACTION_OPEN).setData(target)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun post(context: Context, channel: String, target: Uri, title: String, text: String) {
        if (!canPost(context, channel)) return
        try {
            createChannels(context)
            val pendingIntent = PendingIntent.getActivity(context, 0, openIntent(context, target),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(target.toString(), 0, notification)
        } catch (e: SecurityException) {
            // Permission can be revoked between checking the channel and posting.
            android.util.Log.w("NotificationCenter", "通知权限已变更")
        }
    }

    private fun isForeground(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}

internal object TaskReminderScheduler {
    private const val ACTION_REMIND = "com.xiaoxing.app.reminder.SHOW"

    internal fun reminderAt(note: Note): Long? = note.reminderTime()?.let { time ->
        time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    internal fun matchesCurrentReminder(note: Note, expectedTime: Long): Boolean =
        reminderAt(note) == expectedTime

    private fun reminders(notes: List<Note>): Map<String, Long> = buildMap {
        for (note in notes) {
            put(note.id, reminderAt(note) ?: continue)
        }
    }

    @Synchronized
    fun sync(context: Context, before: List<Note>, after: List<Note>): Boolean {
        val previous = reminders(before)
        val next = reminders(after)
        var success = true
        for (id in previous.keys + next.keys) {
            if (previous[id] == next[id]) continue
            val at = next[id]
            try {
                if (id in previous) {
                    pendingIntent(context, id)?.let { pending ->
                        context.getSystemService(AlarmManager::class.java).cancel(pending)
                        pending.cancel()
                    }
                    NotificationCenter.clearReminder(context, id)
                }
                if (at != null && at > System.currentTimeMillis()) schedule(context, id, at)
            } catch (e: RuntimeException) {
                android.util.Log.w("TaskReminder", "无法更新系统闹钟", e)
                success = false
            }
        }
        return success
    }

    @Synchronized
    fun restore(context: Context) {
        sync(context, emptyList(), LocalNotebook(context).load())
    }

    @Synchronized
    fun deliver(context: Context, id: String, expectedTime: Long): Boolean {
        if (expectedTime <= 0 || expectedTime > System.currentTimeMillis()) return false
        val note = LocalNotebook(context).load().firstOrNull { it.id == id } ?: return false
        if (!matchesCurrentReminder(note, expectedTime)) return false
        NotificationCenter.reminder(context, note)
        return true
    }

    private fun schedule(context: Context, id: String, at: Long) {
        val pending = checkNotNull(pendingIntent(context, id, at))
        val manager = context.getSystemService(AlarmManager::class.java)
        try {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    internal fun pendingIntent(context: Context, id: String, at: Long? = null): PendingIntent? {
        val intent = Intent(context, TaskReminderReceiver::class.java)
            .setAction(ACTION_REMIND)
            .setData("xiaoxing://reminder".toUri().buildUpon().appendPath(id).build())
            .putExtra(NotificationCenter.EXTRA_TASK_ID, id)
        if (at != null) intent.putExtra(TaskReminderReceiver.EXTRA_EXPECTED_TIME, at)
        return if (at == null) {
            PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
