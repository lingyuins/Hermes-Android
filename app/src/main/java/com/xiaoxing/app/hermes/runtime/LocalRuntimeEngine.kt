package com.xiaoxing.app.hermes.runtime

import android.content.Context
import android.os.Build
import com.xiaoxing.app.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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

    fun isInstalled(): Boolean = layout.installedMarker().isFile && layout.rootfs.isDirectory &&
        (!BuildConfig.EMBEDDED_TERMUX || (installedVersion() == TermuxRuntime.VERSION && TermuxRuntime.ready(layout.rootfs)))

    fun apiOnly(): Boolean = BuildConfig.EMBEDDED_TERMUX && File(layout.home, ".xiaoxing-api-only").isFile

    fun installedVersion(): String =
        layout.installedMarker().takeIf { it.isFile }?.readText()?.trim().orEmpty()

    /** 读取受限日志尾部，供 UI 展示；不含 token。 */
    fun logTail(lines: Int = 50): List<String> =
        (if (BuildConfig.EMBEDDED_TERMUX) tail("check.log", 15) else emptyList()) + tail("gateway.log", lines)

    private fun tail(name: String, lines: Int): List<String> =
        File(layout.logs, name).takeIf { it.isFile }
            ?.let { file ->
                java.io.RandomAccessFile(file, "r").use { reader ->
                    val size = minOf(reader.length(), 64L * 1024).toInt()
                    val offset = reader.length() - size
                    reader.seek(offset)
                    val bytes = ByteArray(size)
                    reader.readFully(bytes)
                    String(bytes, Charsets.UTF_8).lines().drop(if (offset > 0) 1 else 0)
                        .filter { it.isNotBlank() }.takeLast(lines).map { LocalRuntimeStatus.redact(it).take(1200) }
                }
            }.orEmpty()

    /**
     * 下载 + 校验 + 解压 + 安装 Hermes。全过程在 [report] 中报告阶段与进度。
     * 幂等：已安装且版本匹配时直接返回；中断后重入会清理 staging 重来。
     */
    fun install(token: String, report: (LocalPhase, String) -> Unit) {
        require(token.length >= 16) { "token 太短" }
        layout.ensureDirs()
        val abi = abi()
        withLock {
            if (BuildConfig.EMBEDDED_TERMUX) {
                require(abi == "arm64-v8a") { "原生版需要 ARM64 设备" }
                installTermux(token, report)
                return@withLock
            }
            if (isInstalled() && installedVersion() == manifest.runtimeVersion) {
                if (!proot.ready()) extractProot(abi, report)
                report(LocalPhase.WaitingModel, "已安装 ${manifest.runtimeVersion}")
                return@withLock
            }
            layout.staging.deleteRecursively()
            check(layout.staging.mkdirs()) { "cannot create runtime staging directory" }
            var swapped = false
            try {
                val rootfsSpec = manifest.prebuiltRootfs
                    ?: throw IllegalStateException("此 APK 未绑定已发布的预制 rootfs；请使用运行时发布工作流生成的 APK")
                val archive = rootfsSpec.archives.getValue(abi)
                report(LocalPhase.Downloading, "下载预制 Hermes 运行环境")
                val downloaded = fetch(archive.file, rootfsSpec.url(abi), archive.sha256, archive.bytes) { msg ->
                    report(LocalPhase.Downloading, msg)
                }
                extractProot(abi, report)
                val candidate = File(layout.staging, "rootfs")
                report(LocalPhase.Extracting, "校验并解压预制 rootfs")
                downloaded.inputStream().use { RuntimeRootfsInstaller.extract(it, candidate) }
                writeGuestConfig(token, rootfs = candidate)
                File(candidate, ".xiaoxing-installed").writeText(manifest.runtimeVersion)
                RuntimeInstaller.atomicSwap(candidate, layout.rootfs, layout.backup)
                swapped = true
                check(isInstalled() && installedVersion() == manifest.runtimeVersion) { "cannot verify activated runtime" }
                swapped = false // The version marker moves atomically with the complete rootfs.
                RuntimeInstaller.commitSwap(layout.backup)
                report(LocalPhase.WaitingModel, "安装完成")
            } catch (failure: Throwable) {
                if (swapped) RuntimeInstaller.rollbackSwap(layout.rootfs, layout.backup)
                layout.staging.deleteRecursively()
                throw failure
            }
        }
    }

    private fun installTermux(token: String, report: (LocalPhase, String) -> Unit) {
        if (isInstalled()) {
            writeGuestConfig(token)
            report(LocalPhase.WaitingModel, "已安装 ${TermuxRuntime.VERSION}")
            return
        }
        layout.staging.deleteRecursively()
        check(layout.staging.mkdirs()) { "无法创建原生运行时暂存目录" }
        try {
            check(layout.root.usableSpace >= 1400L * 1024 * 1024) { "空间不足，请至少留出 1.5 GB" }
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
                    ArchiveSupport.undeb(it, layout.staging)
                }
            }
            val script = context.assets.open("termux-hermes.sh").bufferedReader().use { it.readText() }
            val gateway = context.assets.open("termux-gateway.py").bufferedReader().use { it.readText() }
            TermuxRuntime.prepare(layout.staging, script, gateway)
            report(LocalPhase.InstallingHermes, "自检 Bash、Python 和 Hermes API Server")
            TermuxRuntime.probe(layout, layout.staging)
            TermuxRuntime.relocate(layout.staging, layout.rootfs)
            writeGuestConfig(token, rootfs = layout.staging)
            File(layout.staging, ".xiaoxing-installed").writeText(TermuxRuntime.VERSION)
            RuntimeInstaller.atomicSwap(layout.staging, layout.rootfs, layout.backup)
            if (!isInstalled()) {
                if (layout.backup.exists()) RuntimeInstaller.rollbackSwap(layout.rootfs, layout.backup)
                else layout.rootfs.deleteRecursively()
                error("原生运行时激活失败")
            }
            RuntimeInstaller.commitSwap(layout.backup)
            report(LocalPhase.WaitingModel, "原生运行时自检通过")
        } finally {
            layout.staging.deleteRecursively()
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
        report("下载 $name")
        download(url, cached, expectedBytes, progress)
        if (!sha256(cached).equals(sha256, ignoreCase = true)) {
            cached.delete()
            throw RuntimeInstaller.ChecksumMismatch(abi(), "download", name)
        }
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

    /** Write guest configuration into the active or staged rootfs without changing the user home. */
    fun writeGuestConfig(token: String, provider: String = "", model: String = "", providerKey: String = "", rootfs: File = layout.rootfs) {
        HermesInstaller.install(
            rootfs = rootfs,
            hermesHome = layout.home,
            token = token,
            provider = provider,
            model = model,
            providerKey = providerKey,
            initialSchemaVersion = if (BuildConfig.EMBEDDED_TERMUX) TermuxRuntime.CONFIG_SCHEMA else null,
            download = { target -> if (!BuildConfig.EMBEDDED_TERMUX) target.mkdirs() },
        )
        val envFile = File(layout.home, ".env")
        envFile.setReadable(false, false)
        envFile.setReadable(true, true)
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
                if (!proot.ready()) extractProot(abi()) { _, detail -> report(detail) }
            }
            val script = "run-gateway.sh"
            File(layout.scripts, script).writeText(GuestScripts.runGateway())
            val argv = ProotLauncher.prootArgv(layout, proot.binary, script)
            ProcessBuilder(argv).apply { environment().putAll(prootEnv(token)) }
        }
        builder.redirectErrorStream(true)
        val log = File(layout.logs, "gateway.log")
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        if (!BuildConfig.EMBEDDED_TERMUX) report("启动 PRoot 进程")
        val process = builder.start()
        layout.pidFile.writeText(pidOf(process).toString())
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
        conn.connectTimeout = 3000; conn.readTimeout = 3000
        return try {
            conn.responseCode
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


    private fun extractProot(abi: String, report: (LocalPhase, String) -> Unit) {
        val debs = manifest.proot.debs.getValue(abi)
        report(LocalPhase.Downloading, "PRoot ${manifest.proot.version}")
        val files = debs.all.map { deb ->
            val url = "${manifest.proot.debBaseUrl}/${debDir(deb.file)}/${deb.file}"
            fetch(deb.file, url, deb.sha256, -1) { msg -> report(LocalPhase.Downloading, msg) }
        }
        report(LocalPhase.Extracting, "PRoot")
        ProotFiles.install(layout, files)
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


    private fun download(url: String, dest: File, expectedBytes: Long, progress: (Int) -> Unit) {
        val conn = openFollowingRedirects(url)
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}: $url" }
            val length = if (expectedBytes > 0) expectedBytes else conn.contentLength.toLong()
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        check(expectedBytes <= 0 || total + n <= expectedBytes) { "文件超出预期大小" }
                        out.write(buf, 0, n); total += n
                        if (length > 0) progress(((total * 100) / length).toInt())
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 打开连接并跟随重定向（GitHub release → CDN）。最多 5 跳；每跳都要求 HTTPS，
     * 不降级到 HTTP。内容信任不依赖 URL：下载后由 manifest SHA-256 校验。
     */
    private fun openFollowingRedirects(url: String, hops: Int = 0): HttpURLConnection {
        require(hops < 5) { "重定向过多：$url" }
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        return when (conn.responseCode) {
            in 300..399 -> {
                val location = conn.getHeaderField("Location")
                    ?: throw IllegalStateException("HTTP ${conn.responseCode} 无 Location：$url")
                conn.disconnect()
                val next = URI(url).resolve(location).toASCIIString()
                require(next.startsWith("https://")) { "拒绝非 HTTPS 重定向：$next" }
                openFollowingRedirects(next, hops + 1)
            }
            else -> conn
        }
    }

    private fun <T> withLock(block: () -> T): T {
        layout.root.mkdirs()
        val channel = java.io.RandomAccessFile(layout.lock, "rw").channel
        val lock: FileLock = channel.lock()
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
