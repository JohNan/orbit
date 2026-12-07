package com.johnan.orbit.server.workspace

import com.johnan.orbit.server.ServerConfig
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class FakeProjectWorkspaceFs(
    var writeResult: Boolean = true,
) : WorkspaceFs {
    val dirs = linkedSetOf("/")
    val files = linkedMapOf<String, String>()

    fun addDir(path: String) {
        val clean = path.trimEnd('/').ifEmpty { "/" }
        var cur = ""
        for (part in clean.split('/')) {
            if (part.isEmpty()) continue
            cur += "/$part"
            dirs.add(cur)
        }
    }

    fun addFile(
        path: String,
        content: String,
    ) {
        val slash = path.lastIndexOf('/')
        if (slash > 0) {
            addDir(path.substring(0, slash))
        }
        files[path] = content
    }

    override fun getEnv(name: String): String? = null

    override fun getAllEnv(): Map<String, String> = emptyMap()

    override fun fileExists(path: String): Boolean = path in dirs || path in files

    override fun isDirectory(path: String): Boolean = path in dirs

    override fun mkdirs(path: String): Boolean {
        addDir(path)
        return true
    }

    override fun chmod0700(path: String): Boolean = true

    override fun readTextOrNull(path: String): String? = files[path]

    override fun writeText(
        path: String,
        content: String,
    ): Boolean {
        if (!writeResult) return false
        addFile(path, content)
        return true
    }

    override fun listSubdirectories(path: String): List<String> {
        val prefix = path.trimEnd('/') + "/"
        return dirs
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .filter { !it.contains('/') && it.isNotEmpty() }
    }

    override fun listFiles(path: String): List<String> {
        val prefix = path.trimEnd('/') + "/"
        return files.keys
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .filter { !it.contains('/') && it.isNotEmpty() }
    }
}

class AgyProjectManagerTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sha1MatchesFipsVectors() {
        val manager = AgyProjectManager(ServerConfig(), FakeProjectWorkspaceFs())
        assertEquals(
            "a9993e364706816aba3e25717850c26c9cd0d89d",
            manager.sha1("abc".encodeToByteArray()).toHexString(),
        )
        assertEquals(
            "da39a3ee5e6b4b0d3255bfef95601890afd80709",
            manager.sha1(ByteArray(0)).toHexString(),
        )
    }

    @Test
    fun deterministicProjectIdIsValidRfc4122UuidV5AndStable() {
        val manager = AgyProjectManager(ServerConfig(), FakeProjectWorkspaceFs())
        val uuidRegex = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

        val idAlpha1 = manager.deterministicProjectId("file:///workspace/alpha")
        val idAlpha2 = manager.deterministicProjectId("file:///workspace/alpha")
        val idBeta = manager.deterministicProjectId("file:///workspace/beta")

        assertTrue(uuidRegex.matches(idAlpha1), "Expected RFC 4122 v5 UUID, got $idAlpha1")
        assertEquals(idAlpha1, idAlpha2)
        assertNotEquals(idAlpha1, idBeta)
    }

    @Test
    fun ensureProjectWritesConfigFileWithExpectedFields() {
        val fs = FakeProjectWorkspaceFs()
        val config = ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu")
        val manager = AgyProjectManager(config, fs)

        val projectId = manager.ensureProject("alpha", "/workspace/alpha")
        val configPath = "/home/ubuntu/.gemini/config/projects/$projectId.json"
        val raw = fs.files[configPath]
        assertNotNull(raw)

        val parsed = json.decodeFromString<AgyProjectConfig>(raw)
        assertEquals(projectId, parsed.id)
        assertEquals("alpha", parsed.name)
        assertEquals(
            listOf(AgyProjectResource(folderUri = "file:///workspace/alpha")),
            parsed.projectResources.resources,
        )

        val singleProjectId = manager.ensureProject("default", "/workspace")
        val singleRaw = fs.files["/home/ubuntu/.gemini/config/projects/$singleProjectId.json"]
        assertNotNull(singleRaw)
        val singleParsed = json.decodeFromString<AgyProjectConfig>(singleRaw)
        assertEquals("workspace", singleParsed.name)
        assertEquals(
            listOf(AgyProjectResource(folderUri = "file:///workspace")),
            singleParsed.projectResources.resources,
        )
    }

    @Test
    fun ensureProjectReusesExistingFolderMatchedProject() {
        val fs = FakeProjectWorkspaceFs()
        val existingId = "127a893d-14c2-4fc6-8abc-3b49cf2b40b8"
        val existingPath = "/home/ubuntu/.gemini/config/projects/$existingId.json"
        fs.addFile(
            existingPath,
            """
            {
              "id": "$existingId",
              "name": "Existing Workspace",
              "projectResources": {
                "resources": [
                  { "folderUri": "file:///workspace/" }
                ]
              }
            }
            """.trimIndent(),
        )

        val manager = AgyProjectManager(ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"), fs)
        val resolvedId = manager.ensureProject("default", "/workspace")

        assertEquals(existingId, resolvedId)
        assertEquals(setOf(existingPath), fs.files.keys)
    }

    @Test
    fun ensureProjectPreservesUserCustomizedDeterministicFile() {
        val fs = FakeProjectWorkspaceFs()
        val manager = AgyProjectManager(ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"), fs)
        val deterministicId = manager.deterministicProjectId("file:///workspace/app")
        val deterministicPath = "/home/ubuntu/.gemini/config/projects/$deterministicId.json"
        val customizedContent =
            """
            {
              "id": "$deterministicId",
              "name": "User Custom Name",
              "projectResources": {
                "resources": [
                  { "folderUri": "file:///workspace/app" },
                  { "folderUri": "file:///workspace/shared" }
                ]
              }
            }
            """.trimIndent()
        fs.addFile(deterministicPath, customizedContent)

        val resolvedId = manager.ensureProject("app", "/workspace/app")
        assertEquals(deterministicId, resolvedId)
        assertEquals(customizedContent, fs.files[deterministicPath])
    }

    @Test
    fun ensureProjectIgnoresDefaultCliProjectAndMalformedJson() {
        val fs = FakeProjectWorkspaceFs()
        val projectsDir = "/home/ubuntu/.gemini/config/projects"
        fs.addFile(
            "$projectsDir/default-cli-project.json",
            """
            {
              "id": "default-cli-project",
              "name": "Default",
              "projectResources": {
                "resources": [{ "folderUri": "file:///workspace/app" }]
              }
            }
            """.trimIndent(),
        )
        fs.addFile("$projectsDir/broken.json", "{not-valid-json")

        val manager = AgyProjectManager(ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"), fs)
        val resolvedId = manager.ensureProject("app", "/workspace/app")

        assertNotEquals("default-cli-project", resolvedId)
        assertTrue(fs.files.containsKey("$projectsDir/$resolvedId.json"))
    }

    @Test
    fun toFileUriPercentEncodesSpecialAndUtf8Characters() {
        val manager = AgyProjectManager(ServerConfig(), FakeProjectWorkspaceFs())
        assertEquals("file:///", manager.toFileUri("/"))
        assertEquals(
            "file:///workspace/my%20app%231%3Fv=100%25/caf%C3%A9",
            manager.toFileUri("/workspace/my app#1?v=100%/café"),
        )
    }

    @Test
    fun ensureProjectThrowsWhenWriteFails() {
        val fs = FakeProjectWorkspaceFs(writeResult = false)
        val manager = AgyProjectManager(ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"), fs)

        assertFailsWith<IllegalStateException> {
            manager.ensureProject("alpha", "/workspace/alpha")
        }
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { byte ->
            val v = byte.toInt() and 0xFF
            v.toString(16).padStart(2, '0')
        }
}
