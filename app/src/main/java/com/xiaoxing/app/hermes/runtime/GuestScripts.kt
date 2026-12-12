package com.xiaoxing.app.hermes.runtime

/**
 * 生成 guest 侧固定 shell 脚本。脚本内容只由应用代码决定；token、provider key 经
 * 权限受限文件注入，不进入命令行参数或日志。
 */
object GuestScripts {

    /** 以固定参数启动 Hermes 网关：loopback + 固定端口，token 经环境变量注入。 */
    fun runGateway(): String = """
        set -eu
        printf '\n--- 小星启动 Hermes 网关 · EUID=%s ---\n' "${'$'}EUID"
        export USER=xiaoxing LOGNAME=xiaoxing
        export HOME=/home/xiaoxing
        export HERMES_HOME=/home/xiaoxing
        export PATH=/opt/tools/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        export UV_LINK_MODE=copy
        cd /opt/hermes
        exec /opt/hermes/.venv/bin/hermes gateway run --replace
    """.trimIndent() + "\n"
}
