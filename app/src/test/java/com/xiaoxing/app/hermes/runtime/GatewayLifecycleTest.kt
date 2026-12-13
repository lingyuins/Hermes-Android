package com.xiaoxing.app.hermes.runtime

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GatewayLifecycle 的确定性行为测试：fake Process + latch，不依赖 Android 或真实 网关。
 */
class GatewayLifecycleTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val statuses = Collections.synchronizedList(mutableListOf<GatewayStatus>())
    private val lifecycles = mutableListOf<GatewayLifecycle>()

    @After
    fun tearDown() {
        lifecycles.forEach { runCatching { it.shutdown() } }
    }

    private fun newLifecycle(
        engine: FakeEngine,
        healthTimeoutMs: Long = 60,
        healthSliceMs: Long = 5,
        exitTimeoutMs: Long = 80,
    ): GatewayLifecycle {
        val lifecycle = GatewayLifecycle(engine, { statuses += it }, healthSliceMs, healthTimeoutMs, exitTimeoutMs)
        lifecycles += lifecycle
        return lifecycle
    }

    @Test
    fun healthyStartReportsRunningOnlyAfterHealthCheck() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        assertEquals(1, engine.startCount)
        assertEquals(1, engine.processes.size)

        val phases = statuses.map { it.phase }
        assertTrue(phases.indexOf(LocalPhase.Starting) in 0 until phases.indexOf(LocalPhase.Running))
        assertEquals(LocalPhase.Running, statuses.last().phase)
        assertTrue(statuses.last().running)
        assertTrue(engine.events.contains("health"))
    }

    @Test
    fun duplicateStartWhileRunningIsIdempotentAndReportsRunning() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val runningReports = statuses.count { it.phase == LocalPhase.Running }
        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))

        assertEquals(1, engine.startCount)
        assertEquals(1, engine.processes.size)
        assertEquals(LocalPhase.Running, statuses.last().phase)
        assertTrue(statuses.last().running)
        assertEquals(runningReports + 1, statuses.count { it.phase == LocalPhase.Running })
    }

    @Test fun changedTokenReplacesTheRunningProcessExactlyOnce() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)
        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val original = engine.processes.single()
        assertTrue(lifecycle.start(token.reversed()).get(5, TimeUnit.SECONDS))
        assertFalse(original.isAlive)
        assertTrue(lifecycle.start(token.reversed()).get(5, TimeUnit.SECONDS))
        assertEquals(2, engine.startCount)
        assertTrue(engine.processes.last().isAlive)
        assertEquals(LocalPhase.Running, statuses.last().phase)
    }

    @Test
    fun healthFailureTerminatesWaitsAndAllowsRetry() {
        val engine = FakeEngine().apply { healthy = false }
        val lifecycle = newLifecycle(engine, healthTimeoutMs = 40)

        assertFalse(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val failedProcess = engine.processes.single()
        assertTrue(failedProcess.destroyed.get())
        assertFalse(failedProcess.alive.get())
        assertEquals(LocalPhase.Failed, statuses.last().phase)
        assertFalse(statuses.last().running)
        assertNotNull(statuses.last().error)
        assertTrue(engine.events.contains("clear"))

        engine.healthy = true
        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        assertEquals(2, engine.startCount)
        assertEquals(LocalPhase.Running, statuses.last().phase)
        assertTrue(statuses.last().running)
    }

    @Test
    fun deadOwnedProcessIsReplacedBeforeNextStart() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        engine.processes.single().exitSilently()

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        assertEquals(2, engine.startCount)
        assertEquals(2, engine.processes.size)
        assertTrue(engine.processes.last().alive.get())
        assertEquals(LocalPhase.Running, statuses.last().phase)
    }

    @Test
    fun stopTerminatesOwnedProcessAndReportsStopped() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val process = engine.processes.single()

        assertTrue(lifecycle.stop().get(5, TimeUnit.SECONDS))
        assertTrue(process.destroyed.get())
        assertFalse(process.alive.get())
        assertEquals(LocalPhase.WaitingModel, statuses.last().phase)
        assertFalse(statuses.last().running)
        assertTrue(engine.events.contains("engine.stop"))
        assertTrue(engine.events.contains("clear"))
    }

    @Test
    fun restartStopsOldProcessBeforeStartingNewOne() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val first = engine.processes.single()
        val stopIndex = engine.events.size

        assertTrue(lifecycle.restart(token).get(5, TimeUnit.SECONDS))
        assertEquals(2, engine.startCount)
        assertTrue(first.destroyed.get())
        assertFalse(first.alive.get())
        assertTrue(engine.processes.last().alive.get())
        // 重启任务内先销毁旧进程，之后才发起新的 start。
        val destroyEvent = engine.events.indexOf("p0:destroy")
        val secondStart = engine.events.lastIndexOf("start")
        assertTrue(destroyEvent in stopIndex until secondStart)
        assertEquals(LocalPhase.Running, statuses.last().phase)
        assertTrue(statuses.last().running)
    }

    @Test
    fun stopDuringHealthWaitAbortsStartAndCleansUp() {
        val engine = FakeEngine().apply { healthy = false }
        val lifecycle = newLifecycle(engine, healthTimeoutMs = 10_000, healthSliceMs = 10)

        val starting = lifecycle.start(token)
        assertTrue(engine.healthStarted.await(3, TimeUnit.SECONDS))
        assertTrue(lifecycle.stop().get(5, TimeUnit.SECONDS))
        assertFalse(starting.get(5, TimeUnit.SECONDS))

        assertTrue(engine.processes.single().destroyed.get())
        assertEquals(LocalPhase.WaitingModel, statuses.last().phase)
        assertFalse(statuses.last().running)
    }

    @Test
    fun restartWithInvalidTokenKeepsRunningInstance() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        assertFalse(lifecycle.restart("short").get(5, TimeUnit.SECONDS))

        assertEquals(1, engine.startCount)
        assertTrue(engine.processes.single().alive.get())
        assertEquals(LocalPhase.Running, statuses.last().phase)
        assertTrue(statuses.last().running)
    }

    @Test
    fun invalidStartTokenFailsWithoutCreatingProcess() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertFalse(lifecycle.start("short").get(5, TimeUnit.SECONDS))
        assertEquals(0, engine.startCount)
        assertEquals(LocalPhase.Failed, statuses.last().phase)
        assertFalse(statuses.last().running)
        assertNotNull(statuses.last().error)
    }

    @Test
    fun releaseOnDestroyKillsOwnedProcessAndNeverReportsRunning() {
        val engine = FakeEngine()
        val lifecycle = newLifecycle(engine)

        assertTrue(lifecycle.start(token).get(5, TimeUnit.SECONDS))
        val process = engine.processes.single()

        lifecycle.release()
        assertFalse(process.alive.get())
        assertTrue(process.destroyed.get())
        assertNotEquals(LocalPhase.Running, statuses.last().phase)
        assertFalse(statuses.last().running)
    }

    @Test fun unexpectedExitClearsOwnershipAndNotifiesOnce() {
        val engine = FakeEngine()
        val done = CountDownLatch(1)
        val life = GatewayLifecycle(engine, { statuses += it }, monitorMs = 5, onUnexpectedExit = { done.countDown() })
        lifecycles += life
        assertTrue(life.start(token).get(5, TimeUnit.SECONDS))
        engine.processes.single().exitSilently()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertEquals(LocalPhase.Failed, statuses.last().phase)
        assertTrue(statuses.last().error!!.contains("退出码"))
        assertEquals("clear", engine.events.last())
        assertTrue(life.start(token).get(5, TimeUnit.SECONDS))
        assertEquals(2, engine.startCount)
    }

    @Test fun sustainedHealthLossStopsOwnedGateway() {
        val engine = FakeEngine()
        val done = CountDownLatch(1)
        val life = GatewayLifecycle(engine, { statuses += it }, monitorMs = 5, probeEvery = 1,
            onUnexpectedExit = { done.countDown() })
        lifecycles += life
        assertTrue(life.start(token).get(5, TimeUnit.SECONDS))
        engine.healthy = false
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(engine.processes.single().destroyed.get())
        assertEquals(LocalPhase.Failed, statuses.last().phase)
        assertTrue(engine.events.count { it == "health" } >= 4)
    }

    @Test fun failedInstallDoesNotLaunchGateway() {
        val engine = FakeEngine()
        val life = newLifecycle(engine)
        assertFalse(life.installAndStart(token, { error("disk full") }, {}).get(5, TimeUnit.SECONDS))
        assertEquals(0, engine.startCount)
        assertEquals(LocalPhase.Failed, statuses.last().phase)
    }

    private class FakeEngine : GatewayLifecycle.GatewayEngine {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val processes = Collections.synchronizedList(mutableListOf<FakeProcess>())
        val healthStarted = CountDownLatch(1)

        @Volatile
        var healthy = true

        @Volatile
        var startFailure: Throwable? = null

        @Volatile
        var healthDelayMs = 0L

        var stopResult = false

        val startCount: Int get() = events.count { it == "start" }

        override fun startGateway(token: String, report: (String) -> Unit): Process {
            events += "start"
            startFailure?.let { throw it }
            report("启动 网关 进程")
            return FakeProcess(events, "p${processes.size}").also { processes += it }
        }

        override fun awaitHealthy(timeoutMs: Long): Boolean {
            events += "health"
            healthStarted.countDown()
            if (healthDelayMs > 0) Thread.sleep(minOf(healthDelayMs, timeoutMs))
            return healthy
        }

        override fun stopGateway(): Boolean {
            events += "engine.stop"
            return stopResult
        }

        override fun clearOwnership() {
            events += "clear"
        }
    }

    private class FakeProcess(
        private val events: MutableList<String>,
        private val name: String,
    ) : Process() {
        val alive = AtomicBoolean(true)
        val destroyed = AtomicBoolean(false)
        private val exited = CountDownLatch(1)

        fun exitSilently() {
            alive.set(false)
            exited.countDown()
        }

        override fun waitFor(): Int {
            exited.await()
            return 0
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exited.await(timeout, unit)

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("still running")
            return 0
        }

        override fun destroy() {
            if (destroyed.compareAndSet(false, true)) events += "$name:destroy"
            alive.set(false)
            exited.countDown()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }

        override fun isAlive(): Boolean = alive.get()

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
    }
}
