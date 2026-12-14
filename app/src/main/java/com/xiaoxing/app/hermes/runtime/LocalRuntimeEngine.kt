package com.xiaoxing.app.hermes.runtime

import android.content.Context
import android.os.Build
import com.xiaoxing.app.BuildConfig
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.channels.FileLock

/**
 * 本机运行时引擎：安装 Termux 原生包，配置 Hermes，并管理网关进程。
 *
 * 所有方法都是阻塞的，调用方须在后台线程执行；并发由 [lock] 文件锁 + 调用方串行化保证。
 * 失败 fail-closed：staging 不完整时不切换 rootfs，已启动进程身份不匹配时不杀。
 */
class LocalRuntimeEngine(private val context: Context) {
    val layout = LocalRuntimeLayout(context.filesDir)
    @Volatile private var runtimeWarning = ""
    @Volatile private var runtimeCheckSummary = ""

    private val transaction = RuntimeTransaction(layout)
    fun isInstalled(): Boolean = !transaction.interrupted && layout.installedMarker().isFile && layout.rootfs.isDirectory &&
        installedVersion() == TermuxRuntime.VERSION && TermuxRuntime.ready(layout.rootfs)

    fun needsUpgrade() = !transaction.interrupted && installedVersion() == TermuxRuntime.LEGACY_VERSION

    private fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    fun apiOnly(): Boolean = File(layout.home, ".xiaoxing-api-only").isFile

    fun installedVersion(): String =
        layout.installedMarker().takeIf { it.isFile }?.readText()?.trim().orEmpty()

    /** 读取受限日志尾部，供 UI 展示；不含 token。 */
    fun logTail(lines: Int = 50): List<String> =
        tail("check.log", 15) + tail("gateway.log", lines) + tail("runtime.log", 10)

    fun checkRuntime(): String {
        withLock {
            transaction.recover()
            check(isInstalled()) { "本机 Hermes 尚未安装或运行时不完整" }
            TermuxRuntime.probe(layout, layout.rootfs)
            val modelConfig = LocalModels.read(layout.home)
            runtimeCheckSummary = "运行时、自检和 ${modelConfig.endpoints.size} 个第三方接口配置检查通过"
        }
        runtimeWarning = ""
        return runtimeCheckSummary
    }

    fun recheckAfterUpgrade(): String {
        return try {
            checkRuntime()
        } catch (failure: Exception) {
            recordRuntimeWarning(failure.message ?: failure.javaClass.simpleName)
            runtimeWarning
        }
    }

    fun runtimeWarning(): String = runtimeWarning
    fun runtimeCheckSummary(): String = runtimeCheckSummary

    private fun recordRuntimeWarning(detail: String) {
        runtimeWarning = LocalRuntimeStatus.redact(detail).take(500)
        val file = File(layout.logs, "runtime.log")
        val existing = if (file.isFile) file.readText() else ""
        RuntimeLog.drain((existing + RuntimeLog.redact("运行时升级失败，保留原版本：$runtimeWarning") + "\n")
            .takeLast(256 * 1024).byteInputStream(), file)
    }

    private fun tail(name: String, lines: Int) = try {
        RuntimeLog.tail(File(layout.logs, name), lines)
    } catch (_: java.io.IOException) {
        emptyList<String>() // The writer may rotate the file between the existence check and open.
    }

    /**
     * 下载 + 校验 + 解压 + 安装 Hermes。全过程在 [report] 中报告阶段与进度。
     * 幂等：已安装且版本匹配时直接返回；中断后重入会清理 staging 重来。
     */
    fun install(token: String, report: (LocalPhase, String) -> Unit) {
        require(token.length >= 16) { "token 太短" }
        layout.ensureDirs()
        require("arm64-v8a" in Build.SUPPORTED_ABIS) { "原生版需要 ARM64 设备" }
        withLock {
            transaction.recover()
            installTermux(token, report)
        }
    }

    private fun remainingBytes(name: String, expected: Long): Long {
        if (expected <= 0) return 512L * 1024 * 1024
        val present = maxOf(File(cache(), name).length(), File(cache(), "$name.part").length())
        return (expected - present).coerceAtLeast(0)
    }

    private fun installTermux(token: String, report: (LocalPhase, String) -> Unit) {
        if (needsUpgrade()) {
            report(LocalPhase.Verifying, "正在升级旧运行时并自检")
            val result = runCatching { upgrade() }
            result.onFailure {
                recordRuntimeWarning(it.message ?: it.javaClass.simpleName)
                report(LocalPhase.Verifying, "旧运行时升级未通过自检，已保留旧版本")
            }.onSuccess { runtimeWarning = "" }
        }
        if (isInstalled()) {
            configure(token)
            report(LocalPhase.WaitingModel, "已安装 ${TermuxRuntime.VERSION}")
            return
        }
        removeTree(layout.staging)
        check(layout.staging.mkdirs()) { "无法创建原生运行时暂存目录" }
        try {
            val remaining = if (BuildConfig.OFFLINE_TERMUX) 0L else TermuxRuntime.packages.sumOf { remainingBytes(it.file, it.bytes) }
            RuntimeInstaller.requireSpace(1200L * 1024 * 1024 + remaining, layout.root.usableSpace)
            val candidate = File(layout.staging, "rootfs").apply { check(mkdirs()) }
            for (pkg in TermuxRuntime.packages) {
                val asset = "termux/${pkg.file}"
                val archive = if (BuildConfig.OFFLINE_TERMUX) {
                    report(LocalPhase.Verifying, "校验内置 ${pkg.file}")
                    context.assets.open(asset).use { TermuxRuntime.verify(pkg, it) }
                    context.assets.open(asset)
                } else {
                    var last = -1
                    fetch(pkg.file, pkg.url, pkg.sha256, pkg.bytes, { percent ->
                        if (percent / 5 != last) {
                            last = percent / 5
                            report(LocalPhase.Downloading, "${pkg.file} $percent%")
                        }
                    }) { report(LocalPhase.Downloading, it) }.inputStream()
                }
                archive.use {
                    report(LocalPhase.Extracting, "解压 ${pkg.file}")
                    ArchiveSupport.undeb(it, candidate)
                }
            }
            val script = context.assets.open("termux-hermes.sh").bufferedReader().use { it.readText() }
            val gateway = context.assets.open("termux-gateway.py").bufferedReader().use { it.readText() }
            TermuxRuntime.prepare(candidate, script, gateway)
            TermuxRuntime.installModelSdk(candidate) { context.assets.open(it) }
            report(LocalPhase.InstallingHermes, "自检 Bash、Python 和 Hermes API Server")
            TermuxRuntime.probe(layout, candidate)
            TermuxRuntime.relocate(candidate, layout.rootfs)
            File(candidate, ".xiaoxing-installed").writeText(TermuxRuntime.VERSION)
            configure(token, candidate) {
                check(TermuxRuntime.ready(layout.rootfs) && installedVersion() == TermuxRuntime.VERSION) { "原生运行时激活失败" }
            }
            report(LocalPhase.WaitingModel, "原生运行时自检通过")
        } finally {
            removeTree(layout.staging)
        }
    }

    private fun upgrade() = TermuxRuntime.upgrade(layout, asset("termux-hermes.sh"), asset("termux-gateway.py")) {
        TermuxRuntime.installModelSdk(layout.rootfs) { context.assets.open(it) }
        TermuxRuntime.probe(layout, layout.rootfs)
    }

    private fun cache(): File = File(layout.root, "cache").apply { mkdirs() }

    /**
     * 取一个归档到缓存并返回其文件。命中缓存（SHA-256 匹配）直接返回；否则下载并校验。
     * 校验失败的缓存文件会被删除，避免坏文件被反复复用。
     */
    private fun fetch(name: String, url: String, sha256: String, expectedBytes: Long, progress: (Int) -> Unit = {}, report: (String) -> Unit): File {
        val cached = File(cache(), name)
        if (cached.isFile && sha256(cached).equals(sha256, ignoreCase = true)) {
            report("复用缓存 $name")
            return cached
        }
        cached.delete()
        val partial = File(cache(), "$name.part")
        if (expectedBytes <= 0) partial.delete()
        report(if (partial.length() > 0) "继续下载 $name" else "下载 $name")
        RuntimeDownload.transfer(url, partial, expectedBytes, progress)
        if (!sha256(partial).equals(sha256, ignoreCase = true)) {
            partial.delete()
            throw RuntimeInstaller.ChecksumMismatch("arm64-v8a", "download", name)
        }
        check(partial.renameTo(cached)) { "无法保存下载缓存" }
        return cached
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun models() = withLock { LocalModels.read(layout.home) }

    fun saveModel(token: String, row: ModelEndpoint, key: String, delete: Boolean): LocalModels = withLock {
        transaction.recover()
        check(isInstalled()) { "请先安装本机运行时" }
        if (row.url.isBlank()) {
            require(!delete && row.model.isNotBlank() && row.name.isNotBlank()) { "请输入提供商和模型 ID" }
            require(key.isNotBlank() || HermesInstaller.configuredProvider(row.name, File(layout.home, ".env").readText())) {
                "首次配置此提供商时需要 API Key"
            }
            configure(token, provider = row.name, model = row.model, providerKey = key)
        } else configure(token, edit = { LocalModels.update(it, row, key, delete) })
        LocalModels.read(layout.home)
    }

    private fun configure(token: String, candidate: File? = null,
                          provider: String = "", model: String = "", providerKey: String = "",
                          edit: (File) -> Unit = {}, verify: () -> Unit = {}) {
        val config = File(layout.root, "config.staging")
        removeTree(config)
        check(config.mkdir())
        try {
            for (name in listOf("config.yaml", ".env")) {
                val file = File(layout.home, name)
                if (file.exists()) file.copyTo(File(config, name))
            }
            HermesInstaller.install(
                rootfs = candidate ?: layout.rootfs, hermesHome = config, token = token,
                provider = provider, model = model, providerKey = providerKey,
                initialSchemaVersion = TermuxRuntime.CONFIG_SCHEMA,
                download = {},
            )
            edit(config)
            transaction.activate(candidate, config, verify)
        } finally { removeTree(config) }
    }

    /** 启动网关：前台服务调用；阻塞直到健康检查通过或失败。 */
    fun startGateway(token: String, report: (String) -> Unit): Process {
        if (GatewayEndpoint.portListening()) throw RuntimeProcessOwnership.PortInUse(GatewayEndpoint.PORT)
        withLock {
            transaction.recover()
            if (needsUpgrade()) {
                report("升级本机启动脚本并自检")
                upgrade()
            }
            check(isInstalled()) { throw GatewayEndpoint.NotInstalled() }
            // Hermes loads .env with override=True. Keep it in sync with the launch credential.
            configure(token)
        }
        report("启动 Termux 原生网关")
        val builder = TermuxRuntime.command(layout, layout.rootfs, token).redirectErrorStream(true)
        val log = File(layout.logs, "gateway.log")
        val process = builder.start()
        try {
            RuntimeLog.pump(process, log)
            layout.pidFile.writeText(pidOf(process).toString())
        } catch (failure: Throwable) {
            process.destroyForcibly()
            throw failure
        }
        return process
    }

    /** 健康检查：最多等待 [timeoutMs]，每 500ms 探测一次。 */
    fun awaitHealthy(timeoutMs: Long = 60_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (GatewayEndpoint.healthy(::healthCode)) return true
            Thread.sleep(500)
        }
        return false
    }

    private fun healthCode(path: String): Int {
        val conn = URI("http://${GatewayEndpoint.HOST}:${GatewayEndpoint.PORT}$path").toURL()
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 1500; conn.readTimeout = 1500
        conn.instanceFollowRedirects = false
        return try {
            val code = conn.responseCode
            if (code != 200) return code
            val bytes = ByteArray(4096)
            val size = conn.inputStream.use { stream ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = stream.read(bytes, offset, bytes.size - offset)
                    if (count < 0) break
                    offset += count
                }
                offset
            }
            if (size < bytes.size && JSONObject(String(bytes, 0, size, Charsets.UTF_8)).optString("platform") == "hermes-agent") 200 else 503
        } finally {
            conn.disconnect()
        }
    }

    /** 停止：只结束身份匹配进程。返回是否实际停止了进程。 */
    fun stopGateway(): Boolean {
        val pid = layout.pidFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: return false
        if (!GatewayEndpoint.ownsProcess(pid, layout.markerValue, ::readEnviron)) return false
        android.os.Process.killProcess(pid)
        layout.pidFile.delete()
        return true
    }

    private fun readEnviron(pid: Int): ByteArray? = try {
        File("/proc/$pid/environ").readBytes()
    } catch (_: Exception) {
        null
    }

    /** Android Runtime 的 ProcessImpl 暴露 pid 字段；反射失败时返回 -1（停止逻辑会因读不到 environ 而拒绝）。 */
    private fun pidOf(process: Process): Int = try {
        val field = process.javaClass.getDeclaredField("pid").apply { isAccessible = true }
        field.getInt(process)
    } catch (_: Exception) {
        try {
            val method = process.javaClass.getMethod("pid")
            (method.invoke(process) as Long).toInt()
        } catch (_: Exception) {
            -1
        }
    }

    private companion object { val fileMutex = Any() }

    private fun <T> withLock(block: () -> T): T = synchronized(fileMutex) {
        layout.root.mkdirs()
        val channel = java.io.RandomAccessFile(layout.lock, "rw").channel
        val lock: FileLock = try { channel.lock() } catch (e: Exception) { channel.close(); throw e }
        try {
            block()
        } finally {
            lock.release(); channel.close()
        }
    }
}
