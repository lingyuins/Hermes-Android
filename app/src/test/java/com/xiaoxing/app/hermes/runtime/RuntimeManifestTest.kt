package com.xiaoxing.app.hermes.runtime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RuntimeManifestTest {
    private val valid = JSONObject().apply {
        put("schema", 1)
        put("runtimeVersion", "hermes-v1.0.0-ubuntu24.04-proot5.1.107.105")
        put("hermes", JSONObject().apply {
            put("version", "1.0.0")
            put("commit", "2e0157dd930767521e3f9ed1a7f61a7b59a0576d")
        })
        put("ubuntu", JSONObject().apply {
            put("version", "24.04.5")
            put("baseUrl", "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release")
            put("archives", JSONObject().apply {
                put("arm64-v8a", JSONObject().apply {
                    put("file", "ubuntu-base-24.04.5-base-arm64.tar.gz")
                    put("sha256", "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2")
                    put("bytes", 29936675L)
                })
                put("x86_64", JSONObject().apply {
                    put("file", "ubuntu-base-24.04.5-base-amd64.tar.gz")
                    put("sha256", "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86")
                    put("bytes", -1L)
                })
            })
        })
        put("proot", JSONObject().apply {
            put("version", "5.1.107.105")
            put("debBaseUrl", "https://packages.termux.dev/apt/termux-main/pool/main")
            put("debs", JSONObject().apply {
                put("arm64-v8a", JSONObject().apply {
                    put("proot", JSONObject().apply {
                        put("file", "proot_5.1.107.105_aarch64.deb")
                        put("sha256", "da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439")
                    })
                    put("libtalloc", JSONObject().apply {
                        put("file", "libtalloc_2.5.0_aarch64.deb")
                        put("sha256", "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7")
                    })
                    put("libandroid-shmem", JSONObject().apply {
                        put("file", "libandroid-shmem_0.7_aarch64.deb")
                        put("sha256", "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6")
                    })
                })
                put("x86_64", JSONObject().apply {
                    put("proot", JSONObject().apply {
                        put("file", "proot_5.1.107.105_x86_64.deb")
                        put("sha256", "34ffe5451db21351365202c4932b0713d668628c34aad4a04046fe2dacc9e388")
                    })
                    put("libtalloc", JSONObject().apply {
                        put("file", "libtalloc_2.5.0_x86_64.deb")
                        put("sha256", "b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530")
                    })
                    put("libandroid-shmem", JSONObject().apply {
                        put("file", "libandroid-shmem_0.7_x86_64.deb")
                        put("sha256", "ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797")
                    })
                })
            })
        })
    }

    @Test
    fun parsesValidManifest() {
        val manifest = RuntimeManifest.fromJson(valid)
        assertEquals("hermes-v1.0.0-ubuntu24.04-proot5.1.107.105", manifest.runtimeVersion)
        assertEquals("1.0.0", manifest.hermes.version)
        assertEquals("2e0157dd930767521e3f9ed1a7f61a7b59a0576d", manifest.hermes.commit)
        assertEquals(2, manifest.ubuntu.archives.size)
        assertEquals("a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2", manifest.ubuntu.archives["arm64-v8a"]?.sha256)
        assertEquals(3, manifest.proot.debs["arm64-v8a"]?.all?.size)
    }

    @Test
    fun rejectsUnknownSchema() {
        val json = valid.apply { put("schema", 99) }
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(json) }
    }

    @Test
    fun rejectsMissingArchiveSha256() {
        val json = valid.deepCopy()
        json.getJSONObject("ubuntu").getJSONObject("archives").getJSONObject("arm64-v8a").put("sha256", "")
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(json) }
    }

    @Test
    fun rejectsMalformedSha256() {
        val json = valid.deepCopy()
        json.getJSONObject("ubuntu").getJSONObject("archives").getJSONObject("arm64-v8a").put("sha256", "not-hex")
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(json) }
    }

    @Test
    fun rejectsMissingDebs() {
        val json = valid.deepCopy()
        json.getJSONObject("proot").getJSONObject("debs").remove("x86_64")
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(json) }
    }
    @Test
    fun prebuiltRootfsUrlsArePinnedToReleaseTagAndAbi() {
        val json = valid.deepCopy().put("prebuiltRootfs", JSONObject().apply {
            put("baseUrl", "https://github.com/example/xiaoxing/releases/download")
            put("releaseTag", "runtime-v0.2.0")
            put("archives", JSONObject().apply {
                put("arm64-v8a", JSONObject().put("file", "rootfs-arm64.tar.gz").put("sha256", "a".repeat(64)))
                put("x86_64", JSONObject().put("file", "rootfs-x64.tar.gz").put("sha256", "b".repeat(64)))
            })
        })

        val rootfs = RuntimeManifest.fromJson(json).prebuiltRootfs!!

        assertEquals("https://github.com/example/xiaoxing/releases/download/runtime-v0.2.0/rootfs-arm64.tar.gz", rootfs.url("arm64-v8a"))
        assertEquals("b".repeat(64), rootfs.archives.getValue("x86_64").sha256)
    }

    @Test
    fun rejectsUnsafePrebuiltRootfsSourceAndArchivePath() {
        val http = valid.deepCopy().put("prebuiltRootfs", prebuilt("http://github.com/example/x/releases/download", "rootfs.tar.gz"))
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(http) }

        val traversal = valid.deepCopy().put("prebuiltRootfs", prebuilt("https://github.com/example/x/releases/download", "../rootfs.tar.gz"))
        assertThrows(RuntimeManifest.Invalid::class.java) { RuntimeManifest.fromJson(traversal) }
    }

    @Test
    fun rejectsPrebuiltReleaseUrlsWithUntrustedHostsOrUrlComponents() {
        val bases = listOf(
            "https://github.com.evil.example/example/x/releases/download",
            "https://github.com@evil.example/example/x/releases/download",
            "https://github.com/example/x/releases/download?redirect=evil",
            "https://github.com/example/x/releases/download/extra",
        )

        for (base in bases) {
            val json = valid.deepCopy().put("prebuiltRootfs", prebuilt(base, "rootfs.tar.gz"))
            assertThrows("accepted unsafe baseUrl: $base", RuntimeManifest.Invalid::class.java) {
                RuntimeManifest.fromJson(json)
            }
        }
    }
    private fun prebuilt(baseUrl: String, file: String) = JSONObject().apply {
        put("baseUrl", baseUrl)
        put("releaseTag", "runtime-v0.2.0")
        put("archives", JSONObject().apply {
            put("arm64-v8a", JSONObject().put("file", file).put("sha256", "a".repeat(64)))
            put("x86_64", JSONObject().put("file", "rootfs-x64.tar.gz").put("sha256", "b".repeat(64)))
        })
    }

    private fun JSONObject.deepCopy() = JSONObject(toString())
}
