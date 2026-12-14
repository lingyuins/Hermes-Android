package com.xiaoxing.app.hermes.runtime

import java.io.File

/**
 * 小星内置 Hermes 本机运行时的阶段状态机。
 *
 * 流转只允许向“更近一步可用”的方向走；失败进入 [Failed] 后可重试（回到触发前的
 * 持久化阶段重放），任何状态下都不写入半成品目录、不报告未验证的就绪。
 */
enum class LocalPhase(val label: String) {
    NotInstalled("未安装"),
    Downloading("下载运行时"),
    Verifying("校验"),
    Extracting("解压"),
    InstallingHermes("安装 Hermes"),
    WaitingModel("已安装，未运行"),
    Starting("启动中"),
    Running("运行中"),
    Stopping("停止中"),
    Failed("失败"),
}

data class LocalRuntimeStatus(
    val phase: LocalPhase = LocalPhase.NotInstalled,
    /** 当前阶段可读描述，例如下载百分比或失败原因；不含 token/key。 */
    val detail: String = "",
    /** 受限日志尾部（最多 [MAX_LOG_LINES] 行，已脱敏）。 */
    val log: List<String> = emptyList(),
    val runtimeVersion: String = "",
    val apiOnly: Boolean = false,
) {
    val summary: String
        get() = if (phase == LocalPhase.Running && apiOnly) "运行中 · API 兼容模式" else phase.label

    val busy: Boolean
        get() = phase in setOf(
            LocalPhase.Downloading, LocalPhase.Verifying, LocalPhase.Extracting,
            LocalPhase.InstallingHermes, LocalPhase.Starting, LocalPhase.Stopping,
        )

    fun advance(phase: LocalPhase, detail: String = ""): LocalRuntimeStatus {
        require(phase != LocalPhase.Failed) { "use fail() for failures" }
        return copy(phase = phase, detail = detail, apiOnly = phase == LocalPhase.Running && apiOnly)
    }

    fun fail(reason: String): LocalRuntimeStatus {
        require(reason.isNotBlank())
        return copy(phase = LocalPhase.Failed, detail = reason.take(500), apiOnly = false)
    }

    fun appendLog(line: String): LocalRuntimeStatus =
        copy(log = (log + redact(line)).takeLast(MAX_LOG_LINES))

    companion object {
        const val MAX_LOG_LINES = 200
        private val SECRET = Regex(
            """(?i)(["']?[\w.-]*(?:key|token|secret|password|authorization|credential)[\w.-]*["']?\s*[:=]\s*)('[^']*'|"[^"]*"|bearer[ \t]+[^\s,;&}]+|[^\s,;&}]+)""",
        )
        private val BEARER = Regex("(?i)bearer[ \t]+[^\\s]+")
        fun redact(line: String): String {
            val fieldsRedacted = SECRET.replace(line) { match ->
                val value = match.groupValues[2]
                val quote = value.firstOrNull()?.takeIf { it == '\"' || it == '\'' }
                match.groupValues[1] + (quote?.toString() ?: "") + "***" + (quote?.toString() ?: "")
            }
            return BEARER.replace(fieldsRedacted, "Bearer ***")
        }
    }
}

/** 磁盘布局：runtime 目录归应用所有；home 目录归用户（配置、会话、key）。 */
class LocalRuntimeLayout(baseDir: File) {
    val root: File = File(baseDir, "hermes-runtime")
    val staging: File = File(root, "staging")
    val rootfs: File = File(root, "rootfs")
    val home: File = File(root, "home")
    val logs: File = File(root, "logs")
    val lock: File = File(root, "install.lock")
    val pidFile: File = File(root, "gateway.pid")
    val markerValue: String = "xiaoxing-hermes-gateway"

    fun installedMarker(): File = File(rootfs, ".xiaoxing-installed")

    fun ensureDirs() {
        logs.mkdirs(); home.mkdirs()
    }
}
