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

/**
 * 本机 Hermes 网关前台服务：带常驻通知管理 本机网关进程。
 *
 * - [ACTION_START]：启动网关并等待健康检查；重复 START 幂等，只广播真实 Running。
 * - [ACTION_STOP]：销毁自有进程并等待退出，然后移除通知并停止服务。
 * - [ACTION_RESTART]：单条命令内先完成停止再启动，页面不再发两个 Intent。
 *
 * 进程所有权：本机网关进程只由本服务通过 [GatewayLifecycle] 创建和停止；ViewModel 只发 Intent。
 * 启动/停止/重启在执行器上按提交顺序串行，STOP/RESTART 会抢占正在等待健康检查的 START。
 * 系统回收（intent 为 null）时不自行启动：token 不落盘，等用户打开小星后由 ViewModel 恢复。
 */
class HermesRuntimeService : Service() {
    private val engine by lazy(LazyThreadSafetyMode.NONE) { LocalRuntimeEngine(applicationContext) }
    private val lifecycle by lazy(LazyThreadSafetyMode.NONE) {
        GatewayLifecycle(
            engine = object : GatewayLifecycle.GatewayEngine {
                override fun startGateway(token: String, report: (String) -> Unit): Process =
                    engine.startGateway(token, report)

                override fun awaitHealthy(timeoutMs: Long): Boolean = engine.awaitHealthy(timeoutMs)

                override fun stopGateway(): Boolean = engine.stopGateway()

                override fun clearOwnership() {
                    engine.layout.pidFile.delete()
                }
            },
            publish = ::onStatus,
            onUnexpectedExit = { finishStop(runningStartId) },
            healthTimeoutMs = if (com.xiaoxing.app.BuildConfig.EMBEDDED_TERMUX) 180_000 else 60_000,
        )
    }

    private val commandLock = Any()

    @Volatile
    private var latestStartId = -1
    @Volatile private var runningStartId = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val token = intent?.getStringExtra(EXTRA_TOKEN).orEmpty()
        synchronized(commandLock) {
            latestStartId = startId
            when (action) {
                ACTION_INSTALL -> {
                    ensureForeground("安装本机 Hermes")
                    lifecycle.installAndStart(token, {
                        engine.install(token) { phase, detail ->
                            if (phase != LocalPhase.WaitingModel) onStatus(GatewayStatus(phase, detail))
                        }
                    }) { ok -> finishStart(startId, ok) }
                }
                ACTION_STOP -> {
                    ensureForeground("正在停止本机 Hermes")
                    lifecycle.stop { finishStop(startId) }
                }
                ACTION_RESTART -> {
                    ensureForeground("正在重启本机 Hermes")
                    lifecycle.restart(token) { ok -> finishStart(startId, ok) }
                }
                ACTION_START -> {
                    ensureForeground("正在启动本机 Hermes")
                    lifecycle.start(token) { ok -> finishStart(startId, ok) }
                }
                else -> {
                    // START_STICKY 重建：拿不到 token 不能安全启动，也不报告 Running。
                    ensureForeground("等待打开小星恢复本机 Hermes")
                    GatewayStatusStore.publish(
                        GatewayStatus(LocalPhase.WaitingModel, "前台服务被系统回收，打开小星后自动恢复"),
                    )
                    finishStop(startId)
                }
            }
        }
        return START_STICKY
    }

    /** 启动/重启失败且没有更新的命令在排队时，移除通知并停止服务；失败状态保留供页面重试。 */
    private fun finishStart(startId: Int, ok: Boolean) {
        if (ok) { runningStartId = startId; return }
        synchronized(commandLock) {
            if (startId != latestStartId) return // 有更新的 START/STOP/RESTART 在排队。
            if (lifecycle.isRunning()) return // 重启 token 无效等情况下保留运行中的实例。
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun finishStop(startId: Int) {
        synchronized(commandLock) {
            if (startId != latestStartId) return
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun onStatus(status: GatewayStatus) {
        GatewayStatusStore.publish(status)
        val intent = Intent(BROADCAST_STATUS)
            .setPackage(packageName)
            .putExtra(EXTRA_RUNNING, status.running)
            .putExtra(EXTRA_PHASE, status.phase.name)
            .putExtra(EXTRA_DETAIL, status.detail)
        status.error?.let { intent.putExtra(EXTRA_ERROR, it) }
        sendBroadcast(intent)
        updateNotification(notificationText(status))
    }

    private fun notificationText(status: GatewayStatus): String = when (status.phase) {
        LocalPhase.Running -> "Hermes 就绪 · ${ProotLauncher.HOST}:${ProotLauncher.PORT}"
        LocalPhase.Starting -> "正在启动：${status.detail.ifBlank { "启动网关" }.take(40)}"
        LocalPhase.Stopping -> "正在停止本机 Hermes"
        LocalPhase.Failed -> "启动失败：${(status.error ?: status.detail).take(60)}"
        LocalPhase.Downloading, LocalPhase.Verifying, LocalPhase.Extracting, LocalPhase.InstallingHermes ->
            "${status.phase.label} · ${status.detail.take(55)}"
        else -> "本机 Hermes 已停止"
    }

    private fun ensureForeground(text: String) {
        startForeground(NOTIFICATION_ID, notification(text))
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
        // 释放服务持有的进程：按 pid 归属兜底 + 强杀自有进程，避免网关进程成为孤儿。
        lifecycle.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_INSTALL = "com.xiaoxing.app.hermes.runtime.INSTALL"
        const val ACTION_START = "com.xiaoxing.app.hermes.runtime.START"
        const val ACTION_STOP = "com.xiaoxing.app.hermes.runtime.STOP"
        const val ACTION_RESTART = "com.xiaoxing.app.hermes.runtime.RESTART"
        const val EXTRA_TOKEN = "token"
        const val BROADCAST_STATUS = "com.xiaoxing.app.hermes.runtime.STATUS"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_ERROR = "error"
        private const val CHANNEL_ID = "hermes-runtime"
        private const val NOTIFICATION_ID = 8642

        fun install(context: Context, token: String) {
            context.startForegroundService(command(context, ACTION_INSTALL, token))
        }

        fun start(context: Context, token: String) {
            context.startForegroundService(command(context, ACTION_START, token))
        }

        fun stop(context: Context) {
            context.startForegroundService(command(context, ACTION_STOP, null))
        }

        fun restart(context: Context, token: String) {
            context.startForegroundService(command(context, ACTION_RESTART, token))
        }

        private fun command(context: Context, action: String, token: String?): Intent =
            Intent(context, HermesRuntimeService::class.java)
                .setAction(action)
                .apply { token?.let { putExtra(EXTRA_TOKEN, it) } }
    }
}
