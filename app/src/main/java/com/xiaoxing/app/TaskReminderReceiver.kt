package com.xiaoxing.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

private fun BroadcastReceiver.handleReminder(action: () -> Unit) {
    val pending = goAsync()
    Thread {
        try {
            action()
        } catch (e: Exception) {
            android.util.Log.w("TaskReminder", "无法读取待办或处理提醒 · ${e.javaClass.simpleName}")
        } finally {
            pending.finish()
        }
    }.start()
}

class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(NotificationCenter.EXTRA_TASK_ID) ?: return
        val expectedTime = intent.getLongExtra(EXTRA_EXPECTED_TIME, -1L)
        handleReminder { TaskReminderScheduler.deliver(context, id, expectedTime) }
    }

    companion object {
        const val EXTRA_EXPECTED_TIME = "com.xiaoxing.app.reminder.EXPECTED_TIME"
    }
}

class TaskReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        handleReminder { TaskReminderScheduler.restore(context) }
    }
}
