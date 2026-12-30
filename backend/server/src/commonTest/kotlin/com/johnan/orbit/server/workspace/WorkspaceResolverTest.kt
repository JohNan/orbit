package com.johnan.orbit.server.workspace

import com.johnan.orbit.server.PodmanIsolationMode
import com.johnan.orbit.server.ServerConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class InMemoryWorkspaceFs(
    private val envMap: Map<String, String> = emptyMap(),
) : WorkspaceFs {
    val dirs = linkedSetOf("/")
    val files = linkedMapOf<String, String>()
    val chmod700Paths = linkedSetOf<String>()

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
        content: String = "",
    ) {
        val slash = path.lastIndexOf('/')
        if (slash > 0) {
            addDir(path.substring(0, slash))
        }
        files[path] = content
    }

    override fun getEnv(name: String): String? = envMap[name]

    override fun getAllEnv(): Map<String, String> = envMap

    override fun fileExists(path: String): Boolean = path in dirs || path in files

    override fun isDirectory(path: String): Boolean = path in dirs

    override fun mkdirs(path: String): Boolean {
        addDir(path)
        return true
    }

    override fun chmod0700(path: String): Boolean {
        chmod700Paths.add(path)
        return true
    }

    override fun readTextOrNull(path: String): String? = files[path]

    override fun writeText(
        path: String,
        content: String,
    ): Boolean {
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

class WorkspaceResolverTest {
    @Test
    fun sanitizeWorkspaceIdReplacesUnsafeCharsAndDefaultsBlank() {
        val resolver = WorkspaceResolver(ServerConfig(), InMemoryWorkspaceFs())
        assertEquals("default", resolver.sanitizeWorkspaceId(""))
        assertEquals("default", resolver.sanitizeWorkspaceId("   "))
        assertEquals("default", resolver.sanitizeWorkspaceId(null))
        assertEquals("my-repo_1", resolver.sanitizeWorkspaceId("my-repo_1"))
        assertEquals("___etc_passwd", resolver.sanitizeWorkspaceId("../etc/passwd"))
        assertEquals("foo_bar", resolver.sanitizeWorkspaceId("foo bar"))
    }

    @Test
    fun singleProjectDetectionAndTargetDirectoryResolution() {
        val fs = InMemoryWorkspaceFs()
        fs.addDir("/workspace/.git")
        val resolver = WorkspaceResolver(ServerConfig(workspaceRoot = "/workspace"), fs)

        assertTrue(resolver.isSingleProjectWorkspace())
        assertEquals("/workspace", resolver.resolveTargetDirectory("default"))
        assertEquals(emptyList(), resolver.discoverWorkspaces())

        val namedDir = resolver.resolveTargetDirectory("feature-branch")
        assertEquals("/workspace/feature-branch", namedDir)
        assertTrue(fs.isDirectory("/workspace/feature-branch"))
    }

    @Test
    fun multiProjectDiscoveryExcludesHiddenDirsAndSortsAlphabetically() {
        val fs = InMemoryWorkspaceFs()
        fs.addDir("/workspace/zeta")
        fs.addDir("/workspace/alpha")
        fs.addDir("/workspace/.hidden")
        fs.addFile("/workspace/notes.txt", "ignored")
        val resolver = WorkspaceResolver(ServerConfig(workspaceRoot = "/workspace"), fs)

        assertFalse(resolver.isSingleProjectWorkspace())
        assertEquals(listOf("alpha", "zeta"), resolver.discoverWorkspaces())
        assertEquals("/workspace/default", resolver.resolveTargetDirectory("default"))
    }

    @Test
    fun readGitOriginUrlSupportsStandardRepoAndWorktreeGitdir() {
        val fs = InMemoryWorkspaceFs()
        fs.addFile(
            "/workspace/app/.git/config",
            """
            [core]
                bare = false
            [remote "origin"]
                url = https://github.com/my-org/app.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/app-wt/.git",
            "gitdir: /workspace/app/.git/worktrees/app-wt\n",
        )
        fs.addFile("/workspace/app/.git/worktrees/app-wt/commondir", "../..\n")

        val resolver = WorkspaceResolver(ServerConfig(workspaceRoot = "/workspace"), fs)
        assertEquals("https://github.com/my-org/app.git", resolver.readGitOriginUrl("/workspace/app"))
        assertEquals("https://github.com/my-org/app.git", resolver.readGitOriginUrl("/workspace/app-wt"))
        assertNull(resolver.readGitOriginUrl("/workspace/plain"))
    }

    @Test
    fun prepareWorkspaceEnvScopesTokensAndWritesPodmanStorageConf() {
        val fs =
            InMemoryWorkspaceFs(
                envMap = mapOf("PATH" to "/usr/local/bin:/usr/bin"),
            )
        fs.addFile(
            "/workspace/acme-api/.git/config",
            """
            [remote "origin"]
                url = https://github.com/acme/acme-api.git
            """.trimIndent(),
        )
        fs.addFile("/usr/bin/podman")
        fs.addFile("/usr/bin/fuse-overlayfs")
        fs.addFile("/usr/bin/gh")
        fs.addDir("/home/ubuntu/.local/share/mise/shims")
        fs.addDir("/workspace/personal-app")

        val config =
            ServerConfig(
                workspaceRoot = "/workspace",
                homeDir = "/home/ubuntu",
                ghOrgName = "acme",
                ghTokenOrg = "org-token-123",
                ghTokenPersonal = "personal-token-456",
                geminiApiKey = "gemini-key-789",
            )
        val resolver = WorkspaceResolver(config, fs)

        val orgEnv = resolver.prepareWorkspaceEnv("acme-api", "/workspace/acme-api")
        assertEquals("org-token-123", orgEnv["GH_TOKEN"])
        assertEquals("org-token-123", orgEnv["GITHUB_TOKEN"])
        assertEquals("gemini-key-789", orgEnv["GEMINI_API_KEY"])
        assertEquals("kitty", orgEnv["CLI_GRAPHICS"])
        assertEquals("xterm-256color", orgEnv["TERM"])
        assertEquals("truecolor", orgEnv["COLORTERM"])
        assertEquals("/home/ubuntu/.config/gh_acme-api", orgEnv["GH_CONFIG_DIR"])
        assertEquals(
            "/home/ubuntu/.config/containers/storage_acme-api.conf",
            orgEnv["CONTAINERS_STORAGE_CONF"],
        )
        assertEquals("/tmp/run_containers_acme-api", orgEnv["XDG_RUNTIME_DIR"])
        assertTrue(orgEnv["PATH"]!!.startsWith("/home/ubuntu/.local/share/mise/shims:/home/ubuntu/.local/bin:"))
        assertTrue("/home/ubuntu/.local/share/containers_acme-api" in fs.chmod700Paths)
        assertTrue("/tmp/run_containers_acme-api" in fs.chmod700Paths)

        val storageConf = fs.files["/home/ubuntu/.config/containers/storage_acme-api.conf"].orEmpty()
        assertTrue(storageConf.contains("mount_program = \"/usr/bin/fuse-overlayfs\""))

        val personalEnv = resolver.prepareWorkspaceEnv("personal-app", "/workspace/personal-app")
        assertEquals("personal-token-456", personalEnv["GH_TOKEN"])
        assertEquals("personal-token-456", personalEnv["GITHUB_TOKEN"])
    }

    @Test
    fun agentStateParserMatchesTitleScriptAndAndroidParity() {
        assertEquals(AgentState.IDLE, AgentStateParser.fromWindowTitle("● idle | orbit"))
        assertEquals(AgentState.THINKING, AgentStateParser.fromWindowTitle("◆ thinking | my-ws"))
        assertEquals(AgentState.WORKING, AgentStateParser.fromWindowTitle("⚙ working | my-ws"))
        assertEquals(AgentState.TOOL_USE, AgentStateParser.fromWindowTitle("🔧 tool_use | my-ws"))
        assertEquals(AgentState.REVIEWING, AgentStateParser.fromWindowTitle("🔍 reviewing | my-ws"))
        assertEquals(AgentState.WAITING, AgentStateParser.fromWindowTitle("⏳ waiting | my-ws"))
        assertEquals(AgentState.STARTING, AgentStateParser.fromWindowTitle("🚀 starting | my-ws"))
        assertEquals(AgentState.ERROR, AgentStateParser.fromWindowTitle("✖ error | my-ws"))
        assertNull(AgentStateParser.fromWindowTitle("bash"))
    }

    @Test
    fun ensureWorkspaceProjectHandlesMultiProjectAndSingleProjectReuse() {
        val multiFs = InMemoryWorkspaceFs()
        val multiConfig = ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu")
        val multiResolver = WorkspaceResolver(multiConfig, multiFs)

        val alphaId = multiResolver.ensureWorkspaceProject("alpha", "/workspace/alpha")
        val alphaConfig = multiFs.files["/home/ubuntu/.gemini/config/projects/$alphaId.json"]
        assertTrue(alphaConfig != null)
        assertTrue(alphaConfig.contains("\"name\": \"alpha\""))
        assertTrue(alphaConfig.contains("\"folderUri\": \"file:///workspace/alpha\""))

        val singleFs = InMemoryWorkspaceFs()
        singleFs.addDir("/workspace/.git")
        val singleResolver = WorkspaceResolver(multiConfig, singleFs)
        val singleId = singleResolver.ensureWorkspaceProject("default", "/workspace")
        val singleConfig = singleFs.files["/home/ubuntu/.gemini/config/projects/$singleId.json"]
        assertTrue(singleConfig != null)
        assertTrue(singleConfig.contains("\"name\": \"workspace\""))
        assertTrue(singleConfig.contains("\"folderUri\": \"file:///workspace\""))

        val reuseFs = InMemoryWorkspaceFs()
        val existingId = "127a893d-14c2-4fc6-8abc-3b49cf2b40b8"
        reuseFs.addFile(
            "/home/ubuntu/.gemini/config/projects/$existingId.json",
            """
            {
              "id": "$existingId",
              "name": "workspace",
              "projectResources": {
                "resources": [{ "folderUri": "file:///workspace" }]
              }
            }
            """.trimIndent(),
        )
        val reuseResolver = WorkspaceResolver(multiConfig, reuseFs)
        assertEquals(existingId, reuseResolver.ensureWorkspaceProject("default", "/workspace"))
    }

    @Test
    fun extractGitRemoteOwnerParsesHttpsEmbeddedCredsSshAndRejectsLocalPaths() {
        val resolver = WorkspaceResolver(ServerConfig(), InMemoryWorkspaceFs())

        assertEquals(
            "ExampleOrg",
            resolver.extractGitRemoteOwner("https://github.com/ExampleOrg/example-web.git"),
        )
        assertEquals(
            "ExampleOrg",
            resolver.extractGitRemoteOwner("https://x-access-token:secret123@github.com/ExampleOrg/example-cli.git"),
        )
        assertEquals(
            "ExampleOrg",
            resolver.extractGitRemoteOwner("git@github.com:ExampleOrg/example-mobile.git"),
        )
        assertEquals(
            "ExampleOrg",
            resolver.extractGitRemoteOwner("ssh://git@github.com:22/ExampleOrg/repo.git"),
        )
        assertNull(resolver.extractGitRemoteOwner("/workspace/repo"))
        assertNull(resolver.extractGitRemoteOwner("file:///local/repo"))
    }

    @Test
    fun resolveGitHubTokenMatchesCaseInsensitiveMultiRepoAndSingleRepo() {
        val fs = InMemoryWorkspaceFs()
        fs.addFile(
            "/workspace/exampleorg/example-web/.git/config",
            """
            [remote "origin"]
                url = git@github.com:ExampleOrg/example-web.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/exampleorg/example-cli/.git/config",
            """
            [remote "origin"]
                url = https://github.com/ExampleOrg/example-cli.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/example-cli/.git/config",
            """
            [Remote "origin"]
                URL = "https://github.com/ExampleOrg/example-cli.git"
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/client-repos/web-app/.git/config",
            """
            [remote "origin"]
                url = https://github.com/ExampleOrg/web-app.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/client-repos/web-app-wt/.git",
            "gitdir: /workspace/client-repos/web-app/.git/worktrees/web-app-wt\n",
        )
        fs.addFile("/workspace/client-repos/web-app/.git/worktrees/web-app-wt/commondir", "../..\n")
        fs.addFile(
            "/workspace/orbit/orbit/.git/config",
            """
            [remote "origin"]
                url = https://github.com/JohNan/orbit.git
            """.trimIndent(),
        )
        fs.addDir("/workspace/exampleorg-empty")

        val orgConfig =
            ServerConfig(
                workspaceRoot = "/workspace",
                homeDir = "/home/ubuntu",
                ghOrgName = "ExampleOrg",
                ghTokenOrg = "org-token-123",
                ghTokenPersonal = "personal-token-456",
            )
        val orgResolver = WorkspaceResolver(orgConfig, fs)

        assertEquals(
            listOf(
                "https://github.com/ExampleOrg/example-cli.git",
                "git@github.com:ExampleOrg/example-web.git",
            ),
            orgResolver.readWorkspaceGitOriginUrls("/workspace/exampleorg"),
        )

        val multiOrgResolution = orgResolver.resolveGitHubToken("exampleorg", "/workspace/exampleorg")
        assertEquals(GitHubTokenScope.ORG, multiOrgResolution.scope)
        assertEquals("child-remote", multiOrgResolution.reason)
        assertEquals("org-token-123", multiOrgResolution.token)
        val multiOrgEnv = orgResolver.prepareWorkspaceEnv("exampleorg", "/workspace/exampleorg")
        assertEquals("org-token-123", multiOrgEnv["GH_TOKEN"])
        assertEquals("org-token-123", multiOrgEnv["GITHUB_TOKEN"])

        val lowerOrgResolver =
            WorkspaceResolver(orgConfig.copy(ghOrgName = "exampleorg"), fs)
        val singleOrgResolution = lowerOrgResolver.resolveGitHubToken("example-cli", "/workspace/example-cli")
        assertEquals(GitHubTokenScope.ORG, singleOrgResolution.scope)
        assertEquals("root-remote", singleOrgResolution.reason)
        assertEquals("org-token-123", singleOrgResolution.token)

        assertEquals(
            listOf(
                "https://github.com/ExampleOrg/web-app.git",
                "https://github.com/ExampleOrg/web-app.git",
            ),
            orgResolver.readWorkspaceGitOriginUrls("/workspace/client-repos"),
        )
        val unrelatedFolderResolution = orgResolver.resolveGitHubToken("client-repos", "/workspace/client-repos")
        assertEquals(GitHubTokenScope.ORG, unrelatedFolderResolution.scope)
        assertEquals("child-remote", unrelatedFolderResolution.reason)

        val personalMultiResolution = orgResolver.resolveGitHubToken("orbit", "/workspace/orbit")
        assertEquals(GitHubTokenScope.PERSONAL, personalMultiResolution.scope)
        assertEquals("child-remote-personal", personalMultiResolution.reason)
        assertEquals("personal-token-456", personalMultiResolution.token)

        val emptyOrgResolution = orgResolver.resolveGitHubToken("exampleorg", "/workspace/exampleorg-empty")
        assertEquals(GitHubTokenScope.ORG, emptyOrgResolution.scope)
        assertEquals("workspace-name", emptyOrgResolution.reason)
        assertEquals("org-token-123", emptyOrgResolution.token)
    }

    @Test
    fun resolveGitHubTokenPreventsFalsePositivesAndSupportsMultipleOrgsAndMissingOrgToken() {
        val fs = InMemoryWorkspaceFs()
        fs.addFile(
            "/workspace/exampleorg-notes/.git/config",
            """
            [remote "origin"]
                url = https://github.com/JohNan/exampleorg-notes.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/partner-service/.git/config",
            """
            [remote "origin"]
                url = https://x-access-token:embedded-cred-secret@github.com/AcmeCorp/partner-service.git
            """.trimIndent(),
        )

        val logs = mutableListOf<String>()
        val multiOrgConfig =
            ServerConfig(
                workspaceRoot = "/workspace",
                homeDir = "/home/ubuntu",
                ghOrgName = "ExampleOrg, AcmeCorp",
                ghTokenOrg = "org-token-secret",
                ghTokenPersonal = "personal-token-secret",
            )
        val resolver = WorkspaceResolver(multiOrgConfig, fs) { logs.add(it) }

        val falsePositiveResolution = resolver.resolveGitHubToken("exampleorg-notes", "/workspace/exampleorg-notes")
        assertEquals(GitHubTokenScope.PERSONAL, falsePositiveResolution.scope)
        assertEquals("root-remote-personal", falsePositiveResolution.reason)
        assertEquals("personal-token-secret", falsePositiveResolution.token)

        val secondOrgEnv = resolver.prepareWorkspaceEnv("partner-service", "/workspace/partner-service")
        assertEquals("org-token-secret", secondOrgEnv["GH_TOKEN"])
        assertEquals("org-token-secret", secondOrgEnv["GITHUB_TOKEN"])

        assertEquals(1, logs.size)
        val authLog = logs.single()
        assertEquals("[auth] workspace=partner-service scope=org reason=root-remote", authLog)
        assertFalse(authLog.contains("org-token-secret"))
        assertFalse(authLog.contains("personal-token-secret"))
        assertFalse(authLog.contains("embedded-cred-secret"))
        assertFalse(authLog.contains("x-access-token"))

        val missingOrgTokenConfig = multiOrgConfig.copy(ghTokenOrg = null)
        val missingOrgResolver = WorkspaceResolver(missingOrgTokenConfig, fs)
        val missingResolution = missingOrgResolver.resolveGitHubToken("partner-service", "/workspace/partner-service")
        assertEquals(GitHubTokenScope.NONE, missingResolution.scope)
        assertNull(missingResolution.token)
        assertEquals("root-remote-org-token-missing", missingResolution.reason)

        val missingEnv = missingOrgResolver.prepareWorkspaceEnv("partner-service", "/workspace/partner-service")
        assertNull(missingEnv["GH_TOKEN"])
        assertNull(missingEnv["GITHUB_TOKEN"])
    }

    @Test
    fun prepareWorkspaceEnvInheritsCustomEnvVarsAndStripsSensitiveAndInternalVars() {
        val fs =
            InMemoryWorkspaceFs(
                envMap =
                    mapOf(
                        "PATH" to "/usr/local/bin:/usr/bin",
                        "CUSTOM_SERVICE_TOKEN" to "service-long-lived-token",
                        "CUSTOM_API_KEY" to "custom-secret-key",
                        "TZ" to "Europe/Stockholm",
                        "HTTP_PROXY" to "http://proxy.internal:8080",
                        "EMPTY_VAR" to "",
                        "GH_TOKEN_ORG" to "secret-org-token",
                        "GH_TOKEN_PERSONAL" to "secret-personal-token",
                        "GH_ORG_NAME" to "ExampleOrg",
                        "GH_ORG_TOKENS" to "jn-apps=secret-jn-apps-token",
                        "GH_TOKEN" to "parent-gh-token",
                        "GITHUB_TOKEN" to "parent-github-token",
                        "ORBIT_PORT" to "7681",
                        "ORBIT_API_PORT" to "7682",
                        "ORBIT_HOST" to "0.0.0.0",
                        "ORBIT_WORKSPACE_DIR" to "/workspace",
                        "ORBIT_AGY_BIN" to "/usr/local/bin/agy",
                        "ORBIT_PERSONA_DIR" to "/opt/persona",
                        "ORBIT_ADD_DIRS" to "/opt/orbit/addons:/opt/persona",
                        "ORBIT_PODMAN_ISOLATION" to "auto",
                        "ORBIT_TOOL_PERMISSION" to "always-proceed",
                        "ORBIT_AUTO_UPDATE" to "true",
                        "ORBIT_PODMAN_APPARMOR" to "orbit-podman",
                        "ORBIT_CONFIG_DIR" to "/home/ubuntu/.config/orbit",
                        "ORBIT_MAX_WS_FRAME_BYTES" to "1048576",
                        "ORBIT_AUTH_TOKEN" to "super-secret-auth",
                        "ORBIT_CORS_ORIGIN" to "https://orbit.example.com",
                        "ORBIT_MAX_SCROLLBACK" to "2000",
                        "ORBIT_MAX_IMAGE_MB" to "8",
                        "ORBIT_WS_COMPRESSION" to "false",
                        "ORBIT_DELTA_BUFFER_KB" to "128",
                        "PWD" to "/stale/pwd",
                        "OLDPWD" to "/stale/oldpwd",
                        "SHLVL" to "3",
                        "_" to "/usr/local/bin/orbit-server",
                        "HOME" to "/wrong/home",
                        "USER" to "root",
                        "SHELL" to "/bin/sh",
                        "TERM" to "dumb",
                        "GH_CONFIG_DIR" to "/wrong/gh",
                        "CONTAINERS_STORAGE_CONF" to "/wrong/storage.conf",
                        "XDG_RUNTIME_DIR" to "/wrong/xdg",
                        "CLI_GRAPHICS" to "none",
                    ),
            )
        fs.addFile("/usr/bin/podman")
        fs.addFile("/usr/bin/fuse-overlayfs")
        fs.addFile("/usr/bin/gh")
        fs.addDir("/home/ubuntu/.local/share/mise/shims")
        fs.addDir("/workspace/ha")

        val resolver =
            WorkspaceResolver(
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    ghOrgName = null,
                    ghTokenOrg = null,
                    ghTokenPersonal = null,
                ),
                fs,
            )

        assertEquals(GitHubTokenScope.NONE, resolver.resolveGitHubToken("ha", "/workspace/ha").scope)

        val env = resolver.prepareWorkspaceEnv("ha", "/workspace/ha")

        assertEquals("service-long-lived-token", env["CUSTOM_SERVICE_TOKEN"])
        assertEquals("custom-secret-key", env["CUSTOM_API_KEY"])
        assertEquals("Europe/Stockholm", env["TZ"])
        assertEquals("http://proxy.internal:8080", env["HTTP_PROXY"])
        assertFalse("EMPTY_VAR" in env)

        val stripped =
            listOf(
                "GH_TOKEN_ORG",
                "GH_TOKEN_PERSONAL",
                "GH_ORG_NAME",
                "GH_ORG_TOKENS",
                "GH_TOKEN",
                "GITHUB_TOKEN",
                "ORBIT_PORT",
                "ORBIT_API_PORT",
                "ORBIT_HOST",
                "ORBIT_WORKSPACE_DIR",
                "ORBIT_AGY_BIN",
                "ORBIT_PERSONA_DIR",
                "ORBIT_ADD_DIRS",
                "ORBIT_PODMAN_ISOLATION",
                "ORBIT_TOOL_PERMISSION",
                "ORBIT_AUTO_UPDATE",
                "ORBIT_PODMAN_APPARMOR",
                "ORBIT_CONFIG_DIR",
                "ORBIT_MAX_WS_FRAME_BYTES",
                "ORBIT_AUTH_TOKEN",
                "ORBIT_CORS_ORIGIN",
                "ORBIT_MAX_SCROLLBACK",
                "ORBIT_MAX_IMAGE_MB",
                "ORBIT_WS_COMPRESSION",
                "ORBIT_DELTA_BUFFER_KB",
                "PWD",
                "OLDPWD",
                "SHLVL",
                "_",
            )
        for (key in stripped) {
            assertNull(env[key], "Expected $key to be stripped from PTY env")
        }

        assertEquals("/home/ubuntu", env["HOME"])
        assertEquals("root", env["USER"])
        assertEquals("/bin/bash", env["SHELL"])
        assertEquals("xterm-256color", env["TERM"])
        assertEquals("kitty", env["CLI_GRAPHICS"])
        assertEquals("/home/ubuntu/.config/gh_ha", env["GH_CONFIG_DIR"])
        assertEquals("/home/ubuntu/.config/containers/storage_ha.conf", env["CONTAINERS_STORAGE_CONF"])
        assertEquals("/tmp/run_containers_ha", env["XDG_RUNTIME_DIR"])
        assertTrue(env["PATH"]!!.startsWith("/home/ubuntu/.local/share/mise/shims:/home/ubuntu/.local/bin:"))
    }

    @Test
    fun prepareWorkspaceEnvDefaultsUserToUbuntuWhenHostUserMissingOrBlank() {
        val fsMissing = InMemoryWorkspaceFs()
        fsMissing.addDir("/workspace/ha")
        val resolverMissing =
            WorkspaceResolver(
                ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"),
                fsMissing,
            )
        assertEquals("ubuntu", resolverMissing.prepareWorkspaceEnv("ha", "/workspace/ha")["USER"])

        val fsBlank = InMemoryWorkspaceFs(envMap = mapOf("USER" to "   "))
        fsBlank.addDir("/workspace/ha")
        val resolverBlank =
            WorkspaceResolver(
                ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu"),
                fsBlank,
            )
        assertEquals("ubuntu", resolverBlank.prepareWorkspaceEnv("ha", "/workspace/ha")["USER"])
    }

    @Test
    fun prepareWorkspaceEnvOmitsOptionalToolsInSlimCoreAutoMode() {
        val fs =
            InMemoryWorkspaceFs(
                envMap = mapOf("PATH" to "/usr/local/bin:/usr/bin"),
            )
        fs.addDir("/workspace/slim")

        val resolver =
            WorkspaceResolver(
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    podmanIsolation = PodmanIsolationMode.AUTO,
                ),
                fs,
            )

        val env = resolver.prepareWorkspaceEnv("slim", "/workspace/slim")

        assertNull(env["CONTAINERS_STORAGE_CONF"])
        assertNull(env["XDG_RUNTIME_DIR"])
        assertNull(env["GH_CONFIG_DIR"])
        assertEquals("/home/ubuntu/.local/bin:/usr/local/bin:/usr/bin", env["PATH"])
        assertFalse(env["PATH"]!!.contains("mise/shims"))
        assertTrue(fs.chmod700Paths.isEmpty())
        assertFalse("/home/ubuntu/.config/gh_slim" in fs.dirs)
        assertFalse("/home/ubuntu/.config/containers/storage_slim.conf" in fs.files)
    }

    @Test
    fun prepareWorkspaceEnvDisablesPodmanWhenExplicitlyDisabledEvenWithBinariesPresent() {
        val fs = InMemoryWorkspaceFs()
        fs.addFile("/usr/bin/podman")
        fs.addFile("/usr/bin/fuse-overlayfs")
        fs.addDir("/workspace/no-podman")

        val resolver =
            WorkspaceResolver(
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    podmanIsolation = PodmanIsolationMode.DISABLED,
                ),
                fs,
            )

        val env = resolver.prepareWorkspaceEnv("no-podman", "/workspace/no-podman")

        assertNull(env["CONTAINERS_STORAGE_CONF"])
        assertNull(env["XDG_RUNTIME_DIR"])
        assertTrue(fs.chmod700Paths.isEmpty())
        assertFalse("/home/ubuntu/.config/containers/storage_no-podman.conf" in fs.files)
    }

    @Test
    fun prepareWorkspaceEnvForcesPodmanWhenExplicitlyEnabledWithoutBinaries() {
        val fs = InMemoryWorkspaceFs()
        fs.addDir("/workspace/force-podman")

        val resolver =
            WorkspaceResolver(
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    podmanIsolation = PodmanIsolationMode.ENABLED,
                ),
                fs,
            )

        val env = resolver.prepareWorkspaceEnv("force-podman", "/workspace/force-podman")

        assertEquals(
            "/home/ubuntu/.config/containers/storage_force-podman.conf",
            env["CONTAINERS_STORAGE_CONF"],
        )
        assertEquals("/tmp/run_containers_force-podman", env["XDG_RUNTIME_DIR"])
        assertTrue("/home/ubuntu/.local/share/containers_force-podman" in fs.chmod700Paths)
        assertTrue("/tmp/run_containers_force-podman" in fs.chmod700Paths)
        assertTrue("/home/ubuntu/.config/containers/storage_force-podman.conf" in fs.files)
    }

    @Test
    fun serverConfigFromEnvParsesAddDirsPodmanIsolationAndStripsThemFromPtyEnv() {
        val populated =
            ServerConfig.fromEnv { key ->
                when (key) {
                    "ORBIT_ADD_DIRS" -> " /opt/orbit/addons : /opt/persona : /opt/orbit/addons : "
                    "ORBIT_PODMAN_ISOLATION" -> "ENABLED"
                    else -> null
                }
            }
        assertEquals(listOf("/opt/orbit/addons", "/opt/persona"), populated.addDirs)
        assertEquals(listOf("/opt/orbit/addons", "/opt/persona"), populated.effectiveAddDirs())
        assertEquals(PodmanIsolationMode.ENABLED, populated.podmanIsolation)

        val emptyAddDirs =
            ServerConfig.fromEnv { key ->
                when (key) {
                    "ORBIT_ADD_DIRS" -> ""
                    "ORBIT_PODMAN_ISOLATION" -> "disabled"
                    else -> null
                }
            }
        assertEquals(emptyList(), emptyAddDirs.addDirs)
        assertEquals(emptyList(), emptyAddDirs.effectiveAddDirs())
        assertEquals(PodmanIsolationMode.DISABLED, emptyAddDirs.podmanIsolation)

        val unsetFallback = ServerConfig.fromEnv { null }
        assertNull(unsetFallback.addDirs)
        assertEquals(listOf(ServerConfig.DEFAULT_ADDONS_DIR, "/opt/persona"), unsetFallback.effectiveAddDirs())
        assertEquals(PodmanIsolationMode.AUTO, unsetFallback.podmanIsolation)

        assertEquals(
            PodmanIsolationMode.ENABLED,
            ServerConfig.fromEnv { if (it == "ORBIT_PODMAN_ISOLATION") "1" else null }.podmanIsolation,
        )
        assertEquals(
            PodmanIsolationMode.DISABLED,
            ServerConfig.fromEnv { if (it == "ORBIT_PODMAN_ISOLATION") "false" else null }.podmanIsolation,
        )

        val fs =
            InMemoryWorkspaceFs(
                envMap =
                    mapOf(
                        "ORBIT_ADD_DIRS" to "/custom/a:/custom/b",
                        "ORBIT_PODMAN_ISOLATION" to "disabled",
                    ),
            )
        fs.addDir("/workspace/demo")
        val env = WorkspaceResolver(populated, fs).prepareWorkspaceEnv("demo", "/workspace/demo")
        assertNull(env["ORBIT_ADD_DIRS"])
        assertNull(env["ORBIT_PODMAN_ISOLATION"])
    }

    @Test
    fun resolveGitHubTokenSupportsPerOrgTokensAndPrecedenceOverLegacyOrg() {
        val fs = InMemoryWorkspaceFs()
        fs.addFile(
            "/workspace/jn-app/.git/config",
            """
            [remote "origin"]
                url = https://github.com/JN-Apps/my-app.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/jn-special/.git/config",
            """
            [remote "origin"]
                url = git@github.com:jn-apps/special-repo.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/jn-multi/svc/.git/config",
            """
            [remote "origin"]
                url = https://github.com/jn-apps/svc.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/legacy-repo/.git/config",
            """
            [remote "origin"]
                url = https://github.com/LegacyOrg/tool.git
            """.trimIndent(),
        )
        fs.addFile(
            "/workspace/personal-repo/.git/config",
            """
            [remote "origin"]
                url = https://github.com/JohNan/orbit.git
            """.trimIndent(),
        )
        fs.addDir("/workspace/jn-apps-empty")

        val logs = mutableListOf<String>()
        val config =
            ServerConfig(
                workspaceRoot = "/workspace",
                homeDir = "/home/ubuntu",
                ghOrgName = "LegacyOrg, jn-apps",
                ghTokenOrg = "legacy-org-token",
                ghTokenPersonal = "personal-token",
                ghOrgTokens =
                    mapOf(
                        "jn-apps" to "jn-apps-token-secret",
                        "jn-apps/special-repo" to "special-repo-token-secret",
                    ),
            )
        val resolver = WorkspaceResolver(config, fs) { logs.add(it) }

        val orgEnv = resolver.prepareWorkspaceEnv("jn-app", "/workspace/jn-app")
        assertEquals("jn-apps-token-secret", orgEnv["GH_TOKEN"])
        assertEquals("jn-apps-token-secret", orgEnv["GITHUB_TOKEN"])

        val repoOverride = resolver.resolveGitHubToken("jn-special", "/workspace/jn-special")
        assertEquals(GitHubTokenScope.ORG, repoOverride.scope)
        assertEquals("special-repo-token-secret", repoOverride.token)
        assertEquals("root-remote", repoOverride.reason)
        assertEquals("jn-apps/special-repo", repoOverride.matchedOrg)

        val childMatch = resolver.resolveGitHubToken("jn-multi", "/workspace/jn-multi")
        assertEquals(GitHubTokenScope.ORG, childMatch.scope)
        assertEquals("jn-apps-token-secret", childMatch.token)
        assertEquals("child-remote", childMatch.reason)
        assertEquals("jn-apps", childMatch.matchedOrg)

        val workspaceFallback = resolver.resolveGitHubToken("jn-apps-empty", "/workspace/jn-apps-empty")
        assertEquals(GitHubTokenScope.ORG, workspaceFallback.scope)
        assertEquals("jn-apps-token-secret", workspaceFallback.token)
        assertEquals("workspace-name", workspaceFallback.reason)
        assertEquals("jn-apps", workspaceFallback.matchedOrg)

        val legacyMatch = resolver.resolveGitHubToken("legacy-repo", "/workspace/legacy-repo")
        assertEquals(GitHubTokenScope.ORG, legacyMatch.scope)
        assertEquals("legacy-org-token", legacyMatch.token)
        assertEquals("root-remote", legacyMatch.reason)
        assertNull(legacyMatch.matchedOrg)

        val personalMatch = resolver.resolveGitHubToken("personal-repo", "/workspace/personal-repo")
        assertEquals(GitHubTokenScope.PERSONAL, personalMatch.scope)
        assertEquals("personal-token", personalMatch.token)
        assertEquals("root-remote-personal", personalMatch.reason)
        assertNull(personalMatch.matchedOrg)

        assertEquals(1, logs.size)
        val authLog = logs.single()
        assertEquals("[auth] workspace=jn-app scope=org org=jn-apps reason=root-remote", authLog)
        assertFalse(authLog.contains("jn-apps-token-secret"))
        assertFalse(authLog.contains("special-repo-token-secret"))
        assertFalse(authLog.contains("legacy-org-token"))
        assertFalse(authLog.contains("personal-token"))
    }
}
