package com.xiaoxing.app

import androidx.test.platform.app.InstrumentationRegistry
import com.xiaoxing.app.hermes.runtime.ArchiveSupport
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

/** Android 的 UnixPath.relativize 对 "." 的处理和桌面 JDK 不同，需在设备上回归。 */
class TermuxLinkTest {
    @Test fun termuxLibraryWithDotPrefixResolvesInItsOwnDirectory() {
        val prefix = "./data/data/com.termux/files/usr/lib"
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(bytes).use { tar ->
            tar.putArchiveEntry(TarArchiveEntry("$prefix/libtalloc.so.2", TarConstants.LF_SYMLINK).apply {
                linkName = "libtalloc.so.2.5.0"
            })
            tar.closeArchiveEntry()
            tar.putArchiveEntry(TarArchiveEntry("$prefix/libtalloc.so.2.5.0").apply { size = 1 })
            tar.write(42)
            tar.closeArchiveEntry()
        }
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "termux-link").toFile()
        try {
            ArchiveSupport.untar(bytes.toByteArray().inputStream(), root)
            val alias = root.resolve("$prefix/libtalloc.so.2").toPath()
            assertEquals("libtalloc.so.2.5.0", Files.readSymbolicLink(alias).toString())
            assertTrue(Files.isSameFile(alias, alias.resolveSibling("libtalloc.so.2.5.0")))
        } finally { root.deleteRecursively() }
    }
}
