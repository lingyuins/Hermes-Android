package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProotLauncherTest {
    private fun layout(): LocalRuntimeLayout = LocalRuntimeLayout(Files.createTempDirectory("rt").toFile())

    @Test
    fun argvBindsOnlyPrivateDirsAndFixedScript() {
        val dir = layout()
        dir.rootfs.mkdirs(); dir.home.mkdirs(); dir.tools.mkdirs(); dir.scripts.mkdirs()
        val proot = File(Files.createTempDirectory("bin").toFile(), "proot").apply { writeText(""); setExecutable(true) }
        val argv = ProotLauncher.prootArgv(dir, proot, "run-gateway.sh")
        val joined = argv.joinToString(" ")
        assertTrue(joined.contains("-r "))
        assertTrue(joined.contains("-b /dev"))
        assertTrue(joined.contains(":/home/xiaoxing"))
        assertTrue(joined.endsWith("/bin/bash /opt/xiaoxing/run-gateway.sh"))
        // 工具链在 rootfs 内，不再绑定 host tools；不暴露共享存储。
        assertFalse(joined.contains("/opt/tools:"))
        assertFalse(joined.contains("/sdcard"))
        assertFalse(joined.contains("termux", ignoreCase = true))
    }

    @Test
    fun gatewayKeepsAppUidAndHermesRootGuard() {
        val dir = layout()
        try {
            val executable = File(dir.root.parentFile, "proot").apply {
                writeText("")
                setExecutable(true)
            }
            val argv = ProotLauncher.prootArgv(dir, executable, "run-gateway.sh")
            assertFalse(argv.any { it in setOf("-0", "--root-id", "-i", "--change-id") || it.startsWith("--change-id=") })
            assertFalse(ProotLauncher.env("test-token", "marker").containsKey("HERMES_ALLOW_ROOT_GATEWAY"))
            assertFalse(GuestScripts.runGateway().contains("HERMES_ALLOW_ROOT_GATEWAY"))
        } finally {
            dir.root.parentFile!!.deleteRecursively()
        }
    }

    @Test
    fun envCarriesMarkerAndTokenNotInArgv() {
        val env = ProotLauncher.env("tok1234567890123", "marker-x")
        assertEquals("marker-x", env[ProotLauncher.MARKER_ENV])
        assertEquals("tok1234567890123", env["API_SERVER_KEY"])
    }

    @Test
    fun ownsProcessMatchesExactMarkerEntry() {
        val sep = '\u0000'
        val environ = "A=1${sep}${ProotLauncher.MARKER_ENV}=marker-x${sep}B=2".toByteArray()
        assertTrue(ProotLauncher.ownsProcess(1, "marker-x") { environ })
        assertFalse(ProotLauncher.ownsProcess(1, "other") { environ })
        assertFalse(ProotLauncher.ownsProcess(1, "marker-x") { null })
    }

    @Test
    fun healthyRequires200() {
        assertTrue(ProotLauncher.healthy { 200 })
        assertFalse(ProotLauncher.healthy { 401 })
        assertFalse(ProotLauncher.healthy { throw java.io.IOException() })
    }
}
