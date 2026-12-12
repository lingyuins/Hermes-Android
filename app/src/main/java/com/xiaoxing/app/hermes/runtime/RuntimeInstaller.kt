package com.xiaoxing.app.hermes.runtime

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

object RuntimeInstaller {
    private val SHA256 = Regex("[0-9a-f]{64}")

    class ChecksumMismatch(val abi: String, val kind: String, val file: String) :
        IllegalStateException("SHA-256 mismatch for $kind/$abi/$file")

    class InsufficientSpace(val need: Long, val free: Long) :
        IllegalStateException("存储空间不足，预计需要 ${(need + 1048575) / 1048576} MiB，剩余 ${free / 1048576} MiB")

    fun verifySha256(abi: String, kind: String, file: String, input: InputStream, manifest: RuntimeManifest) {
        val expected = when (kind) {
            "ubuntu" -> manifest.ubuntu.archives[abi]?.sha256
            "proot" -> manifest.proot.debs[abi]?.proot?.sha256
            "libtalloc" -> manifest.proot.debs[abi]?.libtalloc?.sha256
            "libandroid-shmem" -> manifest.proot.debs[abi]?.libandroidShmem?.sha256
            else -> null
        } ?: throw IllegalArgumentException("unknown $kind/$abi")
        require(SHA256.matches(expected)) { "manifest sha256 invalid for $kind/$abi" }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).use { stream ->
            val buffer = ByteArray(1 shl 16)
            while (stream.read(buffer) >= 0) {}
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!expected.equals(actual, ignoreCase = true)) throw ChecksumMismatch(abi, kind, file)
    }

    fun requireSpace(need: Long, free: Long) {
        if (free < need) throw InsufficientSpace(need, free)
    }

    /** Activate a complete staged rootfs but retain the previous tree until the caller commits. */
    fun atomicSwap(staging: File, active: File, backup: File) {
        require(staging.isDirectory) { "staging is not a directory" }
        if (backup.exists()) check(backup.deleteRecursively()) { "cannot clear stale backup" }
        if (active.exists()) check(active.renameTo(backup)) { "cannot move active to backup" }
        if (!staging.renameTo(active)) {
            if (backup.exists()) check(backup.renameTo(active)) { "cannot restore active rootfs" }
            throw IllegalStateException("cannot activate staging")
        }
    }

    /** Finalize a successful installation after its marker has been durably written. */
    fun commitSwap(backup: File) {
        // A leftover backup is safe; never roll back a committed rootfs because cleanup failed.
        backup.deleteRecursively()
    }

    /** Restore the previously active tree after installation or validation fails. */
    fun rollbackSwap(active: File, backup: File) {
        if (!backup.exists()) return
        if (active.exists()) check(active.deleteRecursively()) { "cannot remove failed rootfs" }
        check(backup.renameTo(active)) { "cannot restore previous rootfs" }
    }
}
