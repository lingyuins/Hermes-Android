package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HermesInstallerTest {
    @Test
    fun installsPinnedHermesAndWritesConfig() {
        val rootfs = Files.createTempDirectory("rootfs").toFile()
        val home = File(rootfs, "home/xiaoxing")
        val token = "test-token-1234567890"
        val env = HermesInstaller.install(
            rootfs = rootfs,
            hermesHome = home,
            token = token,
            provider = "openai",
            model = "gpt-4.1",
            providerKey = "sk-test-123",
            download = { target -> target.mkdirs() },
        )
        assertTrue(File(rootfs, "opt/hermes").exists())
        assertTrue(File(home, ".env").exists())
        assertTrue(File(home, "config.yaml").exists())
        val config = File(home, "config.yaml").readText()
        assertTrue(config.contains("api_server"))
        assertTrue(config.contains("127.0.0.1"))
        assertTrue(config.contains("8642"))
        assertFalse(config.contains(token))
        assertFalse(env.env["HERMES_HOME"].toString().contains(token))
    }

    @Test
    fun refusesNonLoopbackApiServerHost() {
        val rootfs = Files.createTempDirectory("rootfs").toFile()
        assertThrows(IllegalArgumentException::class.java) {
            HermesInstaller.install(
                rootfs = rootfs,
                hermesHome = File(rootfs, "home/xiaoxing"),
                token = "test-token-1234567890",
                provider = "openai",
                model = "gpt-4.1",
                providerKey = "sk-test-123",
                apiHost = "0.0.0.0",
            )
        }
    }

    @Test
    fun failsWhenDownloadFails() {
        val rootfs = Files.createTempDirectory("rootfs").toFile()
        assertThrows(HermesInstaller.InstallFailed::class.java) {
            HermesInstaller.install(
                rootfs = rootfs,
                hermesHome = File(rootfs, "home/xiaoxing"),
                token = "test-token-1234567890",
                provider = "openai",
                model = "gpt-4.1",
                providerKey = "sk-test-123",
                download = { throw java.io.IOException("network down") },
            )
        }
    }
}
