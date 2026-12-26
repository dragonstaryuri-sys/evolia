package me.rerere.rikkahub.data.extensions

import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings

/** A private staging ZIP is re-imported and checked before its first byte can reach a document provider. */
internal object ExtensionPackageExport {
    private val credential = Regex(
        """(?i)-----BEGIN [A-Z ]*PRIVATE KEY-----|\bBearer\s+[a-z0-9._~+/-]{8,}|\bBasic\s+[a-z0-9+/]{16,}|\bsk-[a-z0-9_-]{12,}""" +
            """|(?:api[_-]?key|(?:access|refresh)[_-]?token|(?:client[_-]?)?secret|password|authorization)["']?\s*[:=]\s*["'][^"']{4,}["']""" +
            """|[?&](?:api[_-]?key|access[_-]?token|token|secret|signature|password)=[^&#\s"']{6,}"""
    )
    private val keyNames = setOf("apikey", "privatekey", "password", "authorizekey", "token", "secret",
        "accesskey", "secretkey", "accesstoken", "refreshtoken", "clientsecret", "authorization", "cookie",
        "xapikey", "authtoken", "signature")
    private val standardHeaders = setOf("accept", "accept-language", "accept-encoding", "content-type",
        "content-length", "user-agent", "cache-control", "connection")
    private fun key(name: String) = name.lowercase().filter(Char::isLetterOrDigit)

    /** Local comparison only. Do not put matches into logs, exceptions, reports or package metadata. */
    fun sensitiveValues(settings: Settings): Set<String> = buildSet {
        fun header(name: String, value: String) {
            if (name.trim().lowercase() in standardHeaders) return
            add(value)
            if (value.startsWith("Bearer ", true) || value.startsWith("Basic ", true)) add(value.substringAfter(' '))
            if (key(name) == "cookie") value.split(';').forEach { add(it.substringAfter('=', "")) }
        }
        fun url(value: String) {
            val uri = runCatching { URI(value) }.getOrNull() ?: return
            uri.userInfo?.substringAfter(':', "")?.let { add(it) }
            uri.query?.split('&')?.forEach {
                if (key(it.substringBefore('=')) in keyNames + "key") add(it.substringAfter('=', ""))
            }
        }
        fun collect(value: JsonElement) {
            when (value) {
                is JsonObject -> {
                    val bodyKey = (value["key"] as? JsonPrimitive)?.contentOrNull
                    value.forEach { (field, element) ->
                        val name = key(field)
                        when {
                            name == "customheaders" && element is JsonArray -> element.forEach headers@{ item ->
                                val entry = item as? JsonObject ?: return@headers
                                header(entry["name"]?.jsonPrimitive?.content.orEmpty(), entry["value"]?.jsonPrimitive?.content.orEmpty())
                            }
                            element !is JsonPrimitive -> collect(element)
                            !element.isString -> Unit
                            name in keyNames || name == "value" && bodyKey != null && key(bodyKey) in keyNames -> add(element.content)
                            name.endsWith("url") -> url(element.content)
                        }
                    }
                }
                is JsonArray -> value.forEach(::collect)
                else -> Unit
            }
        }
        collect(JsonInstant.encodeToJsonElement(settings.providers))
        collect(JsonInstant.encodeToJsonElement(settings.ttsProviders))
        collect(JsonInstant.encodeToJsonElement(settings.asrProviders))
        collect(JsonInstant.encodeToJsonElement(settings.searchServices))
        settings.assistants.forEach { assistant ->
            assistant.customHeaders.forEach { header(it.name, it.value) }
            collect(JsonInstant.encodeToJsonElement(assistant.customBodies))
        }
        settings.mcpServers.forEach { server ->
            server.commonOptions.headers.forEach { (name, value) -> header(name, value) }
            url(when (server) {
                is McpServerConfig.SseTransportServer -> server.url
                is McpServerConfig.StreamableHTTPServer -> server.url
            })
        }
        url(settings.webDavConfig.url)
        add(settings.webDavConfig.password)
        add(settings.emailConfig.password)
    }.flatMap { listOf(it) + it.lines() }.map(String::trim).filter { it.isNotEmpty() }.toSet()

    private fun variants(markers: Set<String>): Set<String> = buildSet {
        for (marker in markers) {
            if (marker.isEmpty()) continue
            add(marker)
            if (marker.length >= 6) {
                add(URLEncoder.encode(marker, "UTF-8").replace("+", "%20"))
                val bytes = marker.encodeToByteArray()
                add(Base64.getEncoder().withoutPadding().encodeToString(bytes))
                add(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
            }
        }
    }

    private fun checkText(text: String, markers: Set<String>) {
        require(!credential.containsMatchIn(text))
        for (value in markers) {
            // Very short test credentials must not match individual letters in every source file.
            if (value.length >= 5) require(!text.contains(value))
            else require(text.trim() != value && !text.contains("\"$value\"") && !text.contains("'$value'"))
        }
    }

    private fun checkContents(bytes: ByteArray, markers: Set<String>) {
        val text = bytes.decodeToString()
        checkText(text, markers)
        // Check embedded data URIs as well as standalone binary assets. No recursive decoding.
        val prefix = ";base64,"
        var index = 0
        while (true) {
            val start = text.indexOf(prefix, index, ignoreCase = true)
            if (start < 0) break
            val first = start + prefix.length
            index = first
            while (index < text.length && (text[index].isLetterOrDigit() || text[index] in "+/=_-")) index++
            if (index == first) continue
            val encoded = text.substring(first, index)
            val decoder = if ('-' in encoded || '_' in encoded) Base64.getUrlDecoder() else Base64.getDecoder()
            val decoded = runCatching { decoder.decode(encoded) }.getOrNull() ?: continue
            checkText(decoded.decodeToString(), markers)
        }
    }

    /** Files whose data or visible media cannot be classified by checking script text and credential markers. */
    fun reviewAssets(files: WorkspaceTree): List<String> = files.keys.filter {
        it != "manifest.json" && it.substringAfterLast('.', "").lowercase() !in
            setOf("js", "mjs", "htm", "html", "css", "md")
    }.sorted()

    fun publishable(tree: WorkspaceTree, manifest: ExtensionManifest): WorkspaceTree {
        val entries = manifest.tools.map { it.entry }.toSet()
        return tree.filterKeys { WorkspaceCandidates.publishable(it, it in entries) }
    }

    class MissingAsset(val source: String) : IllegalStateException("MISSING_ASSET")

    /** Check only the filtered package. Never fall back to copying a private directory. */
    fun checkAssets(dir: File, manifest: ExtensionManifest, files: WorkspaceTree) {
        val entry = manifest.frontend?.entry ?: return
        fun verifiedText(path: String): String {
            val info = files[path] ?: throw MissingAsset(entry)
            val bytes = File(dir, path).readBytes()
            check(ZipPackageReader.sha256(bytes) == info.hash)
            return bytes.decodeToString(throwOnInvalidSequence = true)
        }
        ExtensionDraftValidator.checkLocalAssets(entry, verifiedText(entry), files.keys, ::verifiedText) { source, _ ->
            // Do not echo query parameters, data, or tokens contained in a broken reference.
            throw MissingAsset(source)
        }
    }

    suspend fun write(
        dir: File, target: File, manifest: ExtensionManifest, allowModification: Boolean?, markers: Set<String>,
    ) {
        val tree = packageTree(dir, allowMetadata = true)
        val files = publishable(tree, manifest)
        val raw = JsonInstant.parseToJsonElement(File(dir, "manifest.json").readText()).jsonObject
        require(JsonInstant.decodeFromJsonElement<ExtensionManifest>(raw) == manifest)
        val oldFlags = raw["development"] as? JsonObject ?: JsonObject(emptyMap())
        // Private backups retain the original declaration, including absent legacy flags.
        val updated = if (allowModification == null) File(dir, "manifest.json").readBytes() else {
            val flags = JsonObject(oldFlags + ("allow_modification" to JsonPrimitive(allowModification)))
            JsonObject(raw + ("development" to flags)).toString().encodeToByteArray()
        }
        val expected = files + ("manifest.json" to WorkspaceFile(updated.size.toLong(), ZipPackageReader.sha256(updated)))
        val scratch = File(target.parentFile, target.name + ".check")
        check(scratch.mkdir())
        try {
            checkAssets(dir, manifest, files)
            val sensitive = variants(markers)
            ZipOutputStream(target.outputStream().buffered()).use { zip ->
                for (path in files.keys.sorted()) {
                    val bytes = if (path == "manifest.json") updated else File(dir, path).readBytes()
                    check(expected.getValue(path).hash == ZipPackageReader.sha256(bytes))
                    checkText(path, sensitive)
                    checkContents(bytes, sensitive)
                    zip.putNextEntry(ZipEntry(path).apply { time = 0L })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            val result = ZipPackageReader().extractTo(target, scratch)
            check(result.manifest == (allowModification?.let {
                ExtensionImportExport.manifestWithDevelopmentFlag(manifest, it)
            } ?: manifest))
            check(packageTree(scratch) == expected)
            checkAssets(scratch, result.manifest, expected)
            check(ManifestValidator.validate(result.manifest, { it in expected }) { path ->
                if (path in expected) JsonInstant.parseToJsonElement(File(scratch, path).readText()) as? JsonObject else null
            }.isEmpty())
            check(packageTree(dir, allowMetadata = true) == tree)
        } catch (error: Throwable) {
            target.delete()
            throw error
        } finally {
            scratch.deleteRecursively()
        }
    }
}
