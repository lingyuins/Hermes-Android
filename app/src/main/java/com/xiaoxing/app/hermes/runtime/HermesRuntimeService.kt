package com.xiaoxing.app.hermes.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 本机 Hermes 网关前台服务：带常驻通知管理 PRoot 进程。
 *
 * - [ACTION_START]：启动网关并等待健康检查；失败 fail-closed，通知可点回应用。
 * - [ACTION_STOP]：只结束身份匹配进程，服务随后停止前台状态。
 * - 系统回收后不 boot 自启；打开小星时由 ViewModel 触发恢复。
 *
 * 进程与线程所有权：PRoot 进程由本服务持有并只在本服务内停止；ViewModel 只发 Intent。
 */
class HermesRuntimeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var gateway: Process? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopGateway()
            else -> startGateway(intent)
        }
        return START_STICKY
    }

    private fun startGateway(intent: Intent?) {
        val token = intent?.getStringExtra(EXTRA_TOKEN).orEmpty()
        if (token.length < 16) {
            stopSelf(); return
        }
        startForeground(NOTIFICATION_ID, notification("Hermes 本机运行中"))
        if (gateway != null) return // 幂等：已在运行则不重复启动。
        scope.launch {
            val engine = LocalRuntimeEngine(applicationContext)
            try {
                val process = engine.startGateway(token) { line -> updateNotification(line) }
                gateway = process
                val healthy = engine.awaitHealthy()
                if (healthy) {
                    updateNotification("Hermes 本机就绪 · ${ProotLauncher.HOST}:${ProotLauncher.PORT}")
                    broadcastStatus(true)
                } else {
                    updateNotification("健康检查超时，网关可能未就绪")
                    broadcastStatus(false, "健康检查超时")
                }
            } catch (e: Exception) {
                updateNotification("启动失败：${e.message}")
                broadcastStatus(false, e.message ?: "启动失败")
                stopForeground(STOP_FOREGROUND_DETACH)
            }
        }
    }

    private fun stopGateway() {
        scope.launch {
            gateway?.destroy()
            gateway = null
            LocalRuntimeEngine(applicationContext).stopGateway()
            broadcastStatus(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun broadcastStatus(running: Boolean, error: String? = null) {
        val intent = Intent(BROADCAST_STATUS).setPackage(packageName)
        intent.putExtra(EXTRA_RUNNING, running)
        error?.let { intent.putExtra(EXTRA_ERROR, it) }
        sendBroadcast(intent)
    }

    private fun notification(text: String): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Hermes 本机运行", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setContentTitle("小星 · Hermes 本机")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification(text))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.xiaoxing.app.hermes.runtime.START"
        const val ACTION_STOP = "com.xiaoxing.app.hermes.runtime.STOP"
        const val EXTRA_TOKEN = "token"
        const val BROADCAST_STATUS = "com.xiaoxing.app.hermes.runtime.STATUS"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_ERROR = "error"
        private const val CHANNEL_ID = "hermes-runtime"
        private const val NOTIFICATION_ID = 8642

        fun start(context: Context, token: String) {
            val intent = Intent(context, HermesRuntimeService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_TOKEN, token)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, HermesRuntimeService::class.java).setAction(ACTION_STOP))
        }
    }
}
