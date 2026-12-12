package com.xiaoxing.app.hermes.runtime

import java.io.File

/** Termux deb 的实际前缀。检查链接解析后的文件，不能只检查目录或安装标记。 */
internal class ProotFiles(root: File) {
    private val prefix = File(root, "data/data/com.termux/files/usr")
    val binary = File(prefix, "bin/proot")
    val loader = File(prefix, "libexec/proot/loader")
    val lib = File(prefix, "lib")

    private fun missing(): File? {
        for (file in listOf(binary, loader)) {
            if (!file.isFile || !file.canExecute() || file.length() == 0L) return file
        }
        for (name in listOf("libtalloc.so.2", "libandroid-shmem.so")) {
            val file = File(lib, name)
            if (!file.isFile || !file.canRead() || file.length() == 0L) return file
        }
        return null
    }

    fun ready(): Boolean = missing() == null

    companion object {
        /** 调用方持有安装锁。只替换 PRoot，不动 rootfs、用户目录与下载缓存。 */
        fun install(layout: LocalRuntimeLayout, verifiedDebs: List<File>) {
            val staging = File(layout.root, "proot.staging")
            val backup = File(layout.root, "proot.backup")
            check(staging.deleteRecursively() && staging.mkdirs()) { "无法准备 PRoot 安装目录" }
            try {
                for (deb in verifiedDebs) {
                    deb.inputStream().buffered().use { ArchiveSupport.undeb(it, staging) }
                }
                val candidate = ProotFiles(staging)
                candidate.binary.setExecutable(true, true)
                candidate.loader.setExecutable(true, true)
                candidate.missing()?.let { error("PRoot 文件缺失或不可用：${it.name}") }
                RuntimeInstaller.atomicSwap(staging, layout.proot, backup)
                RuntimeInstaller.commitSwap(backup)
            } finally {
                staging.deleteRecursively()
            }
        }
    }
}
