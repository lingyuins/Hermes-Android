package com.xiaoxing.app.hermes.runtime

import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.utils.IOUtils
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * 解压下载的运行时归档。只支持 manifest 用到的格式：
 * Ubuntu base（tar.gz）、Hermes 工具链（tar.gz / tar.xz）、PRoot 依赖（.deb）。
 *
 * 安全边界：拒绝绝对路径、`..` 穿越、符号链接与硬链接逃逸；普通文件限制单文件大小，
 * 特殊条目（设备节点等）一律跳过——PRoot guest 不需要它们。
 */
object ArchiveSupport {
    private const val MAX_ENTRY_BYTES: Long = 512L * 1024 * 1024
    internal fun isWindowsAbs(name: String): Boolean =
        name.length >= 3 && name[0].isLetter() && name[1] == ':' && (name[2] == '/' || name[2] == '\\')

    class UnsafeEntry(val name: String) : IllegalStateException("unsafe archive entry: $name")

    /** 解压 tar 流（可选 gzip/xz 包装）到 [dest]。 */
    fun untar(input: InputStream, dest: File, wrapper: Wrapper = Wrapper.NONE) {
        val raw: InputStream = when (wrapper) {
            Wrapper.NONE -> BufferedInputStream(input)
            Wrapper.GZIP -> GzipCompressorInputStream(BufferedInputStream(input))
            Wrapper.XZ -> XZCompressorInputStream(BufferedInputStream(input))
        }
        val hardLinks = mutableListOf<Pair<File, File>>()
        TarArchiveInputStream(raw).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val target = target(dest, entry.name) ?: continue
                when {
                    entry.isDirectory -> target.mkdirs()
                    entry.isSymbolicLink -> {
                        val link = entry.linkName
                        if (isWindowsAbs(link)) throw UnsafeEntry(link)
                        val root = dest.absoluteFile.toPath().normalize()
                        // Android 的 Path.relativize 会把 deb 条目开头的 "./" 算作一级目录。
                        // 两端都先规范化，否则同目录的库链接会多退一级。
                        val parent = requireNotNull(target.absoluteFile.parentFile).toPath().normalize()
                        val resolved = if (link.startsWith("/")) root.resolve(link.trimStart('/')).normalize()
                            else parent.resolve(link).normalize()
                        if (!resolved.startsWith(root)) throw UnsafeEntry(link)
                        target.parentFile?.mkdirs()
                        java.nio.file.Files.deleteIfExists(target.toPath())
                        val relative = parent.relativize(resolved)
                        java.nio.file.Files.createSymbolicLink(target.toPath(), relative)
                    }
                    entry.isLink -> {
                        val source = target(dest, entry.linkName) ?: throw UnsafeEntry(entry.linkName)
                        hardLinks.add(target to source)
                    }
                    entry.isFile -> {
                        require(entry.size <= MAX_ENTRY_BYTES) { "archive entry too large: ${entry.name}" }
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { IOUtils.copy(tar, it) }
                        if (entry.mode and 0b001_001_001 != 0) target.setExecutable(true, true)
                    }
                }
            }
        }
        for ((target, source) in hardLinks) {
            require(source.isFile) { "archive hardlink source missing: $source" }
            target.parentFile?.mkdirs()
            source.copyTo(target, overwrite = true)
            if (source.canExecute()) target.setExecutable(true, true)
        }
    }

    /** 解压 .deb（ar 归档，取其中 data.tar.*）到 [dest]。 */
    fun undeb(input: InputStream, dest: File) {
        val ar = ArArchiveInputStream(BufferedInputStream(input))
        val data = generateSequence { ar.nextEntry }
            .firstOrNull { it.name.startsWith("data.tar") }
            ?: throw IllegalArgumentException("deb contains no data.tar")
        val wrapper = when {
            data.name.endsWith(".gz") -> Wrapper.GZIP
            data.name.endsWith(".xz") -> Wrapper.XZ
            data.name.endsWith(".zst") -> throw UnsupportedOperationException("zstd deb payload unsupported")
            else -> Wrapper.NONE
        }
        // 不关闭 ar：untar 拥有并关闭底层流。
        untar(ar, dest, wrapper)
    }

    private fun target(dest: File, name: String): File? {
        if (name.startsWith("/") || isWindowsAbs(name)) throw UnsafeEntry(name)
        val clean = name.trimStart('/')
        if (clean.isEmpty() || clean == ".") return null
        if (isWindowsAbs(clean) || clean.split('/').contains("..")) throw UnsafeEntry(name)
        val target = File(dest, clean)
        if (!target.canonicalPath.startsWith(dest.canonicalPath + File.separator) &&
            target.canonicalPath != dest.canonicalPath
        ) throw UnsafeEntry(name)
        return target
    }

    enum class Wrapper { NONE, GZIP, XZ }
}
