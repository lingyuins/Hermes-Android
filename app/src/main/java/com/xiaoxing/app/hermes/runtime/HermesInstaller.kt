package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/**
 * 写入内置 Hermes 的网关配置与凭据。
 *
 * 配置形状以固定 commit
 * [2e0157dd930767521e3f9ed1a7f61a7b59a0576d](https://github.com/NousResearch/hermes-agent/tree/2e0157dd930767521e3f9ed1a7f61a7b59a0576d)
 * 为准：
 * - `model:` 的 `provider` / `default` / `base_url` / `api_mode` 形状见
 *   [cli-config.yaml.example 的 Model Configuration](https://github.com/NousResearch/hermes-agent/blob/2e0157dd930767521e3f9ed1a7f61a7b59a0576d/cli-config.yaml.example)。
 * - 网关地址读取 `platforms.api_server.host` / `port`，见
 *   [gateway/platforms/api_server.py 的 listen_address](https://github.com/NousResearch/hermes-agent/blob/2e0157dd930767521e3f9ed1a7f61a7b59a0576d/gateway/platforms/api_server.py)
 *   与 [API Server 文档](https://github.com/NousResearch/hermes-agent/blob/2e0157dd930767521e3f9ed1a7f61a7b59a0576d/website/docs/user-guide/features/api-server.md)。
 * - 各 provider 的专用环境变量见
 *   [Providers 文档](https://github.com/NousResearch/hermes-agent/blob/2e0157dd930767521e3f9ed1a7f61a7b59a0576d/website/docs/integrations/providers.md)。
 *
 * 网关 token 只写入 `.env` 的 `API_SERVER_KEY`；provider key 只写入该 provider 自己的
 * 环境变量（如 `OPENAI_API_KEY`），二者绝不混用。所有文件名与值在写盘前校验，写入采用
 * 同目录临时文件 + 原子替换，并把权限收紧到仅所有者可读写。
 */
object HermesInstaller {
    class InstallFailed(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

    class UnsupportedProvider(provider: String) :
        IllegalArgumentException("不支持的 provider：$provider")

    data class Result(val rootfs: File, val hermesHome: File, val env: Map<String, String>)

    private const val API_SERVER_KEY = "API_SERVER_KEY"
    private const val INDENT_WIDTH = 2

    private val PROVIDER_NAME = Regex("^[a-z0-9][a-z0-9._-]*$")
    private val MODEL_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._:/@+-]*$")
    private val SECRET_VALUE = Regex("^[A-Za-z0-9._~+/=-]+$")

    private data class ProviderSpec(
        val id: String,
        /** Hermes 读取该 provider API key 的环境变量名。 */
        val apiKeyEnv: String,
        /** 仅当 provider 没有自己的内置 profile 时显式给出。 */
        val baseUrl: String = "",
        /** 空串让 Hermes 按 provider profile 自动选择传输方式。 */
        val apiMode: String = "",
    )

    // 文档列出的 provider id / 别名及其专用凭据变量。未知名字一律拒绝，不做猜测。
    private val PROVIDERS: Map<String, ProviderSpec> = buildMap {
        fun add(spec: ProviderSpec, vararg aliases: String) {
            for (name in aliases.asList() + spec.id) put(name, spec)
        }
        add(ProviderSpec("openai-api", "OPENAI_API_KEY", "https://api.openai.com/v1", "codex_responses"), "openai")
        add(ProviderSpec("anthropic", "ANTHROPIC_API_KEY", apiMode = "anthropic_messages"), "claude")
        add(ProviderSpec("openrouter", "OPENROUTER_API_KEY"), "or")
        add(ProviderSpec("gemini", "GOOGLE_API_KEY"), "google", "google-gemini")
        add(ProviderSpec("deepseek", "DEEPSEEK_API_KEY"))
        add(ProviderSpec("xai", "XAI_API_KEY"))
        add(ProviderSpec("zai", "GLM_API_KEY"), "glm", "zhipu")
        add(ProviderSpec("kimi-coding", "KIMI_API_KEY"), "kimi", "moonshot")
        add(ProviderSpec("kimi-coding-cn", "KIMI_CN_API_KEY"))
        add(ProviderSpec("minimax", "MINIMAX_API_KEY"))
        add(ProviderSpec("minimax-cn", "MINIMAX_CN_API_KEY"))
        add(ProviderSpec("nous-api", "NOUS_API_KEY"))
        add(ProviderSpec("nvidia", "NVIDIA_API_KEY"))
        add(ProviderSpec("huggingface", "HF_TOKEN"), "hf")
        add(ProviderSpec("ollama-cloud", "OLLAMA_API_KEY"))
        add(ProviderSpec("deepinfra", "DEEPINFRA_API_KEY"))
        add(ProviderSpec("fireworks", "FIREWORKS_API_KEY"), "fireworks-ai", "fw")
        add(ProviderSpec("novita", "NOVITA_API_KEY"))
        add(ProviderSpec("arcee", "ARCEEAI_API_KEY"), "arcee-ai", "arceeai")
        add(ProviderSpec("xiaomi", "XIAOMI_API_KEY"), "mimo", "xiaomi-mimo")
        add(ProviderSpec("alibaba", "DASHSCOPE_API_KEY"), "dashscope")
        add(ProviderSpec("stepfun", "STEPFUN_API_KEY"))
        add(ProviderSpec("ai-gateway", "AI_GATEWAY_API_KEY"))
        add(ProviderSpec("kilocode", "KILOCODE_API_KEY"))
        add(ProviderSpec("gmi", "GMI_API_KEY"), "gmi-cloud")
        add(ProviderSpec("opencode-zen", "OPENCODE_ZEN_API_KEY"))
        add(ProviderSpec("commandcode", "COMMANDCODE_API_KEY"), "commandcode-chat")
        add(ProviderSpec("nebius-token-factory", "NEBIUS_API_KEY"), "nebius")
        add(ProviderSpec("actual", "ACTUAL_API_KEY"), "actual-computer")
    }

    val builtinProviders: List<String> get() = PROVIDERS.values.map { it.id }.distinct()
    internal fun configuredProvider(provider: String, env: String): Boolean {
        val key = resolveProvider(provider)?.apiKeyEnv ?: return false
        return Dotenv.has(env, key)
    }

    fun install(
        rootfs: File,
        hermesHome: File,
        token: String,
        provider: String,
        model: String,
        providerKey: String,
        apiHost: String = "127.0.0.1",
        apiPort: Int = 8642,
        initialSchemaVersion: Int? = null,
        download: (File) -> Unit = { throw UnsupportedOperationException("download not implemented") },
    ): Result {
        require(apiHost == "127.0.0.1") { "API server must bind to loopback" }
        require(apiPort == 8642) { "API server port is fixed to 8642" }

        rejectControl("token", token)
        rejectControl("provider", provider)
        rejectControl("model", model)
        rejectControl("providerKey", providerKey)
        val tokenValue = token.trim()
        val providerValue = provider.trim()
        val modelValue = model.trim()
        val keyValue = providerKey.trim()

        validateSecret("token", tokenValue)
        validateSecret("providerKey", keyValue)
        if (modelValue.isNotEmpty() && !MODEL_NAME.matches(modelValue)) {
            throw IllegalArgumentException("model 含有不允许的字符")
        }

        val home = hermesHome.apply { mkdirs() }
        val configFile = File(home, "config.yaml")
        val envFile = File(home, ".env")
        val existingConfig = if (configFile.isFile) configFile.readText(Charsets.UTF_8)
            else initialSchemaVersion?.let { "_config_version: $it\n" }.orEmpty()
        val existingEnv = envFile.takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()

        val selected = if (providerValue.isNotEmpty()) {
            resolveProvider(providerValue)
        } else {
            null
        }
        // 只更新 provider key、但 provider 字段留空时，沿用已保存的 provider 来找变量名；
        // 未知/缺失的 provider 不允许猜一个变量名写进去。
        val keySpec = selected ?: if (keyValue.isNotEmpty()) {
            resolveProvider(Yaml.scalar(existingConfig, listOf("model", "provider")).orEmpty())
                ?: throw IllegalArgumentException("provider 为空且缺少已有 provider 配置，无法写入 provider key")
        } else {
            null
        }

        val target = File(rootfs, "opt/hermes")
        try {
            download(target)
        } catch (e: Exception) {
            throw InstallFailed("download failed", e)
        }

        val config = buildConfig(existingConfig, selected, modelValue)
        val env = buildEnv(existingEnv, tokenValue, keySpec, keyValue)

        if (config != existingConfig) writeAtomic(configFile, config)
        if (env != existingEnv) writeAtomic(envFile, env)
        // 即使内容没变也重新收紧权限：旧版本可能留下过宽的 .env/config.yaml。
        restrictFile(configFile)
        restrictFile(envFile)
        restrictDirectory(home)

        return Result(rootfs, home, env = mapOf("HERMES_HOME" to home.absolutePath))
    }

    private fun resolveProvider(raw: String): ProviderSpec? {
        val normalized = raw.trim().lowercase()
        if (normalized.isEmpty()) return null
        if (!PROVIDER_NAME.matches(normalized)) {
            throw IllegalArgumentException("provider 含有不允许的字符")
        }
        return PROVIDERS[normalized] ?: throw UnsupportedProvider(normalized)
    }

    private fun rejectControl(label: String, value: String) {
        if (value.any { it.code < 0x20 || it.code == 0x7f || it == '\u0085' || it == '\u2028' || it == '\u2029' }) {
            throw IllegalArgumentException("$label 不能包含换行或控制字符")
        }
    }

    internal fun validateSecret(label: String, value: String) {
        if (value.isEmpty()) return
        if (!SECRET_VALUE.matches(value)) {
            throw IllegalArgumentException("$label 含有不允许的字符")
        }
    }

    /** 只改动受管键，保留用户 config.yaml 中的其他顶层/嵌套配置。 */
    private fun buildConfig(existing: String, provider: ProviderSpec?, model: String): String {
        var text = existing
        if (provider != null) {
            text = Yaml.clearRoute(text)
            text = Yaml.set(text, listOf("model", "provider"), yamlString(provider.id))
            text = Yaml.set(text, listOf("model", "base_url"), yamlString(provider.baseUrl))
            text = Yaml.set(text, listOf("model", "api_mode"), yamlString(provider.apiMode))
        }
        if (model.isNotEmpty()) {
            text = Yaml.set(text, listOf("model", "default"), yamlString(model))
        }
        text = Yaml.set(text, listOf("platforms", "api_server", "enabled"), "true")
        text = Yaml.set(text, listOf("platforms", "api_server", "host"), yamlString("127.0.0.1"))
        text = Yaml.set(text, listOf("platforms", "api_server", "port"), "8642")
        return text
    }

    /** 只改动受管环境变量，保留用户 .env 中的其他变量与注释。 */
    private fun buildEnv(existing: String, token: String, keySpec: ProviderSpec?, providerKey: String): String {
        var text = existing
        text = Dotenv.set(text, "API_SERVER_ENABLED", "true")
        text = Dotenv.set(text, "API_SERVER_HOST", "127.0.0.1")
        text = Dotenv.set(text, "API_SERVER_PORT", "8642")
        if (token.isNotEmpty()) {
            text = Dotenv.set(text, API_SERVER_KEY, token)
        }
        if (keySpec != null && providerKey.isNotEmpty()) {
            check(keySpec.apiKeyEnv != API_SERVER_KEY) { "provider key must not reuse the gateway key" }
            text = Dotenv.set(text, keySpec.apiKeyEnv, providerKey)
        }
        return text
    }

    internal fun yamlString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    internal fun writeAtomic(file: File, content: String) {
        val dir = file.absoluteFile.parentFile
        check(dir != null && (dir.isDirectory || dir.mkdirs())) { "cannot create ${dir?.path}" }
        val temp = File.createTempFile(".${file.name}.", ".tmp", dir)
        try {
            temp.writeText(content, Charsets.UTF_8)
            restrictFile(temp)
            val source = temp.toPath()
            val target = file.toPath()
            try {
                Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.io.IOException) {
                // 个别文件系统（含 Windows）对已存在目标的 ATOMIC_MOVE 支持不一致。
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun restrictFile(file: File) {
        val path = file.toPath()
        try {
            val view = Files.getFileAttributeView(path, PosixFileAttributeView::class.java)
            if (view != null) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
                return
            }
        } catch (_: UnsupportedOperationException) {
            // fall through
        } catch (_: java.io.IOException) {
            // fall through
        }
        try {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        } catch (_: SecurityException) {
            // 无法收紧权限时保持 Hermes 仍可读；调用方会以安装失败/诊断日志暴露。
        }
    }

    private fun restrictDirectory(dir: File) {
        try {
            val view = Files.getFileAttributeView(dir.toPath(), PosixFileAttributeView::class.java)
            if (view != null) {
                Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
            }
        } catch (_: UnsupportedOperationException) {
            // Windows 等非 POSIX 文件系统：保留默认目录权限。
        } catch (_: java.io.IOException) {
            // 保留默认目录权限。
        }
    }

    /** 最小 YAML 映射合并器：只按 2 空格缩进更新指定路径，不重排或删除其他行。 */
    internal object Yaml {
        fun remove(text: String, vararg path: String): String {
            val lines = mutableLines(text)
            var start = 0
            var end = lines.size
            for ((depth, key) in path.withIndex()) {
                val indent = depth * INDENT_WIDTH
                val i = findKey(lines, start, end, indent, key)
                if (i < 0) return text
                start = i + 1
                end = blockEnd(lines, start, end, indent)
                if (depth == path.lastIndex) {
                    while (end > start && (lines[end - 1].isBlank() || lines[end - 1].trimStart().startsWith("#"))) end--
                    lines.subList(i, end).clear()
                }
            }
            return joinLines(lines)
        }

        fun removeEmptySection(text: String, parent: String): String {
            val lines = mutableLines(text)
            val index = findKey(lines, 0, lines.size, 0, parent)
            if (index < 0) return text
            val body = lines.subList(index + 1, blockEnd(lines, index + 1, lines.size, 0))
            return if (body.all { it.isBlank() || it.trimStart().startsWith("#") }) remove(text, parent) else text
        }

        fun children(text: String, parent: String): List<String> {
            val lines = mutableLines(text)
            val index = findKey(lines, 0, lines.size, 0, parent)
            if (index < 0) return emptyList()
            return lines.subList(index + 1, blockEnd(lines, index + 1, lines.size, 0))
                .filter { indentOf(it) == INDENT_WIDTH && !it.trimStart().startsWith("#") }
                .map { it.trim().substringBefore(':') }
        }

        fun clearRoute(text: String): String =
            listOf("api_key", "key_env", "api_key_env", "base_url", "api_mode", "key_cmd")
                .fold(text) { result, key -> remove(result, "model", key) }

        fun set(text: String, path: List<String>, value: String): String {
            val lines = mutableLines(text)
            setIn(lines, 0, lines.size, -1, path, value)
            return joinLines(lines)
        }

        fun scalar(text: String, path: List<String>): String? {
            val lines = mutableLines(text)
            var start = 0
            var end = lines.size
            var parentIndent = -1
            for ((index, key) in path.withIndex()) {
                val indent = if (parentIndent < 0) 0 else parentIndent + INDENT_WIDTH
                val found = findKey(lines, start, end, indent, key)
                if (found < 0) return null
                if (index == path.lastIndex) {
                    return unquote(lines[found].substringAfter(':', "").trim())
                }
                start = found + 1
                end = blockEnd(lines, start, end, indent)
                parentIndent = indent
            }
            return null
        }

        private fun setIn(
            lines: MutableList<String>,
            start: Int,
            end: Int,
            parentIndent: Int,
            path: List<String>,
            value: String,
        ) {
            val indent = if (parentIndent < 0) 0 else parentIndent + INDENT_WIDTH
            val found = findKey(lines, start, end, indent, path.first())
            if (path.size == 1) {
                val replacement = " ".repeat(indent) + path.first() + ": " + value
                if (found >= 0) {
                    lines[found] = replacement
                } else {
                    lines.add(blockEnd(lines, start, end, parentIndent), replacement)
                }
                return
            }

            val childStart: Int
            val childEnd: Int
            if (found >= 0) {
                val after = lines[found].substringAfter(':', "").trim()
                if (after.isNotEmpty() && !after.startsWith("#")) {
                    require(after in listOf("{}", "\"\"", "''", "null", "~") ||
                        (path.first() == "model" && !after.startsWith("{") && !after.startsWith("["))) {
                        "配置包含无法安全合并的行内映射，请保留原配置并使用多行格式"
                    }
                    lines[found] = " ".repeat(indent) + path.first() + ":"
                }
                childStart = found + 1
                childEnd = blockEnd(lines, childStart, end, indent)
                lines.subList(childStart, childEnd).firstOrNull {
                    it.isNotBlank() && !it.trimStart().startsWith("#")
                }?.let {
                    require(indentOf(it) == indent + INDENT_WIDTH) {
                        "配置缩进不兼容，请先将模型和提供商配置改为每层两个空格"
                    }
                }
            } else {
                val insertAt = blockEnd(lines, start, end, parentIndent)
                lines.add(insertAt, " ".repeat(indent) + path.first() + ":")
                childStart = insertAt + 1
                childEnd = blockEnd(lines, childStart, end + 1, indent)
            }
            setIn(lines, childStart, childEnd, indent, path.drop(1), value)
        }

        private fun findKey(lines: List<String>, start: Int, end: Int, indent: Int, key: String): Int {
            for (i in start until end) {
                val trimmed = lines[i].trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                val lineIndent = indentOf(lines[i])
                if (lineIndent < indent) break
                if (lineIndent != indent || !matchesKey(trimmed, key)) continue
                return i
            }
            return -1
        }

        private fun matchesKey(trimmed: String, key: String): Boolean {
            if (!trimmed.startsWith("$key:")) return false
            return trimmed.length == key.length + 1 ||
                trimmed[key.length + 1].let { it == ' ' || it == '\t' || it == '#' }
        }

        private fun blockEnd(lines: List<String>, start: Int, end: Int, parentIndent: Int): Int {
            var i = start
            while (i < end) {
                val trimmed = lines[i].trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    i++
                    continue
                }
                if (indentOf(lines[i]) <= parentIndent) break
                i++
            }
            return i
        }

        private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }.let {
            if (it < 0) Int.MAX_VALUE else it
        }

        private fun unquote(raw: String): String {
            if (raw.isEmpty() || raw.startsWith("#")) return ""
            if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2) {
                return raw.substring(1, raw.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
            // 去掉未加引号值后的行内注释。
            val comment = raw.indexOf(" #")
            return if (comment >= 0) raw.substring(0, comment).trim() else raw
        }

        private fun mutableLines(text: String): MutableList<String> =
            text.trimEnd('\n', '\r').let {
                if (it.isEmpty()) mutableListOf() else it.split("\n").toMutableList()
            }

        private fun joinLines(lines: MutableList<String>): String =
            (lines.joinToString("\n").trimEnd() + "\n").takeIf { lines.isNotEmpty() } ?: ""
    }

    /** 最小 dotenv 更新器：保留注释与其他变量，只替换同名键的值。 */
    internal object Dotenv {
        private fun assignment(key: String) = Regex("""^\s*(?:export\s+)?${Regex.escape(key)}\s*=""")
        fun has(text: String, key: String) = text.lineSequence().lastOrNull { assignment(key).containsMatchIn(it) }
            ?.substringAfter('=')?.trim()?.isNotEmpty() == true

        fun remove(text: String, key: String): String =
            text.lineSequence().filterNot { assignment(key).containsMatchIn(it) }.joinToString("\n")

        fun set(text: String, key: String, value: String): String {
            val lines = text.trimEnd('\n', '\r').lines().filterNot { text.isBlank() }.toMutableList()
            val prefix = assignment(key)
            val first = lines.indexOfFirst { prefix.containsMatchIn(it) }
            if (first < 0) lines.add("$key=$value") else {
                lines[first] = (if (lines[first].trimStart().startsWith("export ")) "export " else "") + "$key=$value"
                for (i in lines.lastIndex downTo first + 1) if (prefix.containsMatchIn(lines[i])) lines.removeAt(i)
            }
            return lines.joinToString("\n", postfix = "\n")
        }
    }
}
