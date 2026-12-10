package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test

class GuestScriptsTest {
    private val manifest = RuntimeManifest(
        runtimeVersion = "test",
        hermes = HermesSpec(version = "1.0.0", commit = "abc123", pmLockSha256 = "0".repeat(64)),
        ubuntu = UbuntuSpec("24.04", "https://x", emptyMap()),
        proot = ProotSpec("5", "https://x", emptyMap()),
    )

    @Test
    fun installScriptPinsCommitAndVerifiesLock() {
        val script = GuestScripts.installHermes(manifest)
        assertTrue(script.contains("git checkout --detach abc123"))
        assertTrue(script.contains("sha256sum -c"))
        assertTrue(script.contains("uv sync --locked --frozen"))
        assertTrue(script.contains("set -eu"))
    }

    @Test
    fun runGatewayUsesUvAndReplace() {
        val script = GuestScripts.runGateway()
        assertTrue(script.contains("uv run hermes gateway run --replace"))
        assertTrue(script.contains("HERMES_HOME=/home/xiaoxing"))
    }
}
