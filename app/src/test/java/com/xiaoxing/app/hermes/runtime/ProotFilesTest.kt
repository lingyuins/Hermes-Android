package com.xiaoxing.app.hermes.runtime

import org.apache.commons.compress.archivers.ar.ArArchiveEntry
import org.apache.commons.compress.archivers.ar.ArArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class ProotFilesTest {
    private fun deb(dir: File, includeTalloc: Boolean): File {
        val bytes = ByteArrayOutputStream()
        val prefix = "./data/data/com.termux/files/usr"
        TarArchiveOutputStream(bytes).use { tar ->
            fun add(path: String) {
                tar.putArchiveEntry(TarArchiveEntry("$prefix/$path").apply {
                    size = 1
                    mode = 0b111_000_000
                })
                tar.write(42)
                tar.closeArchiveEntry()
            }
            add("bin/proot")
            add("libexec/proot/loader")
            add("lib/libandroid-shmem.so")
            // 与 Termux 原包相同：含 ./ 前缀，链接排在目标文件之前。
            tar.putArchiveEntry(TarArchiveEntry("$prefix/lib/libtalloc.so.2", TarConstants.LF_SYMLINK).apply {
                linkName = "libtalloc.so.2.5.0"
            })
            tar.closeArchiveEntry()
            if (includeTalloc) add("lib/libtalloc.so.2.5.0")
        }
        return File(dir, "test.deb").also { file ->
            ArArchiveOutputStream(file.outputStream()).use { ar ->
                ar.putArchiveEntry(ArArchiveEntry("data.tar", bytes.size().toLong()))
                ar.write(bytes.toByteArray())
                ar.closeArchiveEntry()
            }
        }
    }

    @Test fun brokenLinkIsDetectedAndOnlyProotIsReplaced() {
        val dir = Files.createTempDirectory("proot-repair").toFile()
        try {
            val layout = LocalRuntimeLayout(dir)
            layout.ensureDirs()
            layout.rootfs.mkdirs()
            layout.installedMarker().writeText("previous")
            val config = File(layout.home, "config.yaml").apply { writeText("keep") }
            val files = ProotFiles(layout.proot)
            val alias = File(files.lib, "libtalloc.so.2").toPath()
            val good = deb(dir, true)
            ProotFiles.install(layout, listOf(good))
            assertTrue(files.ready())
            assertEquals("libtalloc.so.2.5.0", Files.readSymbolicLink(alias).toString())
            Files.delete(alias)
            Files.createSymbolicLink(alias, alias.fileSystem.getPath("../missing"))
            assertFalse(files.ready())
            ProotFiles.install(layout, listOf(good))
            assertTrue(files.ready())
            assertEquals("previous", layout.installedMarker().readText())
            assertEquals("keep", config.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun incompleteDebDoesNotOverwriteWorkingInstallation() {
        val dir = Files.createTempDirectory("proot-validate").toFile()
        try {
            val layout = LocalRuntimeLayout(dir)
            ProotFiles.install(layout, listOf(deb(dir, true)))
            val failure = assertThrows(IllegalStateException::class.java) {
                ProotFiles.install(layout, listOf(deb(dir, false)))
            }
            assertTrue(failure.message.orEmpty().contains("libtalloc.so.2"))
            assertTrue(ProotFiles(layout.proot).ready())
        } finally { dir.deleteRecursively() }
    }
}
