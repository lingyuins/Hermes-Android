package com.xiaoxing.app.hermes.runtime

object RuntimeInstaller {
    class ChecksumMismatch(val abi: String, val kind: String, val file: String) :
        IllegalStateException("SHA-256 mismatch for $kind/$abi/$file")

    class InsufficientSpace(val need: Long, val free: Long) :
        IllegalStateException("存储空间不足，预计需要 ${(need + 1048575) / 1048576} MiB，剩余 ${free / 1048576} MiB")

    fun requireSpace(need: Long, free: Long) {
        if (free < need) throw InsufficientSpace(need, free)
    }
}
