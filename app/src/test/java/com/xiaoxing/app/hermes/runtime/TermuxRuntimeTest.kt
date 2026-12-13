package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxRuntimeTest {
    @get:Rule val work = TemporaryFolder()
    private val termuxPrefix = "data/data/com.termux/files/usr"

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
        assertEquals(File(layout.rootfs, termuxPrefix).absolutePath, run.environment()["PREFIX"])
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

    @Test fun preparesOnlyWithTheBundledPythonAndRelocatesItsHome() {
        val layout = LocalRuntimeLayout(work.root)
        val prefix = File(layout.staging, termuxPrefix)
        val root = File(prefix, "lib/hermes-agent")
        val bash = File(prefix, "bin/bash")
        val python = File(root, "tools/python/$termuxPrefix/bin/python3.14")
        for (executable in listOf(bash, python)) {
            requireNotNull(executable.parentFile).mkdirs()
            executable.writeText("#!/system/bin/sh\n")
            assertTrue(executable.setExecutable(true, true))
        }
        val main = File(root, "app/hermes_cli/main.py")
        requireNotNull(main.parentFile).mkdirs()
        main.writeText("")
        val link = File(root, "venv/bin/python").toPath()
        Files.createDirectories(link.parent)
        val config = File(root, "venv/pyvenv.cfg")
        config.writeText("home = /old/bin\n")

        Files.createSymbolicLink(link, link.parent.relativize(bash.toPath()))
        assertThrows(IllegalStateException::class.java) { TermuxRuntime.prepare(layout.staging, "", "") }
        assertFalse(File(prefix, "bin/hermes").exists())

        Files.delete(link)
        Files.createSymbolicLink(link, link.parent.relativize(python.toPath()))
        TermuxRuntime.prepare(layout.staging, "#!/system/bin/sh\r\nset -eu\r\n", "")
        assertEquals("#!/system/bin/sh\nset -eu\n", File(prefix, "bin/hermes").readText())
        TermuxRuntime.relocate(layout.staging, layout.rootfs)
        val installedBin = File(layout.rootfs, "$termuxPrefix/lib/hermes-agent/tools/python/$termuxPrefix/bin")
        assertEquals("home = ${installedBin.absolutePath}", config.readLines().first())
    }

    private fun tempConfig(layout: LocalRuntimeLayout): File {
        val config = File(layout.root, "config.staging")
        HermesInstaller.install(layout.staging, config, "1234567890123456", "", "", "",
            initialSchemaVersion = TermuxRuntime.CONFIG_SCHEMA) {}
        return config
    }

    @Test fun offlineModelSdkIsVerifiedBeforeExtraction() {
        val root = work.newFolder()
        assertThrows(IllegalStateException::class.java) {
            TermuxRuntime.installModelSdk(root) { "broken".byteInputStream() }
        }
        TermuxRuntime.installModelSdk(root) { File("src/main/assets", it).inputStream() }
        val sdk = File(root, "data/data/com.termux/files/usr/lib/hermes-agent/xiaoxing-sdk")
        assertTrue(File(sdk, "anthropic/__init__.py").isFile)
        assertTrue(File(sdk, "docstring_parser/__init__.py").isFile)
        assertTrue(File("src/main/assets/termux-hermes.sh").readText().contains(":\$root/xiaoxing-sdk"))
    }

    @Test fun modelSdkInstallFailureKeepsExistingClientTree() {
        val root = work.newFolder()
        val destination = File(root, "data/data/com.termux/files/usr/lib/hermes-agent/xiaoxing-sdk")
        check(destination.mkdirs())
        File(destination, "existing-client.txt").writeText("keep")
        var wheelIndex = 0

        assertThrows(IllegalStateException::class.java) {
            TermuxRuntime.installModelSdk(root) { name ->
                wheelIndex++
                if (wheelIndex == 1) File("src/main/assets", name).inputStream()
                else "broken".byteInputStream()
            }
        }

        assertEquals("keep", File(destination, "existing-client.txt").readText())
        assertFalse(File(destination.parentFile, "xiaoxing-sdk.staging").exists())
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
        TermuxRuntime.installModelSdk(dir) { File("src/main/assets", it).inputStream() }
        TermuxRuntime.relocate(dir, layout.rootfs)
        val config = tempConfig(layout)
        RuntimeTransaction(layout).activate(dir, config) {
            assertTrue(TermuxRuntime.ready(layout.rootfs))
            assertTrue(File(layout.home, ".env").readText().contains("API_SERVER_HOST=127.0.0.1"))
        }
        assertTrue(TermuxRuntime.ready(layout.rootfs))
        val prefix = File(TermuxRuntime.command(layout, layout.rootfs).environment().getValue("PREFIX"))
        assertTrue(File(prefix, "bin/sh").canExecute())
        val launcher = File(prefix, "bin/hermes")
        val good = launcher.readText()
        val gateway = File(prefix, "bin/xiaoxing-gateway.py").readText()
        launcher.writeText(good.replace("\n", "\r\n"))
        val previousLauncher = launcher.readBytes()
        val previousGateway = File(prefix, "bin/xiaoxing-gateway.py").readBytes()
        layout.installedMarker().writeText(TermuxRuntime.LEGACY_VERSION)
        assertFalse(TermuxRuntime.ready(layout.rootfs))
        assertThrows(IllegalStateException::class.java) {
            TermuxRuntime.upgrade(layout, good, gateway) { error("probe failed") }
        }
        assertEquals(TermuxRuntime.LEGACY_VERSION, layout.installedMarker().readText())
        assertArrayEquals(previousLauncher, launcher.readBytes())
        assertArrayEquals(previousGateway, File(prefix, "bin/xiaoxing-gateway.py").readBytes())
        TermuxRuntime.upgrade(layout, good, gateway) { assertTrue(TermuxRuntime.ready(layout.rootfs)) }
        assertEquals(TermuxRuntime.VERSION, layout.installedMarker().readText())
        assertEquals(good, launcher.readText())
        val root = File(prefix, "lib/hermes-agent")
        val pythonBin = File(root, "tools/python/$termuxPrefix/bin")
        assertEquals("home = ${pythonBin.absolutePath}", File(root, "venv/pyvenv.cfg").readLines().first())
        assertTrue(File(root, "venv/lib/python3.14/site-packages/certifi/cacert.pem").isFile)
        val link = File(root, "venv/bin/python").toPath()
        Files.delete(link)
        Files.createSymbolicLink(link, File(prefix, "bin/bash").toPath())
        assertFalse(TermuxRuntime.ready(layout.rootfs))
        for (lib in listOf("libandroid-support.so", "libiconv.so", "libreadline.so.8")) {
            assertTrue(File(root, "runtime-libs/lib/$lib").isFile)
        }
    }
}
