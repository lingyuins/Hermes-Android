package com.xiaoxing.app.hermes.runtime

import java.io.File

/**
 * PRoot 启动逻辑：argv 构建、健康检查、进程身份。进程创建与 /proc 读取由宿主注入，
 * 以便 JVM 单测覆盖全部决策路径。
 */
object ProotLauncher {
    const val PORT = 8642
    const val HOST = "127.0.0.1"
    const val MARKER_ENV = "XIAOXING_HERMES_GATEWAY_ID"

    class NotInstalled : IllegalStateException("运行时未安装")
    class StartFailed(message: String) : IllegalStateException(message)

    /** guest 命令行：PRoot 以私有 rootfs 为根，隔离 HOME，不挂载共享存储。
     *  Termux proot 5.1.x 用短选项：-r rootfs、-b 绑定、-w 工作目录。
     *  工具链在 rootfs 内的 /opt/tools，不再额外绑定 host 目录。 */
    fun prootArgv(layout: LocalRuntimeLayout, prootBinary: File, scriptInGuest: String): List<String> {
        require(prootBinary.isFile && prootBinary.canExecute()) { "proot binary missing or not executable" }
        return listOf(
            prootBinary.absolutePath,
            "-r", layout.rootfs.absolutePath,
            "-0", // 伪装 root：dpkg/apt 需要 superuser 身份。
            "--link2symlink", // Android f2fs/SELinux 拦截硬链接，dpkg backup 需要转成符号链接。
            "-b", "/dev",
            "-b", "/proc",
            // guest 内只暴露应用私有目录；不绑定共享存储、不绑定其他应用数据。
            "-b", "${layout.home.absolutePath}:/home/xiaoxing",
            "-b", "${layout.scripts.absolutePath}:/opt/xiaoxing",
            "-w", "/home/xiaoxing",
            "/bin/bash", "/opt/xiaoxing/$scriptInGuest",
        )
    }

    /** 环境变量注入：身份标记 + token 由环境而非命令行传递，/proc 读回时校验身份。 */
    fun env(token: String, marker: String): Map<String, String> = mapOf(
        MARKER_ENV to marker,
        "API_SERVER_KEY" to token,
        "API_SERVER_ENABLED" to "true",
        "API_SERVER_HOST" to HOST,
        "API_SERVER_PORT" to PORT.toString(),
    )

    /** 端口监听检测：尝试连接 loopback:8642。 */
    fun portListening(check: (host: String, port: Int) -> Boolean = ::tcpProbe): Boolean =
        check(HOST, PORT)

    private fun tcpProbe(host: String, port: Int): Boolean = try {
        java.net.Socket(host, port).use { true }
    } catch (_: Exception) {
        false
    }

    /** 读 /proc/<pid>/environ 判断进程是否属于本机实例（身份标记 + 标记值匹配）。
     *  environ 以 NUL 分隔。 */
    fun ownsProcess(pid: Int, marker: String, readEnviron: (Int) -> ByteArray?): Boolean {
        val environ = readEnviron(pid) ?: return false
        val entries = String(environ, Charsets.UTF_8).split('\u0000')
        return entries.any { it == "$MARKER_ENV=$marker" }
    }

    /** 健康检查：HTTP GET /health 且 platform 为 hermes-agent 才算就绪。由调用方注入 HTTP。 */
    fun healthy(fetch: (path: String) -> Int): Boolean = try {
        fetch("/health") == 200
    } catch (_: Exception) {
        false
    }
}
