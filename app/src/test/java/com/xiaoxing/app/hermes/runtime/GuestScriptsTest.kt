package com.xiaoxing.app.hermes.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class GuestScriptsTest {
    @Test
    fun gatewayExecutesInstalledHermesWithoutPackageManagerOrDependencySync() {
        val script = GuestScripts.runGateway()
        assertTrue(script.contains("exec /opt/hermes/.venv/bin/hermes gateway run --replace"))
        assertTrue(script.contains("HERMES_HOME=/home/xiaoxing"))
        assertTrue(script.contains("UV_LINK_MODE=copy"))
        assertFalse(script.contains("apt-get"))
        assertFalse(script.contains("dpkg"))
        assertFalse(script.contains("uv sync"))
    }

    @Test
    fun extractsAndValidatesACompletePrebuiltRootfs() {
        val archive = rootfsArchive(includeHermes = true)
        val root = Files.createTempDirectory("prebuilt-rootfs").toFile()
        try {
            RuntimeRootfsInstaller.extract(ByteArrayInputStream(archive.toByteArray()), root)
            assertTrue(File(root, "opt/hermes/pyproject.toml").isFile)
            assertTrue(File(root, "opt/hermes/.venv/bin/hermes").canExecute())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsRootfsWithoutInstalledHermesBeforeActivation() {
        val archive = rootfsArchive(includeHermes = false)
        val root = Files.createTempDirectory("incomplete-rootfs").toFile()
        try {
            assertThrows(IllegalArgumentException::class.java) {
                RuntimeRootfsInstaller.extract(ByteArrayInputStream(archive.toByteArray()), root)
            }
            assertFalse(File(root, "opt/hermes/.venv/bin/hermes").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun rootfsArchive(includeHermes: Boolean): ByteArrayOutputStream {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(GzipCompressorOutputStream(bytes)).use { tar ->
            fun entry(path: String, contents: String, executable: Boolean = false) {
                val data = contents.toByteArray()
                val item = TarArchiveEntry(path).apply {
                    size = data.size.toLong()
                    mode = if (executable) 0b111_101_101 else 0b110_100_100
                }
                tar.putArchiveEntry(item)
                tar.write(data)
                tar.closeArchiveEntry()
            }
            entry("bin/bash", "shell", executable = true)
            entry("opt/tools/bin/uv", "uv", executable = true)
            entry("opt/hermes/pyproject.toml", "[project]")
            if (includeHermes) entry("opt/hermes/.venv/bin/hermes", "hermes", executable = true)
        }
        return bytes
    }
}
