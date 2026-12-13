package com.xiaoxing.app.hermes.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 本机网关生命周期控制器（纯 JVM，不依赖 Android）。
 *
 * 所有 start/stop/restart 都在单线程执行器上按提交顺序串行执行，因此：
 * - 重复 START 幂等：已有存活进程时只报告真实 Running，不创建第二个进程；
 * - STOP 可抢占正在等待健康检查的 START（通过 [stopRequests] 代次标记）；
 * - RESTART 是一个命令：先完成停止（销毁进程并等待退出），再启动；
 * - 健康检查失败或进程失效时销毁进程、等待退出并清理 pid 归属，之后可安全重试；
 * - [release] 在 Service.onDestroy 时同步释放自有进程，避免留下孤儿。
 *
 * 进程创建、健康探测和 pid 清理由 [GatewayEngine] 注入，测试可提供 fake Process。
 */
class GatewayLifecycle(
    private val engine: GatewayEngine,
    private val publish: (GatewayStatus) -> Unit,
    private val healthSliceMs: Long = 1_500,
    private val healthTimeoutMs: Long = 60_000,
    private val exitTimeoutMs: Long = 5_000,
    private val monitorMs: Long = 1_000,
    private val probeEvery: Int = 15,
    private val onUnexpectedExit: () -> Unit = {},

) {
    interface GatewayEngine {
        fun startGateway(token: String, report: (String) -> Unit): Process
        fun awaitHealthy(timeoutMs: Long = 60_000): Boolean
        fun stopGateway(): Boolean
        /** 删除磁盘上的 pid 归属记录；进程不存在时也要清理。 */
        fun clearOwnership() {}
    }

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "hermes-gateway-lifecycle").apply { isDaemon = true }
    }

    /** 每次 STOP/RESTART 请求递增；START 在提交时记录代次，代次变化即中止。 */
    private val stopRequests = AtomicLong(0)

    @Volatile
    private var owned: Process? = null

    @Volatile
    private var abandoned = false

    @Volatile
    private var lastStatus: GatewayStatus? = null

    // Run the monitor on the command queue. A queued stop/restart always owns its own cleanup.
    private var ticks = 0
    private var misses = 0
    private var runningGeneration = -1L
    // Only the serial executor reads this fingerprint. Never retain the credential itself.
    private var runningIdentity: ByteArray? = null

    init {
        executor.scheduleWithFixedDelay({ monitor() }, monitorMs, monitorMs, TimeUnit.MILLISECONDS)
    }

    private fun monitor() {
        val process = owned ?: return
        if (abandoned || runningGeneration != stopRequests.get()) return
        val reason = when {
            !alive(process) -> "网关意外退出，退出码 ${runCatching { process.exitValue() }.getOrNull() ?: "未知"}"
            ++ticks < probeEvery -> return
            else -> {
                ticks = 0
                if (runCatching { engine.awaitHealthy(healthSliceMs) }.getOrDefault(false)) {
                    misses = 0
                    return
                }
                if (++misses < 3) return
                "网关连续三次健康检查失败"
            }
        }
        if (abandoned || runningGeneration != stopRequests.get() || owned !== process) return
        owned = null
        if (alive(process)) terminate(process)
        runCatching { engine.clearOwnership() }
        if (!abandoned && runningGeneration == stopRequests.get()) {
            emit(GatewayStatus(LocalPhase.Failed, error = reason))
            onUnexpectedExit()
        }
    }

    fun installAndStart(token: String, install: () -> Unit, onFinished: (Boolean) -> Unit): Future<Boolean> {
        val generation = stopRequests.get()
        return executor.submit(java.util.concurrent.Callable {
            val ok = try {
                if (!abandoned && generation == stopRequests.get() && !isRunning()) install()
                startBlocking(token, generation)
            } catch (t: Throwable) {
                if (!abandoned && generation == stopRequests.get()) {
                    emit(GatewayStatus(LocalPhase.Failed, error = "安装失败：${t.message ?: t.javaClass.simpleName}"))
                }
                false
            }
            onFinished(ok)
            ok
        })
    }

    /**
     * 提交启动命令。返回的 Future 在命令真正执行完后完成（成功为 true）。
     * 已提交的 STOP/RESTART 会让本次启动在下一轮检查时中止并清理。
     */
    fun start(token: String, onFinished: (Boolean) -> Unit = {}): Future<Boolean> {
        val generation = stopRequests.get()
        return executor.submit(java.util.concurrent.Callable {
            val ok = startBlocking(token, generation)
            onFinished(ok)
            ok
        })
    }

    /** 提交停止命令；立即递增代次，使正在执行的启动在健康检查轮询间隙中止。 */
    fun stop(onFinished: (Boolean) -> Unit = {}): Future<Boolean> {
        stopRequests.incrementAndGet()
        return executor.submit(java.util.concurrent.Callable {
            val stopped = stopBlocking(publishStopped = true)
            onFinished(stopped)
            stopped
        })
    }

    /** 提交重启命令：同一执行任务内先完成停止，再启动；不会并发启动两个进程。 */
    fun restart(token: String, onFinished: (Boolean) -> Unit = {}): Future<Boolean> {
        stopRequests.incrementAndGet()
        return executor.submit(java.util.concurrent.Callable {
            if (abandoned) {
                onFinished(false)
                return@Callable false
            }
            if (token.length < 16) {
                // 缺少有效 token 时不破坏正在运行的实例，也不把真实运行的实例降级为失败。
                val current = owned
                if (current != null && alive(current)) {
                    runningGeneration = stopRequests.get()
                    emit(GatewayStatus(LocalPhase.Running, "已在运行", running = true))
                } else if (!abandoned) {
                    emit(GatewayStatus(LocalPhase.Failed, error = "Token 无效，未执行重启"))
                }
                onFinished(false)
                return@Callable false
            }
            stopBlocking(publishStopped = false)
            if (abandoned) {
                onFinished(false)
                return@Callable false
            }
            val generation = stopRequests.get()
            val ok = startBlocking(token, generation)
            onFinished(ok)
            ok
        })
    }

    fun isRunning(): Boolean = alive(owned)

    /**
     * Service.onDestroy 调用：同步标记放弃、按 pid 归属兜底杀进程并强杀自有进程。
     * 不等待，避免阻塞主线程；正在执行的启动会在下一次检查时清理自己创建的进程。
     */
    fun release() {
        val activeBefore = lastStatus?.phase?.let { it in ACTIVE_PHASES } == true
        val process = owned
        abandoned = true
        stopRequests.incrementAndGet()
        owned = null
        runCatching { engine.stopGateway() }
        runCatching { engine.clearOwnership() }
        val killable = process?.takeIf { alive(it) }
        killable?.let { runCatching { it.destroyForcibly() } }
        val killed = killable != null
        // 失败状态必须保留，不能被销毁服务时覆盖成“已停止”；只有真正活动/被杀进程才转已停止。
        if (activeBefore || killed) {
            emit(GatewayStatus(LocalPhase.WaitingModel, "已停止"))
        }
        executor.shutdownNow()
    }

    private fun emit(status: GatewayStatus) {
        // release() 之后不可能再进入活动阶段；阻止迟到的启动轮询把状态写回启动中/运行中。
        if (abandoned && status.phase in ACTIVE_PHASES) return
        lastStatus = status
        publish(status)
    }

    private fun startBlocking(token: String, generation: Long): Boolean {
        if (abandoned || generation != stopRequests.get()) return false
        if (token.length < 16) {
            if (!abandoned) emit(GatewayStatus(LocalPhase.Failed, error = "Token 无效，无法启动本机网关"))
            return false
        }

        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        val current = owned
        if (current != null && alive(current)) {
            if (java.security.MessageDigest.isEqual(identity, runningIdentity)) {
                emit(GatewayStatus(LocalPhase.Running, "已在运行", running = true))
                return true
            }
            // A different credential must be loaded by a new process before reporting readiness.
            if (!stopBlocking(publishStopped = false)) {
                emit(GatewayStatus(LocalPhase.Failed, error = "原网关未停止，无法更新凭据"))
                return false
            }
        } else if (current != null) {
            owned = null
            terminate(current)
        }
        // 清理上一次失败留下的 pid 归属记录，避免下一次启动被误判。
        runCatching { engine.stopGateway() }
        runCatching { engine.clearOwnership() }
        if (abandoned || generation != stopRequests.get()) return false

        emit(GatewayStatus(LocalPhase.Starting, "启动网关"))
        val process = try {
            engine.startGateway(token) { line ->
                if (!abandoned && generation == stopRequests.get()) {
                    emit(GatewayStatus(LocalPhase.Starting, line))
                }
            }
        } catch (t: Throwable) {
            runCatching { engine.stopGateway() }
            runCatching { engine.clearOwnership() }
            if (!abandoned) emit(GatewayStatus(LocalPhase.Failed, error = failureMessage(t)))
            return false
        }
        owned = process
        if (abandoned || generation != stopRequests.get()) {
            owned = null
            terminate(process)
            runCatching { engine.stopGateway() }
            runCatching { engine.clearOwnership() }
            return false
        }

        return when (val health = awaitHealth(process, generation)) {
            Health.Healthy -> {
                ticks = 0
                misses = 0
                runningIdentity = identity
                runningGeneration = generation
                emit(GatewayStatus(LocalPhase.Running, "就绪", running = true))
                true
            }
            is Health.Unhealthy -> {
                // 健康失败的进程必须销毁并等待退出，不能留下占用端口的孤儿。
                owned = null
                terminate(process)
                runCatching { engine.stopGateway() }
                runCatching { engine.clearOwnership() }
                if (!abandoned && generation == stopRequests.get()) {
                    emit(GatewayStatus(LocalPhase.Failed, error = health.reason))
                }
                false
            }
            Health.Aborted -> {
                owned = null
                terminate(process)
                runCatching { engine.stopGateway() }
                runCatching { engine.clearOwnership() }
                false
            }
        }
    }

    private fun stopBlocking(publishStopped: Boolean): Boolean {
        val process = owned
        owned = null
        emit(GatewayStatus(LocalPhase.Stopping, if (process != null) "正在停止网关" else "停止网关"))
        val terminated = if (process != null) terminate(process) else false
        val killed = runCatching { engine.stopGateway() }.getOrDefault(false)
        runCatching { engine.clearOwnership() }
        if (publishStopped) {
            emit(GatewayStatus(LocalPhase.WaitingModel, "已停止"))
        }
        // start 被 STOP 抢占时已由启动任务清理；没有自有进程也算停止命令完成。
        return terminated || killed || process == null || !alive(process)
    }

    private sealed class Health {
        data object Healthy : Health()
        data class Unhealthy(val reason: String) : Health()
        data object Aborted : Health()
    }

    private fun awaitHealth(process: Process, generation: Long): Health {
        val deadline = System.currentTimeMillis() + healthTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (abandoned || generation != stopRequests.get()) return Health.Aborted
            if (!alive(process)) return Health.Unhealthy("网关进程已退出，退出码 ${runCatching { process.exitValue() }.getOrNull() ?: "未知"}")
            val slice = minOf(healthSliceMs, (deadline - System.currentTimeMillis())).coerceAtLeast(1)
            val healthy = try {
                engine.awaitHealthy(slice)
            } catch (_: Throwable) {
                false
            }
            if (abandoned || generation != stopRequests.get()) return Health.Aborted
            if (healthy && alive(process)) return Health.Healthy
        }
        return Health.Unhealthy("健康检查超时，网关未就绪")
    }

    /** 先 SIGTERM，等待有限时间；仍存活则强杀并再次等待，确保下一个启动前端口已释放。 */
    private fun terminate(process: Process): Boolean {
        if (!alive(process)) {
            waitFor(process, exitTimeoutMs)
            return false
        }
        runCatching { process.destroy() }
        if (waitFor(process, exitTimeoutMs)) return true
        runCatching { process.destroyForcibly() }
        waitFor(process, exitTimeoutMs)
        return true
    }

    private fun waitFor(process: Process, timeoutMs: Long): Boolean = try {
        process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        !alive(process)
    } catch (_: Throwable) {
        !alive(process)
    }

    private fun alive(process: Process?): Boolean = try {
        process != null && process.isAlive
    } catch (_: Throwable) {
        false
    }

    private fun failureMessage(error: Throwable): String {
        val message = error.message?.take(300)?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return "启动失败：$message"
    }

    internal fun shutdown() {
        release()
        executor.shutdownNow()
    }

    private companion object {
        val ACTIVE_PHASES = setOf(LocalPhase.Starting, LocalPhase.Running, LocalPhase.Stopping)
    }
}

/** 前台服务与页面共享的进程内状态；ViewModel 切换环境后仍能读到真实阶段。 */
object GatewayStatusStore {
    private val state = MutableStateFlow<GatewayStatus?>(null)
    val status: StateFlow<GatewayStatus?> = state.asStateFlow()

    fun publish(status: GatewayStatus) {
        state.value = status
    }
}

/**
 * 服务状态。`running` 只能与 [LocalPhase.Running] 同时出现，未知/进行中状态不能被报告为就绪。
 */
data class GatewayStatus(
    val phase: LocalPhase,
    val detail: String = "",
    val running: Boolean = false,
    val error: String? = null,
) {
    init {
        require(!running || phase == LocalPhase.Running) {
            "running only allowed in Running phase"
        }
        require(phase == LocalPhase.Failed || error == null) {
            "error only allowed in Failed phase"
        }
    }
}
