package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

class HermesInstallerTest {
    private val token = "gateway-token-0123456789"
    private val openAiKey = "sk-openai-fixture-key"
    private val anthropicKey = "sk-ant-fixture-key"

    @Test
    fun installWritesGatewayAndProviderConfigToDisk() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        val result = install(
            rootfs = rootfs,
            home = home,
            token = token,
            provider = "openai",
            model = "gpt-4.1",
            providerKey = openAiKey,
        )

        val env = readEnv(home)
        assertEquals("true", env["API_SERVER_ENABLED"])
        assertEquals("127.0.0.1", env["API_SERVER_HOST"])
        assertEquals("8642", env["API_SERVER_PORT"])
        assertEquals(token, env["API_SERVER_KEY"])
        assertEquals(openAiKey, env["OPENAI_API_KEY"])
        assertNull("provider key must not become the gateway key", env["ANTHROPIC_API_KEY"])

        val config = File(home, "config.yaml").readText()
        assertEquals("openai-api", yaml(config, "model", "provider"))
        assertEquals("gpt-4.1", yaml(config, "model", "default"))
        assertEquals("https://api.openai.com/v1", yaml(config, "model", "base_url"))
        assertEquals("codex_responses", yaml(config, "model", "api_mode"))
        assertEquals("true", yaml(config, "platforms", "api_server", "enabled"))
        assertEquals("127.0.0.1", yaml(config, "platforms", "api_server", "host"))
        assertEquals("8642", yaml(config, "platforms", "api_server", "port"))
        assertNull("old root-level api_server must not be written", yaml(config, "api_server"))
        assertFalse(config.contains(token))
        assertFalse(config.contains(openAiKey))
        assertEquals(home.absolutePath, result.env["HERMES_HOME"])
        assertTrue(File(rootfs, "opt/hermes").isDirectory)
    }

    @Test
    fun mapsAnthropicToItsOwnCredentialVariable() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(
            rootfs = rootfs,
            home = home,
            token = token,
            provider = "claude",
            model = "claude-sonnet-4-6",
            providerKey = anthropicKey,
        )

        val env = readEnv(home)
        assertEquals(token, env["API_SERVER_KEY"])
        assertEquals(anthropicKey, env["ANTHROPIC_API_KEY"])
        assertNull(env["OPENAI_API_KEY"])

        val config = File(home, "config.yaml").readText()
        assertEquals("anthropic", yaml(config, "model", "provider"))
        assertEquals("claude-sonnet-4-6", yaml(config, "model", "default"))
        assertEquals("anthropic_messages", yaml(config, "model", "api_mode"))
        assertEquals("", yaml(config, "model", "base_url"))
    }

    @Test
    fun emptyReconfigureKeepsUserProviderModelAndKeys() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        val configBefore = File(home, "config.yaml").readText()
        val envBefore = File(home, ".env").readText()

        install(rootfs, home, token = "", provider = "", model = "", providerKey = "")

        assertEquals(envBefore, File(home, ".env").readText())
        assertEquals(configBefore, File(home, "config.yaml").readText())
        val env = readEnv(home)
        assertEquals(token, env["API_SERVER_KEY"])
        assertEquals(openAiKey, env["OPENAI_API_KEY"])
        assertEquals("openai-api", yaml(File(home, "config.yaml").readText(), "model", "provider"))
        assertEquals("gpt-4.1", yaml(File(home, "config.yaml").readText(), "model", "default"))
    }

    @Test
    fun reconfigurePreservesUnrelatedConfigAndEnv() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        home.mkdirs()
        val oldGatewayKey = "old-gateway-key-012345"
        File(home, "config.yaml").writeText(
            """
            # user-owned top-level config
            display:
              compact: true
            model:
              provider: "openai-api"
              default: "gpt-4.1"
              base_url: "https://api.openai.com/v1"
              api_mode: "chat_completions"
              context_length: 131072
              streaming: false
            platforms:
              telegram:
                enabled: false
              api_server:
                enabled: true
                host: "127.0.0.1"
                port: 8642
                direct_model_requests: true
                extra:
                  model_routes:
                    mini:
                      model: "mini-model"
                      provider: "openrouter"
            custom_top: keep
            """.trimIndent() + "\n",
        )
        File(home, ".env").writeText(
            """
            # user-owned env
            API_SERVER_ENABLED=true
            API_SERVER_KEY=$oldGatewayKey
            OPENAI_API_KEY=old-openai-key
            OTHER_SETTING=keep
            """.trimIndent() + "\n",
        )

        install(rootfs, home, "new-gateway-key-012345", "anthropic", "claude-sonnet-4-6", anthropicKey)

        val config = File(home, "config.yaml").readText()
        assertEquals("anthropic", yaml(config, "model", "provider"))
        assertEquals("claude-sonnet-4-6", yaml(config, "model", "default"))
        assertEquals("anthropic_messages", yaml(config, "model", "api_mode"))
        assertEquals("", yaml(config, "model", "base_url"))
        assertEquals("131072", yaml(config, "model", "context_length"))
        assertEquals("false", yaml(config, "model", "streaming"))
        assertEquals("true", yaml(config, "display", "compact"))
        assertEquals("false", yaml(config, "platforms", "telegram", "enabled"))
        assertEquals("true", yaml(config, "platforms", "api_server", "direct_model_requests"))
        assertEquals("mini-model", yaml(config, "platforms", "api_server", "extra", "model_routes", "mini", "model"))
        assertEquals("openrouter", yaml(config, "platforms", "api_server", "extra", "model_routes", "mini", "provider"))
        assertEquals("keep", yaml(config, "custom_top"))

        val env = readEnv(home)
        assertEquals("new-gateway-key-012345", env["API_SERVER_KEY"])
        assertEquals(anthropicKey, env["ANTHROPIC_API_KEY"])
        assertEquals("old-openai-key", env["OPENAI_API_KEY"])
        assertEquals("keep", env["OTHER_SETTING"])
        assertTrue(File(home, ".env").readText().contains("# user-owned env"))
        assertFalse(File(home, "config.yaml").readText().contains(anthropicKey))
    }

    @Test
    fun blankProviderKeyUpdateKeepsExistingProviderCredential() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        install(rootfs, home, "new-gateway-token-0123", "openai", "gpt-5", providerKey = "")

        val env = readEnv(home)
        assertEquals(openAiKey, env["OPENAI_API_KEY"])
        assertEquals("new-gateway-token-0123", env["API_SERVER_KEY"])
        val config = File(home, "config.yaml").readText()
        assertEquals("gpt-5", yaml(config, "model", "default"))
        assertEquals("openai-api", yaml(config, "model", "provider"))
    }

    @Test
    fun providerKeyWithoutProviderUsesExistingProviderMapping() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        val configBefore = File(home, "config.yaml").readText()

        install(rootfs, home, token = "", provider = "", model = "", providerKey = "sk-openai-rotated")

        val env = readEnv(home)
        assertEquals(token, env["API_SERVER_KEY"])
        assertEquals("sk-openai-rotated", env["OPENAI_API_KEY"])
        assertEquals(configBefore, File(home, "config.yaml").readText())
    }

    @Test
    fun unknownProviderIsRejectedWithoutTouchingFiles() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        val configBefore = File(home, "config.yaml").readText()
        val envBefore = File(home, ".env").readText()

        assertThrows(HermesInstaller.UnsupportedProvider::class.java) {
            install(rootfs, home, token, "openai-codex", "gpt-5", "oauth-only")
        }
        assertThrows(HermesInstaller.UnsupportedProvider::class.java) {
            install(rootfs, home, token, "invented-provider", "some-model", "some-key")
        }

        assertEquals(configBefore, File(home, "config.yaml").readText())
        assertEquals(envBefore, File(home, ".env").readText())
    }

    @Test
    fun invalidValuesDoNotCorruptConfigOrEnv() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        val configBefore = File(home, "config.yaml").readText()
        val envBefore = File(home, ".env").readText()

        val invalidCalls = listOf<() -> Unit>(
            { install(rootfs, home, token, "openai\nAPI_SERVER_KEY=evil", "gpt-4.1", openAiKey) },
            { install(rootfs, home, token, "openai", "gpt-4.1\nprovider: evil", openAiKey) },
            { install(rootfs, home, token, "openai", "gpt-4.1", "sk-key\nEVIL=1") },
            { install(rootfs, home, "token\nEVIL=1", "openai", "gpt-4.1", openAiKey) },
            { install(rootfs, home, token, "openai\n", "gpt-4.1", openAiKey) },
        )
        for (call in invalidCalls) {
            assertThrows(IllegalArgumentException::class.java) { call() }
            assertEquals(configBefore, File(home, "config.yaml").readText())
            assertEquals(envBefore, File(home, ".env").readText())
        }
        val leftovers = home.listFiles().orEmpty().filter { it.name.contains(".tmp") }
        assertTrue("temporary files must be cleaned up: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun rejectsNonLoopbackBeforeDownloading() {
        val rootfs = tempDir()
        var downloaded = false
        assertThrows(IllegalArgumentException::class.java) {
            install(
                rootfs,
                File(rootfs, "home/xiaoxing"),
                token,
                "openai",
                "gpt-4.1",
                openAiKey,
                apiHost = "0.0.0.0",
                download = { downloaded = true },
            )
        }
        assertFalse("validation must run before download", downloaded)
        assertTrue(rootfs.listFiles().orEmpty().none { it.name == "opt" })
    }

    @Test
    fun downloadFailureWritesNothing() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        assertThrows(HermesInstaller.InstallFailed::class.java) {
            install(
                rootfs,
                home,
                token,
                "openai",
                "gpt-4.1",
                openAiKey,
                download = { throw java.io.IOException("network down") },
            )
        }
        assertFalse(File(home, "config.yaml").exists())
        assertFalse(File(home, ".env").exists())
    }

    @Test
    fun sensitiveFilesAreOwnerOnlyOnPosix() {
        val rootfs = tempDir()
        val home = File(rootfs, "home/xiaoxing")
        install(rootfs, home, token, "openai", "gpt-4.1", openAiKey)
        assumeTrue(Files.getFileStore(home.toPath()).supportsFileAttributeView("posix"))

        val expected = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        assertEquals(expected, Files.getPosixFilePermissions(File(home, ".env").toPath()))
        assertEquals(expected, Files.getPosixFilePermissions(File(home, "config.yaml").toPath()))
    }

    private fun install(
        rootfs: File,
        home: File,
        token: String,
        provider: String,
        model: String,
        providerKey: String,
        apiHost: String = "127.0.0.1",
        apiPort: Int = 8642,
        download: (File) -> Unit = { it.mkdirs() },
    ): HermesInstaller.Result = HermesInstaller.install(
        rootfs = rootfs,
        hermesHome = home,
        token = token,
        provider = provider,
        model = model,
        providerKey = providerKey,
        apiHost = apiHost,
        apiPort = apiPort,
        download = download,
    )

    private fun tempDir(): File = Files.createTempDirectory("runtime-installer").toFile()

    private fun readEnv(home: File): Map<String, String> = File(home, ".env").readLines()
        .mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
            val body = trimmed.removePrefix("export ")
            val separator = body.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            body.substring(0, separator).trim() to body.substring(separator + 1).trim().removeSurrounding("\"")
        }
        .toMap()

    private fun yaml(text: String, vararg path: String): String? {
        val lines = text.split("\n")
        var start = 0
        var end = lines.size
        var parentIndent = -1
        for ((index, key) in path.withIndex()) {
            val indent = if (parentIndent < 0) 0 else parentIndent + 2
            val found = (start until end).firstOrNull { i ->
                val trimmed = lines[i].trim()
                val lineIndent = lines[i].indexOfFirst { it != ' ' }
                trimmed.isNotEmpty() && !trimmed.startsWith("#") &&
                    lineIndent == indent && (trimmed == "$key:" || trimmed.startsWith("$key: "))
            } ?: return null
            if (index == path.lastIndex) {
                return lines[found].substringAfter(':', "").trim()
                    .removeSurrounding("\"")
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
            start = found + 1
            end = (start until end).firstOrNull { i ->
                val trimmed = lines[i].trim()
                trimmed.isNotEmpty() && !trimmed.startsWith("#") && lines[i].indexOfFirst { it != ' ' } <= indent
            } ?: end
            parentIndent = indent
        }
        return null
    }
}
