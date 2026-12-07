package com.johnan.orbit.server.workspace

import com.johnan.orbit.server.ServerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AgyProjectConfig(
    val id: String,
    val name: String,
    val projectResources: AgyProjectResources = AgyProjectResources(),
)

@Serializable
data class AgyProjectResources(
    val resources: List<AgyProjectResource> = emptyList(),
)

@Serializable
data class AgyProjectResource(
    val folderUri: String? = null,
)

/**
 * Ensures deterministic Antigravity CLI project configs exist under `~/.gemini/config/projects/`.
 */
class AgyProjectManager(
    private val config: ServerConfig,
    private val fs: WorkspaceFs = PlatformWorkspaceFs,
) {
    private val json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            prettyPrint = true
        }

    /**
     * Resolves an existing project UUID matching [targetDir], or writes a deterministic UUIDv5 project config.
     */
    fun ensureProject(
        safeId: String,
        targetDir: String,
    ): String {
        val cleanTarget = normalizeDirectory(targetDir)
        val targetUri = toFileUri(cleanTarget)
        val deterministicId = deterministicProjectId(targetUri)
        val home = config.homeDir.trimEnd('/').ifEmpty { "/home/ubuntu" }
        val projectsDir = "$home/.gemini/config/projects"

        val matches = ArrayList<String>()
        val jsonFiles =
            fs
                .listFiles(projectsDir)
                .filter { it.endsWith(".json") && it != DEFAULT_PROJECT_FILE }
                .sorted()
        for (fileName in jsonFiles) {
            val raw = fs.readTextOrNull("$projectsDir/$fileName") ?: continue
            val parsed = runCatching { json.decodeFromString<AgyProjectConfig>(raw) }.getOrNull() ?: continue
            val candidateId = parsed.id.trim()
            if (candidateId.isEmpty() || candidateId == DEFAULT_PROJECT_ID) continue
            val uris =
                parsed.projectResources.resources.mapNotNull { resource ->
                    resource.folderUri?.takeIf(String::isNotBlank)?.let(::normalizeFolderUri)
                }
            if (uris == listOf(targetUri)) {
                matches.add(candidateId)
            }
        }

        if (matches.isNotEmpty()) {
            return if (deterministicId in matches) deterministicId else matches.first()
        }

        val deterministicPath = "$projectsDir/$deterministicId.json"
        if (fs.fileExists(deterministicPath)) {
            val existing =
                fs
                    .readTextOrNull(deterministicPath)
                    ?.let { raw -> runCatching { json.decodeFromString<AgyProjectConfig>(raw) }.getOrNull() }
            if (existing != null && existing.id.trim() == deterministicId) {
                return deterministicId
            }
        }

        val cleanRoot = normalizeDirectory(config.workspaceRoot)
        val projectName =
            if (safeId == "default" && cleanTarget == cleanRoot) {
                cleanTarget.substringAfterLast('/').ifEmpty { "default" }
            } else {
                safeId
            }

        val projectConfig =
            AgyProjectConfig(
                id = deterministicId,
                name = projectName,
                projectResources =
                    AgyProjectResources(
                        resources = listOf(AgyProjectResource(folderUri = targetUri)),
                    ),
            )
        val written = fs.writeText(deterministicPath, json.encodeToString(projectConfig) + "\n")
        if (!written) {
            throw IllegalStateException("Failed to write Antigravity project config at $deterministicPath")
        }
        return deterministicId
    }

    private fun normalizeDirectory(path: String): String = path.trimEnd('/').ifEmpty { "/" }

    internal fun toFileUri(absolutePath: String): String {
        val clean = normalizeDirectory(absolutePath)
        if (clean == "/") return "file:///"
        val encoded = clean.split('/').joinToString("/") { segment -> encodeUriSegment(segment) }
        val normalizedPath = if (encoded.startsWith("/")) encoded else "/$encoded"
        return "file://$normalizedPath"
    }

    internal fun normalizeFolderUri(uri: String): String {
        val trimmed = uri.trim()
        return if (trimmed == "file:///") "file:///" else trimmed.trimEnd('/')
    }

    internal fun deterministicProjectId(targetUri: String): String {
        val nameBytes = "orbit-project:$targetUri".encodeToByteArray()
        val input = ByteArray(DNS_NAMESPACE_BYTES.size + nameBytes.size)
        DNS_NAMESPACE_BYTES.copyInto(input, destinationOffset = 0)
        nameBytes.copyInto(input, destinationOffset = DNS_NAMESPACE_BYTES.size)

        val bytes = sha1(input).copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x50).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        return formatUuid(bytes)
    }

    internal fun sha1(input: ByteArray): ByteArray {
        val rem = (input.size + 1) % 64
        val zeroPad = if (rem <= 56) 56 - rem else 64 - rem + 56
        val padded = ByteArray(input.size + 1 + zeroPad + 8)
        input.copyInto(padded)
        padded[input.size] = 0x80.toByte()

        val bitLen = input.size.toLong() * 8L
        for (i in 0 until 8) {
            padded[padded.size - 8 + i] = ((bitLen ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }

        var h0 = 0x67452301
        var h1 = 0xEFCDAB89.toInt()
        var h2 = 0x98BADCFE.toInt()
        var h3 = 0x10325476
        var h4 = 0xC3D2E1F0.toInt()

        val w = IntArray(80)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                w[i] =
                    ((padded[j].toInt() and 0xFF) shl 24) or
                    ((padded[j + 1].toInt() and 0xFF) shl 16) or
                    ((padded[j + 2].toInt() and 0xFF) shl 8) or
                    (padded[j + 3].toInt() and 0xFF)
            }
            for (i in 16 until 80) {
                val x = w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]
                w[i] = (x shl 1) or (x ushr 31)
            }

            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4

            for (i in 0 until 80) {
                val f: Int
                val k: Int
                when (i) {
                    in 0..19 -> {
                        f = (b and c) or (b.inv() and d)
                        k = 0x5A827999
                    }
                    in 20..39 -> {
                        f = b xor c xor d
                        k = 0x6ED9EBA1
                    }
                    in 40..59 -> {
                        f = (b and c) or (b and d) or (c and d)
                        k = 0x8F1BBCDC.toInt()
                    }
                    else -> {
                        f = b xor c xor d
                        k = 0xCA62C1D6.toInt()
                    }
                }
                val temp = ((a shl 5) or (a ushr 27)) + f + e + k + w[i]
                e = d
                d = c
                c = (b shl 30) or (b ushr 2)
                b = a
                a = temp
            }

            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            offset += 64
        }

        val digest = ByteArray(20)
        val words = intArrayOf(h0, h1, h2, h3, h4)
        for (idx in words.indices) {
            val value = words[idx]
            val base = idx * 4
            digest[base] = (value ushr 24).toByte()
            digest[base + 1] = (value ushr 16).toByte()
            digest[base + 2] = (value ushr 8).toByte()
            digest[base + 3] = value.toByte()
        }
        return digest
    }

    private fun encodeUriSegment(segment: String): String {
        val bytes = segment.encodeToByteArray()
        return buildString(bytes.size) {
            for (byte in bytes) {
                val b = byte.toInt() and 0xFF
                if (isSafePathByte(b)) {
                    append(b.toChar())
                } else {
                    append('%')
                    append(HEX_UPPER[(b ushr 4) and 0x0F])
                    append(HEX_UPPER[b and 0x0F])
                }
            }
        }
    }

    private fun isSafePathByte(b: Int): Boolean =
        b in 'A'.code..'Z'.code ||
            b in 'a'.code..'z'.code ||
            b in '0'.code..'9'.code ||
            b in SAFE_PATH_BYTES

    private fun formatUuid(bytes: ByteArray): String =
        buildString(36) {
            for (i in 0 until 16) {
                if (i == 4 || i == 6 || i == 8 || i == 10) {
                    append('-')
                }
                val v = bytes[i].toInt() and 0xFF
                append(HEX_LOWER[(v ushr 4) and 0x0F])
                append(HEX_LOWER[v and 0x0F])
            }
        }

    companion object {
        const val DEFAULT_PROJECT_ID = "default-cli-project"
        const val DEFAULT_PROJECT_FILE = "default-cli-project.json"

        val DNS_NAMESPACE_BYTES =
            byteArrayOf(
                0x6b.toByte(),
                0xa7.toByte(),
                0xb8.toByte(),
                0x10.toByte(),
                0x9d.toByte(),
                0xad.toByte(),
                0x11.toByte(),
                0xd1.toByte(),
                0x80.toByte(),
                0xb4.toByte(),
                0x00.toByte(),
                0xc0.toByte(),
                0x4f.toByte(),
                0xd4.toByte(),
                0x30.toByte(),
                0xc8.toByte(),
            )

        private const val HEX_UPPER = "0123456789ABCDEF"
        private const val HEX_LOWER = "0123456789abcdef"

        private val SAFE_PATH_BYTES =
            setOf(
                '-'.code,
                '.'.code,
                '_'.code,
                '~'.code,
                '!'.code,
                '$'.code,
                '&'.code,
                '\''.code,
                '('.code,
                ')'.code,
                '*'.code,
                '+'.code,
                ','.code,
                ';'.code,
                '='.code,
                ':'.code,
                '@'.code,
            )
    }
}
