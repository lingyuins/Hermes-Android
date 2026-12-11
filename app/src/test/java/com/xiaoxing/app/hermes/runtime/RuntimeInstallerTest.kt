package com.xiaoxing.app.hermes.runtime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class RuntimeInstallerTest {
    private val manifest = RuntimeManifest.fromJson(JSONObject().apply {
        put("schema", 1)
        put("runtimeVersion", "test-runtime-1")
        put("hermes", JSONObject().apply { put("version", "1.0.0"); put("commit", "abc123") })
        put("ubuntu", JSONObject().apply {
            put("version", "24.04.5")
            put("baseUrl", "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release")
            put("archives", JSONObject().apply {
                put("arm64-v8a", JSONObject().apply {
                    put("file", "ubuntu-base-24.04.5-base-arm64.tar.gz")
                    put("sha256", sha256("fake-arm64"))
                    put("bytes", 10)
                })
                put("x86_64", JSONObject().apply {
                    put("file", "ubuntu-base-24.04.5-base-amd64.tar.gz")
                    put("sha256", sha256("fake-x64"))
                    put("bytes", 10)
                })
            })
        })
        put("proot", JSONObject().apply {
            put("version", "5.1.107.104")
            put("debBaseUrl", "https://packages.termux.dev/apt/termux-main/pool/main")
            put("debs", JSONObject().apply {
                put("arm64-v8a", JSONObject().apply {
                    put("proot", JSONObject().apply { put("file", "proot_5.1.107.104_aarch64.deb"); put("sha256", sha256("proot-arm64")) })
                    put("libtalloc", JSONObject().apply { put("file", "libtalloc_2.5.0_aarch64.deb"); put("sha256", sha256("talloc-arm64")) })
                    put("libandroid-shmem", JSONObject().apply { put("file", "libandroid-shmem_0.7_aarch64.deb"); put("sha256", sha256("shmem-arm64")) })
                })
                put("x86_64", JSONObject().apply {
                    put("proot", JSONObject().apply { put("file", "proot_5.1.107.104_x86_64.deb"); put("sha256", sha256("proot-x64")) })
                    put("libtalloc", JSONObject().apply { put("file", "libtalloc_2.5.0_x86_64.deb"); put("sha256", sha256("talloc-x64")) })
                    put("libandroid-shmem", JSONObject().apply { put("file", "libandroid-shmem_0.7_x86_64.deb"); put("sha256", sha256("shmem-x64")) })
                })
            })
        })
    })

    @Test
    fun rejectsSha256Mismatch() {
        val bad = ByteArrayInputStream("wrong-content".toByteArray())
        assertThrows(RuntimeInstaller.ChecksumMismatch::class.java) {
            RuntimeInstaller.verifySha256("x86_64", "ubuntu", "fake.tar.gz", bad, manifest)
        }
    }

    @Test
    fun rejectsInsufficientSpace() {
        assertThrows(RuntimeInstaller.InsufficientSpace::class.java) {
            RuntimeInstaller.requireSpace(1000L, 500L)
        }
    }
    @Test
    fun keepsPreviousRootfsUntilStagingIsExplicitlyCommitted() {
        val parent = java.nio.file.Files.createTempDirectory("rootfs-swap").toFile()
        val active = File(parent, "rootfs").apply { mkdirs(); File(this, "version").writeText("old") }
        val backup = File(parent, "rootfs.backup")
        val staging = File(parent, "staging").apply { mkdirs(); File(this, "version").writeText("new") }

        RuntimeInstaller.atomicSwap(staging, active, backup)

        assertEquals("new", File(active, "version").readText())
        assertEquals("old", File(backup, "version").readText())
        RuntimeInstaller.rollbackSwap(active, backup)
        assertEquals("old", File(active, "version").readText())
        assertFalse(backup.exists())
    }

    @Test
    fun commitsRootfsSwapOnlyAfterInstallSucceeds() {
        val parent = java.nio.file.Files.createTempDirectory("rootfs-commit").toFile()
        val active = File(parent, "rootfs").apply { mkdirs(); File(this, "version").writeText("old") }
        val backup = File(parent, "rootfs.backup")
        val staging = File(parent, "staging").apply { mkdirs(); File(this, "version").writeText("new") }

        RuntimeInstaller.atomicSwap(staging, active, backup)
        RuntimeInstaller.commitSwap(backup)

        assertEquals("new", File(active, "version").readText())
        assertFalse(backup.exists())
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
