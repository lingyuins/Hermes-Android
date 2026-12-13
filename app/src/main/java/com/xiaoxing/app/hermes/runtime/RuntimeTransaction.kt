package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** A crash before the journal is removed rolls all changed components back on the next install. */
internal class RuntimeTransaction(private val layout: LocalRuntimeLayout) {
    private val journal = File(layout.root, "activation.pending")
    private val backups = File(layout.root, "activation.previous")
    private val targets = listOf(layout.rootfs, File(layout.home, "config.yaml"), File(layout.home, ".env"))
    val interrupted: Boolean get() = journal.exists()

    fun recover() {
        if (interrupted) {
            val plan = journal.readLines()
            // Earlier native installs reserved slot 1. Keep the original backup indices on recovery.
            val legacy = plan.size == 4 && plan[1] == "keep"
            check(legacy || plan.size == targets.size)
            for (index in targets.indices.reversed()) {
                val target = targets[index]
                val slot = if (legacy && index > 0) index + 1 else index
                val old = File(backups, slot.toString())
                when (plan[slot]) {
                    "replace" -> if (old.exists()) {
                        removeTree(target)
                        check(old.renameTo(target)) { "无法恢复 ${target.name}" }
                    }
                    "new" -> removeTree(target)
                    "keep" -> Unit
                    else -> error("无效的安装恢复记录")
                }
            }
            check(journal.delete())
        }
        removeTree(backups)
    }

    fun activate(rootfs: File?, config: File, verify: () -> Unit) {
        check(!interrupted)
        val candidates = listOf(rootfs, File(config, "config.yaml"), File(config, ".env"))
        val plan = targets.mapIndexed { index, target ->
            when {
                candidates[index] == null -> "keep"
                target.exists() -> "replace"
                else -> "new"
            }
        }
        check(backups.mkdir())
        val tmp = File(layout.root, "activation.tmp")
        tmp.outputStream().use { it.write(plan.joinToString("\n").toByteArray()); it.fd.sync() }
        check(tmp.renameTo(journal))
        try {
            for ((index, candidate) in candidates.withIndex()) {
                if (candidate == null) continue
                val target = targets[index]
                if (plan[index] == "replace") check(target.renameTo(File(backups, index.toString())))
                check(candidate.renameTo(target)) { "无法激活 ${target.name}" }
            }
            verify()
            check(journal.delete()) { "无法提交安装记录" }
        } catch (failure: Throwable) {
            try { recover() } catch (rollback: Throwable) { failure.addSuppressed(rollback) }
            throw failure
        }
        runCatching { removeTree(backups) }
    }
}

/** Guest trees contain directory symlinks. Cleanup must never descend through them. */
internal fun removeTree(file: File) {
    val path = file.toPath()
    if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }
        override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
            if (exc != null) throw exc
            Files.delete(dir)
            return FileVisitResult.CONTINUE
        }
    })
}
