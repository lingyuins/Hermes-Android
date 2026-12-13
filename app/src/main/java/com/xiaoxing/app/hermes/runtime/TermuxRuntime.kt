package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The two immutable aarch64 packages are extracted under our own UID. No external Termux install. */
object TermuxRuntime {
    const val CONFIG_SCHEMA = 56 // hermes_cli/config_defaults.py in the pinned canary
    const val LEGACY_VERSION = "hermes-0.23.6-canary.20261204T064749Z-termux-arm64-r1"
    const val VERSION = "hermes-0.23.6-canary.20261204T064749Z-termux-arm64-r2"
    private const val USR = "data/data/com.termux/files/usr"
    private const val ROOT = "$USR/lib/hermes-agent"
    private const val PYTHON = "$ROOT/tools/python/$USR"
    data class Package(val file: String, val url: String, val bytes: Long, val sha256: String)
    val packages = listOf(
        Package("hermes.deb",
            "https://hermes-assets.nousresearch.com/releases/termux/canary/pool/canary.20261204T064749Z-v0.23.6/h/hermes-agent_0.23.6~canary.20261204T064749Z-1_aarch64.deb",
            197113628, "b1c2341c89587aca39c32e1518d79e8c7520bc6dfa09f7800202b672754fbc2b"),
        Package("bash.deb", "https://packages.termux.dev/apt/termux-main/pool/main/b/bash/bash_5.3.20_aarch64.deb",
            956852, "26b5b3ab5b0ac0e3b372ac1e7ddd89270519c1eb25b88fe4175485c2de8086b2"),
    )

    fun verify(pkg: Package, input: InputStream) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        var size = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            size += n
            digest.update(buf, 0, n)
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        check(size == pkg.bytes && hash == pkg.sha256) { "${pkg.file} 完整性检查失败" }
    }

    // The canary disables lazy installs on Android. Its venv already contains the other
    // dependencies, but neither the Anthropic SDK nor docstring-parser.
    internal fun installModelSdk(dir: File, open: (String) -> InputStream) {
        val wheels = listOf(
            Package("anthropic-0.125.0-py3-none-any.whl", "", 1184067,
                "3486013602eca76d8b12540764e53654f02cf4951110bca86cf06e67428a9f21"),
            Package("docstring_parser-0.18.0-py3-none-any.whl", "", 22484,
                "b3fcbed555c47d8479be0796ef7e19c2670d428d72e96da63f3a40122860374b"),
        )
        val destination = File(dir, "$ROOT/xiaoxing-sdk")
        val staging = File(dir, "$ROOT/xiaoxing-sdk.staging")
        val backup = File(dir, "$ROOT/xiaoxing-sdk.previous")
        try {
            if (staging.exists()) check(staging.deleteRecursively())
            if (backup.exists()) {
                if (destination.exists()) check(backup.deleteRecursively())
                else check(backup.renameTo(destination)) { "无法恢复现有模型客户端" }
            }
            check(staging.mkdirs())
            for (wheel in wheels) {
                val bytes = open("model-sdk/${wheel.file}").use { it.readBytes() }
                verify(wheel, bytes.inputStream())
                java.util.zip.ZipInputStream(bytes.inputStream()).use { archive ->
                    while (true) {
                        val entry = archive.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val file = File(staging, entry.name)
                        check(file.canonicalFile.toPath().startsWith(staging.canonicalFile.toPath()))
                        file.parentFile!!.mkdirs()
                        file.outputStream().use { archive.copyTo(it) }
                    }
                }
            }
            check(!destination.exists() || destination.renameTo(backup)) { "无法备份现有模型客户端" }
            check(staging.renameTo(destination)) { "无法激活模型客户端" }
            if (backup.exists()) check(backup.deleteRecursively())
        } catch (failure: Throwable) {
            if (!destination.exists() && backup.exists()) {
                runCatching { check(backup.renameTo(destination)) { "无法恢复现有模型客户端" } }
                    .onFailure(failure::addSuppressed)
            }
            throw failure
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun validPython(dir: File): Boolean {
        val python = File(dir, "$ROOT/venv/bin/python")
        val bundled = File(dir, "$PYTHON/bin/python3.14")
        return runCatching {
            bundled.isFile && python.canExecute() &&
                bundled.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath()) &&
                Files.isSameFile(python.toPath(), bundled.toPath())
        }.getOrDefault(false)
    }

    fun ready(dir: File): Boolean = runCatching {
        val launcher = File(dir, "$USR/bin/hermes")
        launcher.isFile && launcher.canExecute() && launcher.length() in 1..65536L &&
            '\r' !in launcher.readText() && File(dir, "$USR/bin/xiaoxing-gateway.py").isFile &&
            File(dir, "$USR/bin/bash").canExecute() && validPython(dir) &&
            File(dir, "$ROOT/app/hermes_cli/main.py").isFile
    }.getOrDefault(false)

    // r1 and r2 share the same packages. Replace the app-owned entry points atomically,
    // then commit the marker last. An interrupted upgrade can be retried without a download.
    fun upgrade(layout: LocalRuntimeLayout, script: String, gateway: String, probe: () -> Unit) {
        val dir = layout.rootfs
        check(layout.installedMarker().readText().trim() == LEGACY_VERSION && validPython(dir)) {
            "旧运行时 Python 校验失败，请重新安装"
        }
        fun replace(dest: File, content: ByteArray, executable: Boolean = false) {
            val tmp = File.createTempFile("upgrade-", ".tmp", dest.parentFile)
            try {
                tmp.writeBytes(content)
                if (executable) check(tmp.setExecutable(true, true))
                Files.move(tmp.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
        val launcher = File(dir, "$USR/bin/hermes")
        val gatewayScript = File(dir, "$USR/bin/xiaoxing-gateway.py")
        val marker = layout.installedMarker()
        val previousLauncher = launcher.readBytes()
        val previousGateway = gatewayScript.readBytes()
        val previousMarker = marker.readBytes()
        val launcherWasExecutable = launcher.canExecute()
        try {
            replace(launcher, script.replace("\r\n", "\n").toByteArray(), true)
            replace(gatewayScript, gateway.replace("\r\n", "\n").toByteArray())
            check(ready(dir)) { "旧运行时不完整，请重新安装" }
            probe()
            replace(marker, VERSION.toByteArray())
        } catch (failure: Throwable) {
            runCatching { replace(launcher, previousLauncher, launcherWasExecutable) }
                .onFailure(failure::addSuppressed)
            runCatching { replace(gatewayScript, previousGateway) }
                .onFailure(failure::addSuppressed)
            runCatching { replace(marker, previousMarker) }
                .onFailure(failure::addSuppressed)
            throw failure
        }
    }

    fun prepare(dir: File, script: String, gateway: String) {
        check(validPython(dir)) { "Termux Python 路径无效" }
        val bin = File(dir, "$USR/bin")
        File(bin, "xiaoxing-gateway.py").writeText(gateway)
        File(bin, "hermes").apply {
            writeText(script.replace("\r\n", "\n"))
            check(setExecutable(true, true)) { "无法设置启动脚本权限" }
        }
        Files.createSymbolicLink(File(bin, "sh").toPath(), java.nio.file.Paths.get("bash"))
        relocate(dir, dir)
        check(ready(dir)) { "Termux 运行时不完整" }
    }

    fun relocate(dir: File, destination: File) {
        val cfg = File(dir, "$ROOT/venv/pyvenv.cfg")
        val lines = cfg.readLines()
        check(lines.count { it.startsWith("home = ") } == 1) { "Python 虚拟环境格式异常" }
        cfg.writeText(lines.joinToString("\n", postfix = "\n") {
            if (it.startsWith("home = ")) "home = ${File(destination, "$PYTHON/bin").absolutePath}" else it
        })
    }

    fun command(layout: LocalRuntimeLayout, dir: File, token: String? = null): ProcessBuilder {
        val prefix = File(dir, USR)
        val home = File(layout.root, "user").apply { mkdirs() }
        val tmp = File(layout.root.parentFile, "tmp").apply { mkdirs() }
        val args = if (token == null) listOf("--xiaoxing-check") else listOf("gateway", "run")
        val builder = ProcessBuilder(listOf("/system/bin/sh", File(prefix, "bin/hermes").absolutePath) + args)
        builder.directory(home)
        with(builder.environment()) {
            put("PREFIX", prefix.absolutePath)
            put("HOME", home.absolutePath)
            put("HERMES_HOME", layout.home.absolutePath)
            put("TMPDIR", tmp.absolutePath)
            if (token != null) putAll(GatewayEndpoint.env(token, layout.markerValue))
        }
        return builder.redirectErrorStream(true)
    }

    fun probe(layout: LocalRuntimeLayout, dir: File) {
        val log = File(layout.logs, "check.log")
        log.delete()
        val proc = command(layout, dir).start()
        val writer = RuntimeLog.pump(proc, log)
        try {
            check(proc.waitFor(120, TimeUnit.SECONDS)) { "原生运行时自检超时" }
            writer.join(1000)
            check(proc.exitValue() == 0) {
                val error = RuntimeLog.tail(log, 10).joinToString("\n").takeLast(420)
                "原生自检失败（${proc.exitValue()}） ${LocalRuntimeStatus.redact(error)}"
            }
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
    }
}
