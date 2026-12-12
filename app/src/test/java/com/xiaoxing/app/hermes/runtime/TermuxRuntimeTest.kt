package com.xiaoxing.app.hermes.runtime

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxRuntimeTest {
    @get:Rule val work = TemporaryFolder()

    @Test fun launchesAsAppUidWithoutSecretInArguments() {
        val layout = LocalRuntimeLayout(work.root)
        val secret = "private-0123456789"
        val run = TermuxRuntime.command(layout, layout.rootfs, secret)
        assertEquals(listOf("gateway", "run"), run.command().takeLast(2))
        assertEquals("/system/bin/sh", run.command().first())
        assertFalse(run.command().joinToString().contains(secret))
        assertEquals(secret, run.environment()["API_SERVER_KEY"])
        assertEquals("127.0.0.1", run.environment()["API_SERVER_HOST"])
        assertEquals(layout.home.path, run.environment()["HERMES_HOME"])
        assertTrue(run.environment()["PREFIX"]!!.startsWith(layout.rootfs.path + "/"))
        assertNull(run.environment()["HERMES_ALLOW_ROOT_GATEWAY"])
        val check = TermuxRuntime.command(layout, layout.staging)
        assertEquals("--xiaoxing-check", check.command().last())
        assertNull(check.environment()["API_SERVER_KEY"])
    }

    @Test fun nativeConfigVersionIsOnlySetForNewFiles() {
        val layout = LocalRuntimeLayout(work.root)
        fun configure() = HermesInstaller.install(layout.rootfs, layout.home, "1234567890123456", "", "", "",
            initialSchemaVersion = TermuxRuntime.CONFIG_SCHEMA) {}
        configure()
        val config = File(layout.home, "config.yaml")
        assertTrue(config.readText().contains("_config_version: 56"))
        config.writeText("_config_version: 55\n")
        configure()
        assertTrue(config.readText().startsWith("_config_version: 55"))
        assertEquals("API_SERVER_KEY=*** Bearer ***", LocalRuntimeStatus.redact("API_SERVER_KEY=abc== Bearer abc123"))
    }

    @Test fun rejectsCorruption() {
        val pkg = TermuxRuntime.packages.first().copy(bytes = 3)
        assertThrows(IllegalStateException::class.java) { TermuxRuntime.verify(pkg, "bad".byteInputStream()) }
        assertThrows(IllegalStateException::class.java) { TermuxRuntime.prepare(work.root, "", "") }
    }

    private fun tempConfig(layout: LocalRuntimeLayout): File {
        val config = File(layout.root, "config.staging")
        HermesInstaller.install(layout.staging, config, "1234567890123456", "", "", "",
            initialSchemaVersion = TermuxRuntime.CONFIG_SCHEMA) {}
        return config
    }

    @Test fun realPackageExtractionAndActivation() {
        val assets = System.getenv("TERMUX_TEST_ASSETS")
        assumeNotNull(assets)
        val layout = LocalRuntimeLayout(work.root)
        layout.ensureDirs()
        val dir = File(layout.staging, "rootfs").apply { mkdirs() }
        for (pkg in TermuxRuntime.packages) {
            val file = File(assets, "termux/${pkg.file}")
            file.inputStream().use { TermuxRuntime.verify(pkg, it) }
            file.inputStream().use { ArchiveSupport.undeb(it, dir) }
        }
        TermuxRuntime.prepare(dir, File("src/main/assets/termux-hermes.sh").readText(),
            File("src/main/assets/termux-gateway.py").readText())
        TermuxRuntime.relocate(dir, layout.rootfs)
        val config = tempConfig(layout)
        RuntimeTransaction(layout).activate(dir, null, config) {
            assertTrue(TermuxRuntime.ready(layout.rootfs))
            assertTrue(File(layout.home, ".env").readText().contains("API_SERVER_HOST=127.0.0.1"))
        }
        assertTrue(TermuxRuntime.ready(layout.rootfs))
        val prefix = File(TermuxRuntime.command(layout, layout.rootfs).environment().getValue("PREFIX"))
        assertTrue(File(prefix, "bin/sh").canExecute())
        val root = File(prefix, "lib/hermes-agent")
        assertTrue(File(root, "venv/pyvenv.cfg").readLines().first().startsWith("home = ${layout.rootfs}/"))
        assertTrue(File(root, "venv/lib/python3.14/site-packages/certifi/cacert.pem").isFile)
        for (lib in listOf("libandroid-support.so", "libiconv.so", "libreadline.so.8")) {
            assertTrue(File(root, "runtime-libs/lib/$lib").isFile)
        }
    }
}
