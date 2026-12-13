package com.xiaoxing.app.hermes.runtime

object GatewayEndpoint {
    const val PORT = 8642
    const val HOST = "127.0.0.1"
    const val MARKER_ENV = "XIAOXING_HERMES_GATEWAY_ID"

    class NotInstalled : IllegalStateException("运行时未安装")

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

    /** 健康检查：HTTP GET /health 才算就绪。由调用方注入 HTTP。 */
    fun healthy(fetch: (path: String) -> Int): Boolean = try {
        fetch("/health") == 200
    } catch (_: Exception) {
        false
    }
}
