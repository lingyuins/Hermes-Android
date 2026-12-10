package com.xiaoxing.app.hermes.runtime

import java.io.File

object HermesInstaller {
    class InstallFailed(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

    data class Result(val rootfs: File, val hermesHome: File, val env: Map<String, String>)

    fun install(
        rootfs: File,
        hermesHome: File,
        token: String,
        provider: String,
        model: String,
        providerKey: String,
        apiHost: String = "127.0.0.1",
        apiPort: Int = 8642,
        download: (File) -> Unit = { throw UnsupportedOperationException("download not implemented") },
    ): Result {
        require(apiHost == "127.0.0.1") { "API server must bind to loopback" }
        require(apiPort == 8642) { "API server port is fixed to 8642" }
        val target = File(rootfs, "opt/hermes")
        val home = hermesHome.apply { mkdirs() }
        try {
            download(target)
        } catch (e: Exception) {
            throw InstallFailed("download failed", e)
        }
        writeConfig(home, provider, model, apiHost, apiPort)
        writeEnv(home, providerKey, apiHost, apiPort)
        return Result(rootfs, home, env = mapOf("HERMES_HOME" to home.absolutePath))
    }

    private fun writeConfig(home: File, provider: String, model: String, apiHost: String, apiPort: Int) {
        val config = File(home, "config.yaml")
        config.writeText(buildString {
            appendLine("api_server:")
            appendLine("  enabled: true")
            appendLine("  host: \"$apiHost\"")
            appendLine("  port: $apiPort")
            appendLine("provider: \"$provider\"")
            appendLine("model: \"$model\"")
        })
    }

    private fun writeEnv(home: File, providerKey: String, apiHost: String, apiPort: Int) {
        val env = File(home, ".env")
        env.writeText(buildString {
            appendLine("API_SERVER_ENABLED=true")
            appendLine("API_SERVER_HOST=$apiHost")
            appendLine("API_SERVER_PORT=$apiPort")
            appendLine("API_SERVER_KEY=\"$providerKey\"")
        })
    }
}
