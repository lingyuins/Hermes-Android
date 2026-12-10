package com.xiaoxing.app.hermes.runtime

/**
 * 生成 guest 侧固定 shell 脚本。脚本内容只由应用代码决定；token、provider key 经
 * 权限受限文件注入，不进入命令行参数或日志。
 */
object GuestScripts {

    /**
     * 在 PRoot 内安装固定版本的 Hermes：先装 git/ca-certificates，再克隆 pinned commit，
     * 校验 pnpm-lock 摘要后用 uv 同步锁定依赖。网络失败或校验失败时非零退出。
     */
    fun installHermes(manifest: RuntimeManifest): String = """
        set -eu
        export HOME=/home/xiaoxing
        export PATH=/opt/tools/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        export DEBIAN_FRONTEND=noninteractive
        apt-get update
        apt-get install -y --no-install-recommends debconf apt-utils
        dpkg --configure -a
        apt-get install -y --no-install-recommends git ca-certificates
        mkdir -p /opt/hermes
        if [ ! -d /opt/hermes/.git ]; then
            git clone --filter=blob:none https://github.com/NousResearch/hermes-agent.git /opt/hermes
        fi
        cd /opt/hermes
        git fetch --depth 1 origin ${manifest.hermes.commit}
        git checkout --detach ${manifest.hermes.commit}
        echo "${manifest.hermes.pmLockSha256}  pnpm-lock.yaml" | sha256sum -c -
        uv sync --locked --frozen
    """.trimIndent() + "\n"

    /** 以固定参数启动 Hermes 网关：loopback + 固定端口，token 经环境变量注入。 */
    fun runGateway(): String = """
        set -eu
        export HOME=/home/xiaoxing
        export HERMES_HOME=/home/xiaoxing
        export PATH=/opt/tools/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        cd /opt/hermes
        exec uv run hermes gateway run --replace
    """.trimIndent() + "\n"
}
