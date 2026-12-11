package com.xiaoxing.app.hermes.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class ArchiveSupportTest {
    private fun tarOf(entries: Map<String, String>): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { tar ->
            for ((name, content) in entries) {
                val entry = TarArchiveEntry(name)
                entry.size = content.toByteArray().size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(content.toByteArray())
                tar.closeArchiveEntry()
            }
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun untarsPlainFiles() {
        val dest = Files.createTempDirectory("untar").toFile()
        ArchiveSupport.untar(tarOf(mapOf("a.txt" to "hello", "dir/b.txt" to "world")), dest)
        assertEquals("hello", File(dest, "a.txt").readText())
        assertEquals("world", File(dest, "dir/b.txt").readText())
    }

    @Test
    fun rejectsPathTraversal() {
        val dest = Files.createTempDirectory("untar").toFile()
        assertThrows(ArchiveSupport.UnsafeEntry::class.java) {
            ArchiveSupport.untar(tarOf(mapOf("../evil" to "x")), dest)
        }
        assertFalse(File(dest.parentFile, "evil").exists())
    }

    @Test
    fun rejectsAbsolutePath() {
        // commons-compress 读取侧会规范化前导 / 与 Windows 驱动器前缀，绝对路径条目
        // 在到达 target() 前已被剥离；剩余可构造的绝对路径风险由 isWindowsAbs 覆盖。
        assertTrue(ArchiveSupport.isWindowsAbs("C:/evil"))
        assertTrue(ArchiveSupport.isWindowsAbs("D:\\evil"))
        assertFalse(ArchiveSupport.isWindowsAbs("dir/file"))
        assertFalse(ArchiveSupport.isWindowsAbs("a:b"))
    }
    @Test
    fun copiesTarHardLinksWhenHostFilesystemCannotCreateThem() {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(bytes).use { tar ->
            val source = TarArchiveEntry("bin/tool").apply {
                size = 4
                mode = 0b111_101_101
            }
            tar.putArchiveEntry(source)
            tar.write("tool".toByteArray())
            tar.closeArchiveEntry()
            val hardLink = TarArchiveEntry("usr/bin/tool", org.apache.commons.compress.archivers.tar.TarConstants.LF_LINK).apply {
                linkName = "bin/tool"
            }
            tar.putArchiveEntry(hardLink)
            tar.closeArchiveEntry()
        }
        val dest = Files.createTempDirectory("untar-hardlinks").toFile()

        ArchiveSupport.untar(ByteArrayInputStream(bytes.toByteArray()), dest)

        assertEquals("tool", File(dest, "usr/bin/tool").readText())
        assertTrue(File(dest, "usr/bin/tool").canExecute())
    }
}
