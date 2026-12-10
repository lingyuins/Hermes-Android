package com.xiaoxing.app.hermes.runtime

import org.json.JSONObject

data class RuntimeArchive(val file: String, val sha256: String, val bytes: Long)
data class ProotDeb(val file: String, val sha256: String)
data class ProotAbi(val proot: ProotDeb, val libtalloc: ProotDeb, val libandroidShmem: ProotDeb) {
    val all = listOf(proot, libtalloc, libandroidShmem)
}
data class UbuntuSpec(val version: String, val baseUrl: String, val archives: Map<String, RuntimeArchive>)
data class ProotSpec(val version: String, val debBaseUrl: String, val debs: Map<String, ProotAbi>)
data class HermesSpec(val version: String, val commit: String, val installScriptSha256: String = "", val pmLockSha256: String = "")
data class RuntimeManifest(
    val runtimeVersion: String,
    val hermes: HermesSpec,
    val ubuntu: UbuntuSpec,
    val proot: ProotSpec,
) {
    companion object {
        const val SUPPORTED_SCHEMA = 1
        val SUPPORTED_ABIS = setOf("arm64-v8a", "x86_64")
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun fromJson(json: JSONObject): RuntimeManifest = try {
            parse(json)
        } catch (e: Invalid) {
            throw e
        } catch (e: Exception) {
            throw Invalid(e.message ?: "invalid runtime manifest")
        }

        private fun parse(json: JSONObject): RuntimeManifest {
            val schema = json.optInt("schema", -1)
            require(schema == SUPPORTED_SCHEMA) { "unsupported schema: $schema" }
            val hermes = json.getJSONObject("hermes")
            val ubuntu = json.getJSONObject("ubuntu")
            val proot = json.getJSONObject("proot")
            return RuntimeManifest(
                runtimeVersion = hermes.getString("version").let { json.getString("runtimeVersion") },
                hermes = HermesSpec(
                    version = hermes.getString("version"),
                    commit = hermes.getString("commit"),
                    installScriptSha256 = hermes.optString("installScriptSha256"),
                    pmLockSha256 = hermes.optString("pmLockSha256"),
                ),
                ubuntu = UbuntuSpec(
                    version = ubuntu.getString("version"),
                    baseUrl = ubuntu.getString("baseUrl"),
                    archives = parseArchives(ubuntu.getJSONObject("archives")),
                ),
                proot = ProotSpec(
                    version = proot.getString("version"),
                    debBaseUrl = proot.getString("debBaseUrl"),
                    debs = parseDebs(proot.getJSONObject("debs")),
                ),
            )
        }

        private fun parseArchives(node: JSONObject): Map<String, RuntimeArchive> {
            val out = LinkedHashMap<String, RuntimeArchive>()
            for (abi in SUPPORTED_ABIS) {
                val entry = node.getJSONObject(abi)
                val sha256 = entry.getString("sha256")
                require(SHA256.matches(sha256)) { "archive $abi sha256 is invalid" }
                out[abi] = RuntimeArchive(
                    file = entry.getString("file"),
                    sha256 = sha256,
                    bytes = entry.optLong("bytes", -1),
                )
            }
            return out
        }

        private fun parseDebs(node: JSONObject): Map<String, ProotAbi> {
            val out = LinkedHashMap<String, ProotAbi>()
            for (abi in SUPPORTED_ABIS) {
                val entry = node.getJSONObject(abi)
                val proot = entry.getJSONObject("proot")
                val libtalloc = entry.getJSONObject("libtalloc")
                val shmem = entry.getJSONObject("libandroid-shmem")
                out[abi] = ProotAbi(
                    proot = parseDeb(proot),
                    libtalloc = parseDeb(libtalloc),
                    libandroidShmem = parseDeb(shmem),
                )
            }
            return out
        }

        private fun parseDeb(node: JSONObject): ProotDeb {
            val sha256 = node.getString("sha256")
            require(SHA256.matches(sha256)) { "deb sha256 is invalid" }
            return ProotDeb(file = node.getString("file"), sha256 = sha256)
        }
    }
    class Invalid(message: String) : IllegalArgumentException(message)
}
