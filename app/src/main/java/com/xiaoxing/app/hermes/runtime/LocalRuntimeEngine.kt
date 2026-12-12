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
 * 本机运行时引擎：安装 Termux 原生包或预制 PRoot 环境，配置 Hermes，并管理网关进程。
 *
 * 所有方法都是阻塞的，调用方须在后台线程执行；并发由 [lock] 文件锁 + 调用方串行化保证。
 * 失败 fail-closed：staging 不完整时不切换 rootfs，已启动进程身份不匹配时不杀。
 */
class LocalRuntimeEngine(private val context: Context) {
    val layout = LocalRuntimeLayout(context.filesDir)

    private val transaction = RuntimeTransaction(layout)
    private val manifest: RuntimeManifest by lazy {
        RuntimeManifest.fromJson(
            JSONObject(
                context.assets.open("runtime-manifest.json").use {
                    it.readBytes().toString(Charsets.UTF_8)
                },
            ),
        )
    }

    fun abi(): String = Build.SUPPORTED_ABIS.firstOrNull { it in RuntimeManifest.SUPPORTED_ABIS }
        ?: throw UnsupportedOperationException(
            "设备 ABI 不受支持：${Build.SUPPORTED_ABIS.joinToString()}（仅支持 arm64-v8a、x86_64）",
        )

    fun isInstalled(): Boolean = !transaction.interrupted && layout.installedMarker().isFile && layout.rootfs.isDirectory &&
        (!BuildConfig.EMBEDDED_TERMUX || (installedVersion() == TermuxRuntime.VERSION && TermuxRuntime.ready(layout.rootfs)))

    fun apiOnly(): Boolean = BuildConfig.EMBEDDED_TERMUX && File(layout.home, ".xiaoxing-api-only").isFile

    fun installedVersion(): String =
        layout.installedMarker().takeIf { it.isFile }?.readText()?.trim().orEmpty()

    /** 读取受限日志尾部，供 UI 展示；不含 token。 */
    fun logTail(lines: Int = 50): List<String> =
        (if (BuildConfig.EMBEDDED_TERMUX) tail("check.log", 15) else emptyList()) + tail("gateway.log", lines)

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
        val abi = abi()
        withLock {
            transaction.recover()
            if (BuildConfig.EMBEDDED_TERMUX) {
                require(abi == "arm64-v8a") { "原生版需要 ARM64 设备" }
                installTermux(token, report)
                return@withLock
            }
            if (isInstalled() && installedVersion() == manifest.runtimeVersion) {
                if (!proot.ready()) repairProot(abi, token, report) else configure(token)
                report(LocalPhase.WaitingModel, "已安装 ${manifest.runtimeVersion}")
                return@withLock
            }
            removeTree(layout.staging)
            check(layout.staging.mkdirs()) { "cannot create runtime staging directory" }
            try {
                val rootfsSpec = manifest.prebuiltRootfs
                    ?: throw IllegalStateException("此 APK 未绑定已发布的预制 rootfs；请使用运行时发布工作流生成的 APK")
                val archive = rootfsSpec.archives.getValue(abi)
                val remaining = remainingBytes(archive.file, archive.bytes)
                val unpack = maxOf(1500L * 1024 * 1024, archive.bytes.coerceIn(0, 10_000_000_000L) * 3)
                RuntimeInstaller.requireSpace(unpack + remaining, layout.root.usableSpace)
                report(LocalPhase.Downloading, "下载预制 Hermes 运行环境")
                val downloaded = fetch(archive.file, rootfsSpec.url(abi), archive.sha256, archive.bytes) { msg ->
                    report(LocalPhase.Downloading, msg)
                }
                val staged = LocalRuntimeLayout(layout.staging)
                staged.ensureDirs()
                extractProot(abi, report, staged)
                val candidate = File(layout.staging, "rootfs")
                report(LocalPhase.Extracting, "校验并解压预制 rootfs")
                downloaded.inputStream().use { RuntimeRootfsInstaller.extract(it, candidate) }
                File(candidate, ".xiaoxing-installed").writeText(manifest.runtimeVersion)
                configure(token, candidate, staged.proot) {
                    check(installedVersion() == manifest.runtimeVersion && proot.ready()) { "运行时激活失败" }
                    RuntimeRootfsInstaller.validate(layout.rootfs)
                }
                report(LocalPhase.WaitingModel, "安装完成")
            } finally { removeTree(layout.staging) }
        }
    }

    private fun remainingBytes(name: String, expected: Long): Long {
        if (expected <= 0) return 512L * 1024 * 1024
        val present = maxOf(File(cache(), name).length(), File(cache(), "$name.part").length())
        return (expected - present).coerceAtLeast(0)
    }

    private fun installTermux(token: String, report: (LocalPhase, String) -> Unit) {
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

    /** 持久缓存目录：下载的归档按文件名存放，命中（存在且 SHA-256 匹配）则复用。 */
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
            throw RuntimeInstaller.ChecksumMismatch(abi(), "download", name)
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

    fun writeGuestConfig(token: String, provider: String = "", model: String = "", providerKey: String = "") = withLock {
        transaction.recover()
        configure(token, provider = provider, model = model, providerKey = providerKey)
    }

    private fun configure(token: String, candidate: File? = null, stagedProot: File? = null,
                          provider: String = "", model: String = "", providerKey: String = "", verify: () -> Unit = {}) {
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
                initialSchemaVersion = if (BuildConfig.EMBEDDED_TERMUX) TermuxRuntime.CONFIG_SCHEMA else null,
                download = {},
            )
            transaction.activate(candidate, stagedProot, config, verify)
        } finally { removeTree(config) }
    }

    /** 启动网关：前台服务调用；阻塞直到健康检查通过或失败。 */
    fun startGateway(token: String, report: (String) -> Unit): Process {
        check(isInstalled()) { throw ProotLauncher.NotInstalled() }
        if (ProotLauncher.portListening()) throw RuntimeProcessOwnership.PortInUse(ProotLauncher.PORT)
        val builder = if (BuildConfig.EMBEDDED_TERMUX) {
            report("启动 Termux 原生网关")
            TermuxRuntime.command(layout, layout.rootfs, token)
        } else {
            // 已安装设备可直接自动启动，未必再次进入 install()。
            if (!proot.ready()) withLock {
                if (!proot.ready()) repairProot(abi(), token) { _, detail -> report(detail) }
            }
            val script = "run-gateway.sh"
            File(layout.scripts, script).writeText(GuestScripts.runGateway())
            val argv = ProotLauncher.prootArgv(layout, proot.binary, script)
            ProcessBuilder(argv).apply { environment().putAll(prootEnv(token)) }
        }
        builder.redirectErrorStream(true)
        val log = File(layout.logs, "gateway.log")

        if (!BuildConfig.EMBEDDED_TERMUX) report("启动 PRoot 进程")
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
            if (ProotLauncher.healthy(::healthCode)) return true
            Thread.sleep(500)
        }
        return false
    }

    private fun healthCode(path: String): Int {
        val conn = URI("http://${ProotLauncher.HOST}:${ProotLauncher.PORT}$path").toURL()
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
        if (!ProotLauncher.ownsProcess(pid, layout.markerValue, ::readEnviron)) return false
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

    // ---- Extract prebuilt runtime; package-manager writes stay in the release build environment. ----


    private fun repairProot(abi: String, token: String, report: (LocalPhase, String) -> Unit) {
        transaction.recover()
        removeTree(layout.staging)
        RuntimeInstaller.requireSpace(32L * 1024 * 1024, layout.root.usableSpace)
        val staged = LocalRuntimeLayout(layout.staging)
        try {
            staged.ensureDirs()
            extractProot(abi, report, staged)
            configure(token, stagedProot = staged.proot) { check(proot.ready()) }
        } finally { removeTree(layout.staging) }
    }

    private fun extractProot(abi: String, report: (LocalPhase, String) -> Unit, target: LocalRuntimeLayout) {
        val debs = manifest.proot.debs.getValue(abi)
        report(LocalPhase.Downloading, "PRoot ${manifest.proot.version}")
        val files = debs.all.map { deb ->
            val url = "${manifest.proot.debBaseUrl}/${debDir(deb.file)}/${deb.file}"
            fetch(deb.file, url, deb.sha256, -1) { msg -> report(LocalPhase.Downloading, msg) }
        }
        report(LocalPhase.Extracting, "PRoot")
        ProotFiles.install(target, files)
    }

    private val proot = ProotFiles(layout.proot)

    /** 注入 PRoot 进程的环境：身份/token + 动态库搜索路径 + loader + 可写 tmp。 */
    private fun prootEnv(token: String): MutableMap<String, String> {
        val env = ProotLauncher.env(token, layout.markerValue).toMutableMap()
        env["LD_LIBRARY_PATH"] = proot.lib.absolutePath
        env["PROOT_LOADER"] = proot.loader.absolutePath
        // guest 内 /tmp 由 rootfs 提供；host 侧 proot 需要可写 tmp 做 ELF 加载。
        env["PROOT_TMP_DIR"] = layout.prootTmp().apply { mkdirs() }.absolutePath
        // Keep PRoot's syscall path compatible with the Android application sandbox.
        env["PROOT_NO_SECCOMP"] = "1"
        return env
    }


    private fun <T> withLock(block: () -> T): T {
        layout.root.mkdirs()
        val channel = java.io.RandomAccessFile(layout.lock, "rw").channel
        val lock: FileLock = try { channel.lock() } catch (e: Exception) { channel.close(); throw e }
        return try {
            block()
        } finally {
            lock.release(); channel.close()
        }
    }

    private fun debDir(file: String): String = when {
        file.startsWith("proot_") -> "p/proot"
        file.startsWith("libtalloc_") -> "libt/libtalloc"
        file.startsWith("libandroid-shmem_") -> "liba/libandroid-shmem"
        else -> throw IllegalArgumentException("unknown pinned PRoot dependency")
    }
}
