package com.xiaoxing.app.hermes.runtime

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.channels.FileLock

/**
 * 本机运行时引擎：应用私有目录下的下载、校验、解压、Hermes 安装、PRoot 启动/停止。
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

    fun isInstalled(): Boolean = layout.installedMarker().isFile && layout.rootfs.isDirectory

    fun installedVersion(): String =
        layout.installedMarker().takeIf { it.isFile }?.readText()?.trim().orEmpty()

    /** 读取受限日志尾部，供 UI 展示；不含 token。 */
    fun logTail(lines: Int = 50): List<String> =
        File(layout.logs, "gateway.log").takeIf { it.isFile }
            ?.readLines()?.takeLast(lines)?.map { LocalRuntimeStatus.redact(it) }.orEmpty()

    /**
     * 下载 + 校验 + 解压 + 安装 Hermes。全过程在 [report] 中报告阶段与进度。
     * 幂等：已安装且版本匹配时直接返回；中断后重入会清理 staging 重来。
     */
    fun install(token: String, report: (LocalPhase, String) -> Unit) {
        require(token.length >= 16) { "token 太短" }
        layout.ensureDirs()
        val abi = abi()
        if (isInstalled() && installedVersion() == manifest.runtimeVersion) {
            report(LocalPhase.WaitingModel, "已安装 ${manifest.runtimeVersion}")
            return
        }
        withLock {
            if (isInstalled() && installedVersion() == manifest.runtimeVersion) return@withLock
            layout.staging.deleteRecursively()
            layout.staging.mkdirs()
            try {
                downloadUbuntuBase(abi, report)
                extractProot(abi, report)
                downloadTools(abi, report)
                report(LocalPhase.Extracting, "解压 rootfs")
                swapRootfs()
                report(LocalPhase.InstallingHermes, "安装 Hermes ${manifest.hermes.version}")
                runGuestScript(GuestScripts.installHermes(manifest), token, report)
                writeGuestConfig(token)
                File(layout.root, ".installed").writeText(manifest.runtimeVersion)
                report(LocalPhase.WaitingModel, "安装完成")
            } catch (e: Exception) {
                // 失败时保留缓存目录供下次复用；只清理解压中间产物 staging。
                layout.staging.deleteRecursively()
                throw e
            }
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

    /** 写入 guest 配置：API server loopback + token（0600）。不含 provider key。 */
    fun writeGuestConfig(token: String, provider: String = "", model: String = "", providerKey: String = "") {
        HermesInstaller.install(
            rootfs = layout.rootfs,
            hermesHome = layout.home,
            token = token,
            provider = provider,
            model = model,
            providerKey = providerKey,
            download = { target -> target.mkdirs() },
        )
        // .env 含 API_SERVER_KEY=token；确保权限 0600。
        File(layout.home, ".env").setReadable(false, false)
        File(layout.home, ".env").setReadable(true, true)
    }

    /** 启动网关：前台服务调用；阻塞直到健康检查通过或失败。 */
    fun startGateway(token: String, report: (String) -> Unit): Process {
        check(isInstalled()) { throw ProotLauncher.NotInstalled() }
        if (ProotLauncher.portListening()) throw RuntimeProcessOwnership.PortInUse(ProotLauncher.PORT)
        val proot = prootBinary()
        val script = "run-gateway.sh"
        File(layout.scripts, script).writeText(GuestScripts.runGateway())
        val argv = ProotLauncher.prootArgv(layout, proot, script)
        val builder = ProcessBuilder(argv)
        builder.environment().putAll(prootEnv(token))
        builder.redirectErrorStream(true)
        val log = File(layout.logs, "gateway.log")
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        report("启动 PRoot 进程")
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

    // ---- 下载与解压 ----

    private fun downloadUbuntuBase(abi: String, report: (LocalPhase, String) -> Unit) {
        val archive = manifest.ubuntu.archives.getValue(abi)
        report(LocalPhase.Downloading, "Ubuntu ${manifest.ubuntu.version} base（约 ${archive.bytes / 1024 / 1024} MB）")
        fetch(archive.file, "${manifest.ubuntu.baseUrl}/${archive.file}", archive.sha256, archive.bytes, { pct ->
            report(LocalPhase.Downloading, "Ubuntu base $pct%")
        }) { msg ->
            report(LocalPhase.Downloading, msg)
        }
        report(LocalPhase.Verifying, "Ubuntu base")
        BufferedInputStream(File(cache(), archive.file).inputStream()).use {
            RuntimeInstaller.verifySha256(abi, "ubuntu", archive.file, it, manifest)
        }
    }

    private fun extractProot(abi: String, report: (LocalPhase, String) -> Unit) {
        val debs = manifest.proot.debs.getValue(abi)
        report(LocalPhase.Downloading, "PRoot ${manifest.proot.version}")
        val files = debs.all.map { deb ->
            val url = "${manifest.proot.debBaseUrl}/${debDir(deb.file)}/${deb.file}"
            fetch(deb.file, url, deb.sha256, -1) { msg -> report(LocalPhase.Downloading, msg) }
        }
        report(LocalPhase.Extracting, "PRoot")
        val dest = layout.proot.apply { deleteRecursively(); mkdirs() }
        for (file in files) {
            BufferedInputStream(file.inputStream()).use {
                ArchiveSupport.undeb(it, dest)
            }
        }
        prootBinary().setExecutable(true, true)
        prootLoader().setExecutable(true, true)
    }

    /** PRoot 二进制：Termux deb 解出的路径含 Termux 前缀。 */
    private fun prootBinary(): File =
        File(layout.proot, "data/data/com.termux/files/usr/bin/proot")

    /** PRoot 依赖库目录（libtalloc、libandroid-shmem）。 */
    private fun prootLibDir(): File =
        File(layout.proot, "data/data/com.termux/files/usr/lib")

    /** PRoot loader：Termux proot 在非 Termux 前缀下必须用 PROOT_LOADER 显式指定。 */
    private fun prootLoader(): File =
        File(layout.proot, "data/data/com.termux/files/usr/libexec/proot/loader")

    /** 注入 PRoot 进程的环境：身份/token + 动态库搜索路径 + loader + 可写 tmp。 */
    private fun prootEnv(token: String): MutableMap<String, String> {
        val env = ProotLauncher.env(token, layout.markerValue).toMutableMap()
        env["LD_LIBRARY_PATH"] = prootLibDir().absolutePath
        env["PROOT_LOADER"] = prootLoader().absolutePath
        // guest 内 /tmp 由 rootfs 提供；host 侧 proot 需要可写 tmp 做 ELF 加载。
        env["PROOT_TMP_DIR"] = layout.prootTmp().apply { mkdirs() }.absolutePath
        // Android 11+ 内核 seccomp 拦截 faccessat2/fchmodat2，dpkg 权限检查与解压管道因此失败。
        // 禁用 PRoot 的 seccomp 加速，改回 ptrace 模拟以支持新系统调用。
        env["PROOT_NO_SECCOMP"] = "1"
        return env
    }

    private fun downloadTools(abi: String, report: (LocalPhase, String) -> Unit) {
        // 最小工具集：uv + python standalone；git 通过 rootfs 内 apt 安装。
        report(LocalPhase.Downloading, "Python/uv 工具链")
        val tools = manifest.toolsSection
        val files = tools.map { (name, target) ->
            name to fetch(target.file, "${target.url}/${target.file}", target.sha256, -1) { msg ->
                report(LocalPhase.Downloading, msg)
            }
        }
        report(LocalPhase.Extracting, "工具链")
        val dest = File(layout.staging, "tools").apply { mkdirs() }
        for ((_, file) in files) {
            val wrapper = when {
                file.name.endsWith(".tar.gz") || file.name.endsWith(".tgz") -> ArchiveSupport.Wrapper.GZIP
                file.name.endsWith(".tar.xz") -> ArchiveSupport.Wrapper.XZ
                else -> ArchiveSupport.Wrapper.NONE
            }
            BufferedInputStream(file.inputStream()).use { ArchiveSupport.untar(it, dest, wrapper) }
        }
    }

    private fun swapRootfs() {
        val rootfsTarget = File(layout.staging, "rootfs")
        rootfsTarget.mkdirs()
        val archive = File(cache(), manifest.ubuntu.archives.getValue(abi()).file)
        BufferedInputStream(archive.inputStream()).use {
            ArchiveSupport.untar(it, rootfsTarget, ArchiveSupport.Wrapper.GZIP)
        }
        // 移入工具链。
        val toolsSrc = File(layout.staging, "tools")
        if (toolsSrc.isDirectory) {
            toolsSrc.copyRecursively(File(rootfsTarget, "opt/tools"), overwrite = true)
        }
        layout.ensureDirs()
        RuntimeInstaller.atomicSwap(rootfsTarget, layout.rootfs, layout.backup)
    }

    private fun runGuestScript(script: String, token: String, report: (LocalPhase, String) -> Unit) {
        val name = "install-${System.currentTimeMillis()}.sh"
        File(layout.scripts, name).writeText(script)
        val proot = prootBinary()
        val argv = ProotLauncher.prootArgv(layout, proot, name)
        val builder = ProcessBuilder(argv)
        builder.environment().putAll(prootEnv(token))
        builder.redirectErrorStream(true)
        val process = builder.start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        if (code != 0) {
            throw ProotLauncher.StartFailed("guest 安装脚本退出码 $code：${output.takeLast(400)}")
        }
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
        file.startsWith("proot") -> "p/proot"
        file.startsWith("libtalloc") -> "libt/libtalloc"
        file.startsWith("libandroid-shmem") -> "liba/libandroid-shmem"
        else -> ""
    }

    private fun debKind(file: String): String = when {
        file.startsWith("proot") -> "proot"
        file.startsWith("libtalloc") -> "libtalloc"
        else -> "libandroid-shmem"
    }

    private val RuntimeManifest.toolsSection: List<Pair<String, ToolTarget>>
        get() {
            val abi = abi()
            return listOf("uv", "python").map { name ->
                name to ToolTarget(toolFile(name, abi), toolSha(name, abi), toolUrl(name, abi))
            }
        }

    private fun toolSha(tool: String, abi: String): String = toolsJson.getJSONObject(tool).getJSONObject("targets").getJSONObject(abi).getString("sha256")
    private fun toolUrl(tool: String, abi: String): String = toolsJson.getJSONObject(tool).getJSONObject("targets").getJSONObject(abi).getString("url")
    private fun toolFile(tool: String, abi: String): String = toolsJson.getJSONObject(tool).getJSONObject("targets").getJSONObject(abi).getString("file")

    private val toolsJson: JSONObject by lazy {
        JSONObject(
            context.assets.open("runtime-manifest.json").use { it.readBytes().toString(Charsets.UTF_8) },
        ).getJSONObject("tools")
    }

    private data class ToolTarget(val file: String, val sha256: String, val url: String)
}
