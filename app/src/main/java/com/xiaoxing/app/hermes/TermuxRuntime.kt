package com.xiaoxing.app.hermes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.UUID

/**
 * Termux 本机运行入口。
 *
 * 所有操作都通过固定的内置脚本 [SCRIPT_ASSET] 完成，经 Termux 的 RUN_COMMAND 服务交给
 * `$PREFIX/bin/bash` 执行；应用只发送五个固定操作之一，不接受任意命令或任意脚本。
 *
 * 部署阶段（后台 APP_SHELL）用 stdin 把脚本和令牌写入 Termux 专用目录；随后打开前台终端
 * 会话运行已部署脚本，让用户看到诊断输出（Termux 当前版本只把 RUN_COMMAND 的 stdin 交给
 * 后台 APP_SHELL，前台 TERMINAL_SESSION 会忽略 stdin，所以必须分两步）。
 *
 * 令牌只经 stdin 交付，不进入 Intent 参数、命令行参数或终端回显。脚本把 API 绑定在
 * 127.0.0.1:8642，并把配置与数据放在 `~/.hermes-xiaoxing`，不碰 `~/.hermes`。
 */
object TermuxRuntime {
    private const val TERMUX_PACKAGE = "com.termux"
    private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"

    private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    private const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"
    private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    private const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    private const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    private const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
    private const val EXTRA_COMMAND_HELP = "com.termux.RUN_COMMAND_COMMAND_HELP"

    /** RUN_COMMAND_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY */
    private const val SESSION_SWITCH_AND_OPEN = "0"
    private const val SCRIPT_ASSET = "hermes-local.sh"
    private const val TERMUX_BASH = "\$PREFIX/bin/bash"

    private const val TOKEN_MIN_LENGTH = 16
    private val TOKEN_ASCII = Regex("[!-~]{$TOKEN_MIN_LENGTH,4096}")
    private val ACTIONS = setOf("status", "start", "stop", "doctor", "setup")

    private const val HELP_URL =
        "https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent"

    /**
     * 前台终端里的固定引导：等待本次部署完成，再执行资产脚本的固定操作。
     * `§` 只用于避免在 Kotlin 原始字符串里转义 `$`。
     *
     * 参数：`$0` 固定标签，`$1` 固定操作，`$2` 本次部署随机标记。
     */
    private val WAITER = """
        set -u
        marker="§HOME/.hermes-xiaoxing/run/deploy.id"
        i=0
        while :; do
            if [ -f "§marker" ]; then
                got=${'$'}(cat "§marker" 2>/dev/null || true)
                if [ "§got" = "§2" ]; then
                    break
                fi
            fi
            i=${'$'}((i + 1))
            if [ "§i" -ge 200 ]; then
                printf '%s\n' "小星：本次 Termux 部署尚未完成。请确认已安装标准 Termux、授予 RUN_COMMAND 权限，并在 ~/.termux/termux.properties 中设置 allow-external-apps=true。" >&2
                exit 1
            fi
            sleep 0.1
        done
        f="§HOME/.hermes-xiaoxing/bin/hermes-local.sh"
        if [ ! -x "§f" ]; then
            printf '%s\n' "小星：Termux 固定脚本缺失，未执行任何操作。" >&2
            exit 1
        fi
        exec bash "§f" "§1"
    """.trimIndent().replace('§', '$')

    private val INSTRUCTIONS_RAW = """
        小星 · Hermes 本机（Termux）

        前提
        • 从 termux.dev 安装标准 Termux（包名 com.termux，标准前缀）。
        • 设备必须是 arm64-v8a / aarch64；官方包不支持其它架构或改包的 Termux。
        • 在 Termux 执行一次：
            echo 'allow-external-apps=true' >> ~/.termux/termux.properties
            termux-reload-settings
        • 在 Android 设置中授予小星「在 Termux 中运行命令」（com.termux.permission.RUN_COMMAND）权限。部分设备还需允许 Termux 悬浮窗或后台运行，否则前台终端会话可能无法自动打开。

        官方安装（官方文档当前标注 Termux 包不能可靠运行，只有 canary，stable 尚未发布；小星不会自动安装或升级）
            pkg install curl gnupg
            mkdir -p "§PREFIX/etc/apt/keyrings"
            curl -fsSL \
              https://hermes-assets.nousresearch.com/releases/termux/canary/key.asc \
              -o "§PREFIX/etc/apt/keyrings/hermes-agent.asc"
            gpg --show-keys --with-fingerprint "§PREFIX/etc/apt/keyrings/hermes-agent.asc"
            # 指纹必须为 C572 B5FD D1A2 9CCF A9A9 12B6 840B 0848 E139 156D；不一致就停止，不要关闭签名校验。
            printf '%s\n' "deb [signed-by=§PREFIX/etc/apt/keyrings/hermes-agent.asc] https://hermes-assets.nousresearch.com/releases/termux/canary hermes-canary main" \
              > "§PREFIX/etc/apt/sources.list.d/hermes-agent.list"
            pkg update
            pkg install hermes-agent

        使用
        1. 在环境设置里填写本机 API Token（至少 16 位可见 ASCII）。「启动」会把令牌经 RUN_COMMAND stdin 写入 ~/.hermes-xiaoxing/token（0600），不放进命令行参数，也不打印到终端。
        2. 首次使用先点「配置」（setup）运行官方 hermes setup。配置写入专用目录 ~/.hermes-xiaoxing，不使用也不修改 ~/.hermes。
        3. 「启动」把网关放到后台，API 仅监听 127.0.0.1:8642；日志在 ~/.hermes-xiaoxing/logs/gateway.log。应用会独立复查健康状态。startService 成功只表示请求已交给 Termux，不表示服务已就绪；前台终端会话能否自动打开还受系统后台启动限制。
        4. 「停止」只结束带小星随机身份标记、且 HERMES_HOME 匹配的进程，不使用全局 pkill；端口被未知进程占用时只报告，不结束进程。
        5. 本机配置固定共用 ~/.hermes-xiaoxing 与 127.0.0.1:8642；应用只应保留一个本机环境，避免多个环境争用同一目录和端口。

        限制
        Android 可能在息屏或内存紧张时回收后台 Termux 进程；wake-lock 和电池优化豁免只能降低风险，不保证 7×24 持续运行。官方 Termux 包当前只有 canary，且官方文档标注不可靠。
    """.trimIndent()

    /** 给设置页展示的接入说明，包含官方安装步骤、权限要求与当前已知限制。 */
    val instructions: String = INSTRUCTIONS_RAW.replace('§', '$')

    /** Termux 主包（com.termux）是否已安装。需要 manifest 的 `<queries>` 声明才能查询。 */
    @Suppress("DEPRECATION")
    fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** 设备是否为 64 位 ARM。官方 Hermes Termux 包只支持 arm64-v8a。 */
    fun supportedAbi(): Boolean = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" }

    /**
     * 部署固定脚本并打开前台 Termux 会话执行 [action]。
     *
     * @param action 只能是 status、start、stop、doctor、setup。
     * @param token 启动时必须提供（>=16 位可见 ASCII）；其它操作忽略。令牌不会出现在异常或日志中。
     *
     * @throws IllegalArgumentException 操作或令牌不合法。
     * @throws IllegalStateException Termux 未安装或拒绝启动请求。
     */
    fun launch(context: Context, action: String, token: String = "") {
        require(action in ACTIONS) { "仅支持 status、start、stop、doctor、setup 操作。" }
        check(installed(context)) { "未检测到标准 Termux（com.termux）。请先从 termux.dev 安装，并授予「在 Termux 中运行命令」权限。" }
        if (action == "start" || action == "setup") {
            check(supportedAbi()) { "官方 Hermes Termux 包仅支持 arm64-v8a（aarch64）；当前设备 ABI 不受支持。" }
        }

        val secret = if (action == "start") {
            require(token.length in TOKEN_MIN_LENGTH..4096 && TOKEN_ASCII.matches(token)) {
                "本机 API Token 需为至少 16 个可见 ASCII 字符（不含空格和换行），请先在环境设置中填写。"
            }
            token
        } else {
            ""
        }

        val script = context.assets.open(SCRIPT_ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
        require(script.isNotBlank()) { "应用内置的 Termux 脚本缺失。" }

        // 每次调用一个随机标记：部署完成（脚本与令牌都已原子替换）后最后写入该标记，
        // 前台会话只有看到本次标记才执行，避免读到上一次部署的旧脚本或旧令牌。
        val deployId = UUID.randomUUID().toString().replace("-", "")

        send(
            context,
            background = true,
            args = arrayOf("-s", "--", "deploy"),
            stdin = deployScript(script, secret, deployId),
            label = "小星 · 部署 Hermes 本机脚本",
            description = "将应用内置的固定 Hermes 脚本写入 Termux 专用目录 ~/.hermes-xiaoxing/bin。"
        )
        send(
            context,
            background = false,
            args = arrayOf("-c", WAITER, "xiaoxing-hermes", action, deployId),
            stdin = null,
            label = labelFor(action),
            description = "在前台终端运行小星内置的固定 Hermes 操作：$action。"
        )
    }

    private fun labelFor(action: String): String = when (action) {
        "status" -> "小星 · 查看 Hermes 本机状态"
        "start" -> "小星 · 启动 Hermes 本机网关"
        "stop" -> "小星 · 停止 Hermes 本机网关"
        "doctor" -> "小星 · Hermes 本机体检"
        else -> "小星 · 配置 Hermes 本机环境"
    }

    private fun send(
        context: Context,
        background: Boolean,
        args: Array<String>,
        stdin: String?,
        label: String,
        description: String
    ) {
        val intent = Intent(ACTION_RUN_COMMAND)
            .setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            .putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
            .putExtra(EXTRA_ARGUMENTS, args)
            .putExtra(EXTRA_BACKGROUND, background)
            .putExtra(EXTRA_COMMAND_LABEL, label)
            .putExtra(EXTRA_COMMAND_DESCRIPTION, description)
            .putExtra(EXTRA_COMMAND_HELP, "小星内置固定脚本，不接受任意命令。$HELP_URL")
        if (stdin != null) intent.putExtra(EXTRA_STDIN, stdin)
        if (!background) intent.putExtra(EXTRA_SESSION_ACTION, SESSION_SWITCH_AND_OPEN)

        try {
            context.startService(intent)
        } catch (_: Exception) {
            // 不转发原始异常：Intent extras 中可能含脚本内容，错误信息只需给用户可执行的提示。
            throw IllegalStateException(
                "Termux 未接受启动请求。请在 Termux 中启用 allow-external-apps=true，" +
                    "并在系统设置中授予小星「在 Termux 中运行命令」权限后重试。"
            )
        }
    }

    /**
     * 后台 APP_SHELL 的 stdin：以 quoted heredoc 原样写入资产脚本；
     * start 时同时把令牌写入 0600 文件；最后写入本次部署标记（原子 mv）。
     */
    private fun deployScript(script: String, secret: String, deployId: String): String {
        val scriptEnd = delimiterNotIn(script, "XIAOXING_SCRIPT")
        val tokenEnd = if (secret.isNotEmpty()) delimiterNotIn(script + secret, "XIAOXING_TOKEN") else null

        return buildString {
            appendLine("set -eu")
            appendLine("umask 077")
            appendLine("home=\"\${HOME:-/data/data/com.termux/files/home}\"")
            appendLine("hermes_home=\"\$home/.hermes-xiaoxing\"")
            appendLine("bin=\"\$hermes_home/bin\"")
            appendLine("mkdir -p \"\$bin\" \"\$hermes_home/run\" \"\$hermes_home/logs\"")
            appendLine("chmod 700 \"\$hermes_home\" \"\$bin\" \"\$hermes_home/run\" \"\$hermes_home/logs\"")
            appendLine("tmp=\"\$bin/.hermes-local.sh.new.\$\$\"")
            appendLine("tok_tmp=\"\$hermes_home/.token.new.\$\$\"")
            appendLine("marker_tmp=\"\$hermes_home/run/.deploy.id.new.\$\$\"")
            appendLine("trap 'rm -f \"\$tmp\" \"\$tok_tmp\" \"\$marker_tmp\"' EXIT")
            appendLine("cat > \"\$tmp\" <<'$scriptEnd'")
            append(script)
            if (!script.endsWith("\n")) append('\n')
            appendLine(scriptEnd)
            appendLine("chmod 700 \"\$tmp\"")
            appendLine("mv -f \"\$tmp\" \"\$bin/hermes-local.sh\"")
            if (tokenEnd != null) {
                appendLine("cat > \"\$tok_tmp\" <<'$tokenEnd'")
                appendLine(secret)
                appendLine(tokenEnd)
                appendLine("chmod 600 \"\$tok_tmp\"")
                appendLine("mv -f \"\$tok_tmp\" \"\$hermes_home/token\"")
            }
            // 标记必须最后写：前面所有文件已经就位，前台会话才可能退出等待。
            appendLine("printf '%s' '$deployId' > \"\$marker_tmp\"")
            appendLine("chmod 600 \"\$marker_tmp\"")
            appendLine("mv -f \"\$marker_tmp\" \"\$hermes_home/run/deploy.id\"")
            appendLine("trap - EXIT")
        }
    }

    private fun delimiterNotIn(content: String, prefix: String): String {
        while (true) {
            val candidate = prefix + "_" + UUID.randomUUID().toString().replace("-", "")
            if (!content.contains(candidate)) return candidate
        }
    }
}
