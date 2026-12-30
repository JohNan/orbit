package com.johnan.orbit.server.workspace

import com.johnan.orbit.server.PodmanIsolationMode
import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.chmod0700
import com.johnan.orbit.server.fileExists
import com.johnan.orbit.server.getEnv
import com.johnan.orbit.server.isDirectory
import com.johnan.orbit.server.listFiles
import com.johnan.orbit.server.listSubdirectories
import com.johnan.orbit.server.mkdirs
import com.johnan.orbit.server.readTextOrNull
import com.johnan.orbit.server.writeText

/**
 * Filesystem and environment abstraction enabling deterministic unit testing of [WorkspaceResolver].
 */
interface WorkspaceFs {
    fun getEnv(name: String): String?

    fun getAllEnv(): Map<String, String>

    fun fileExists(path: String): Boolean

    fun isDirectory(path: String): Boolean

    fun mkdirs(path: String): Boolean

    fun chmod0700(path: String): Boolean

    fun readTextOrNull(path: String): String?

    fun writeText(
        path: String,
        content: String,
    ): Boolean

    fun listSubdirectories(path: String): List<String>

    fun listFiles(path: String): List<String>
}

/**
 * Default [WorkspaceFs] backed by platform filesystem primitives.
 */
object PlatformWorkspaceFs : WorkspaceFs {
    override fun getEnv(name: String): String? =
        com.johnan.orbit.server
            .getEnv(name)

    override fun getAllEnv(): Map<String, String> =
        com.johnan.orbit.server
            .getAllEnv()

    override fun fileExists(path: String): Boolean =
        com.johnan.orbit.server
            .fileExists(path)

    override fun isDirectory(path: String): Boolean =
        com.johnan.orbit.server
            .isDirectory(path)

    override fun mkdirs(path: String): Boolean =
        com.johnan.orbit.server
            .mkdirs(path)

    override fun chmod0700(path: String): Boolean =
        com.johnan.orbit.server
            .chmod0700(path)

    override fun readTextOrNull(path: String): String? =
        com.johnan.orbit.server
            .readTextOrNull(path)

    override fun writeText(
        path: String,
        content: String,
    ): Boolean =
        com.johnan.orbit.server
            .writeText(path, content)

    override fun listSubdirectories(path: String): List<String> =
        com.johnan.orbit.server
            .listSubdirectories(path)

    override fun listFiles(path: String): List<String> =
        com.johnan.orbit.server
            .listFiles(path)
}

/**
 * Resolved GitHub authentication scope for a workspace PTY session.
 */
enum class GitHubTokenScope {
    ORG,
    PERSONAL,
    NONE,
}

/**
 * Result of resolving the GitHub token for a workspace, with a redacted diagnostic [reason].
 */
data class GitHubTokenResolution(
    val scope: GitHubTokenScope,
    val token: String?,
    val reason: String,
    val matchedOrg: String? = null,
)

/**
 * Resolves workspace IDs, directories, git remotes, per-workspace isolation configs, and PTY environment variables.
 */
class WorkspaceResolver(
    private val config: ServerConfig,
    private val fs: WorkspaceFs = PlatformWorkspaceFs,
    private val onLog: (String) -> Unit = {},
) {
    private val projectManager = AgyProjectManager(config, fs)

    /**
     * Ensures an Antigravity CLI project config exists for [targetDir] and returns its project UUID.
     */
    fun ensureWorkspaceProject(
        safeId: String,
        targetDir: String,
    ): String = projectManager.ensureProject(safeId, targetDir)

    /**
     * Sanitizes raw workspace names by replacing unsafe characters with `_` and falling back to `"default"`.
     */
    fun sanitizeWorkspaceId(raw: String?): String {
        if (raw.isNullOrBlank()) return "default"
        val sanitized = raw.replace(UNSAFE_ID_REGEX, "_")
        return sanitized.ifEmpty { "default" }
    }

    /**
     * Returns true when [root] itself is a single mounted project (contains `.git`, `package.json`, or `README.md`).
     */
    fun isSingleProjectWorkspace(root: String = config.workspaceRoot): Boolean {
        val cleanRoot = root.trimEnd('/').ifEmpty { "/" }
        return SINGLE_PROJECT_MARKERS.any { marker ->
            fs.fileExists("$cleanRoot/$marker")
        }
    }

    /**
     * Resolves and ensures the target working directory for [safeId].
     */
    fun resolveTargetDirectory(safeId: String): String {
        val cleanId = sanitizeWorkspaceId(safeId)
        val cleanRoot = config.workspaceRoot.trimEnd('/').ifEmpty { "/" }
        if (cleanId == "default" && isSingleProjectWorkspace(cleanRoot)) {
            return cleanRoot
        }
        val targetDir = "$cleanRoot/$cleanId"
        fs.mkdirs(targetDir)
        return targetDir
    }

    /**
     * Extracts `[remote "origin"] url = ...` from `<targetDir>/.git/config` or a `.git` gitdir pointer file.
     */
    fun readGitOriginUrl(targetDir: String): String? {
        val cleanTarget = targetDir.trimEnd('/').ifEmpty { "/" }
        val dotGitPath = "$cleanTarget/.git"
        if (!fs.fileExists(dotGitPath)) return null

        if (fs.isDirectory(dotGitPath)) {
            val configText = fs.readTextOrNull("$dotGitPath/config") ?: return null
            return parseOriginUrlFromGitConfig(configText)
        }

        val dotGitText = fs.readTextOrNull(dotGitPath) ?: return null
        val gitDirRef =
            dotGitText
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("gitdir:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null

        val resolvedGitDir = resolveRelativePath(cleanTarget, gitDirRef)
        val directConfig = fs.readTextOrNull("$resolvedGitDir/config")
        if (directConfig != null) {
            parseOriginUrlFromGitConfig(directConfig)?.let { return it }
        }

        val commonDirRef = fs.readTextOrNull("$resolvedGitDir/commondir")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val resolvedCommonDir = resolveRelativePath(resolvedGitDir, commonDirRef)
        val commonConfig = fs.readTextOrNull("$resolvedCommonDir/config") ?: return null
        return parseOriginUrlFromGitConfig(commonConfig)
    }

    /**
     * Returns `[remote "origin"]` URLs from [targetDir] if it is a git repo/worktree, or from its direct non-hidden subdirectories.
     */
    fun readWorkspaceGitOriginUrls(targetDir: String): List<String> {
        val cleanTarget = targetDir.trimEnd('/').ifEmpty { "/" }
        return readGitOriginUrl(cleanTarget)?.let { listOf(it) } ?: readChildGitOriginUrls(cleanTarget)
    }

    /**
     * Extracts the repository owner/organization segment from HTTPS, SSH scheme, or SCP-style git [remoteUrl]s.
     * Returns `null` for local filesystem paths, `file://` URIs, or malformed remotes.
     */
    fun extractGitRemoteOwner(remoteUrl: String): String? = extractGitRemoteOwnerAndRepo(remoteUrl)?.first

    private fun extractGitRemoteOwnerAndRepo(remoteUrl: String): Pair<String, String>? {
        val trimmed = remoteUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx >= 0) {
            val afterScheme = trimmed.substring(schemeIdx + 3)
            val firstSlash = afterScheme.indexOf('/')
            if (firstSlash <= 0 || firstSlash == afterScheme.lastIndex) return null
            val segments =
                afterScheme
                    .substring(firstSlash + 1)
                    .trimStart('/')
                    .split('/')
                    .filter { it.isNotEmpty() }
            return if (segments.size >= 2) segments[0] to segments[1].removeSuffix(".git") else null
        }

        if (trimmed.startsWith("/")) return null
        val colonIdx = trimmed.indexOf(':')
        val slashIdx = trimmed.indexOf('/')
        if (colonIdx <= 0 || (slashIdx in 0 until colonIdx)) return null
        val segments =
            trimmed
                .substring(colonIdx + 1)
                .trimStart('/')
                .split('/')
                .filter { it.isNotEmpty() }
        return if (segments.size >= 2) segments[0] to segments[1].removeSuffix(".git") else null
    }

    private fun matchOrgTokenForRemote(
        remoteUrl: String,
        orgTokens: List<Pair<String, String>>,
    ): Pair<String, String>? {
        if (orgTokens.isEmpty()) return null
        val ownerAndRepo = extractGitRemoteOwnerAndRepo(remoteUrl)
        val repoMatch =
            orgTokens.firstOrNull { (pattern, _) ->
                if (!pattern.contains('/')) {
                    false
                } else if (ownerAndRepo != null && ownerAndRepo.second.isNotEmpty()) {
                    "${ownerAndRepo.first}/${ownerAndRepo.second}".equals(pattern.removeSuffix(".git"), ignoreCase = true)
                } else {
                    remoteUrl.contains(pattern, ignoreCase = true)
                }
            }
        if (repoMatch != null) return repoMatch

        return orgTokens.firstOrNull { (pattern, _) ->
            if (pattern.contains('/')) {
                false
            } else if (ownerAndRepo != null) {
                ownerAndRepo.first.equals(pattern, ignoreCase = true)
            } else {
                remoteUrl.contains(pattern, ignoreCase = true)
            }
        }
    }

    /**
     * Resolves the GitHub token and scope for [safeId] at [targetDir] using remote ownership before workspace name fallback.
     */
    fun resolveGitHubToken(
        safeId: String,
        targetDir: String,
    ): GitHubTokenResolution {
        val cleanId = sanitizeWorkspaceId(safeId)
        val orgTokens =
            config.ghOrgTokens
                .entries
                .mapNotNull { (key, value) ->
                    val k = key.trim()
                    val v = value.trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) k to v else null
                }
        val orgNames =
            config.ghOrgName
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        val orgToken = config.ghTokenOrg?.trim()?.takeIf { it.isNotEmpty() }
        val personalToken = config.ghTokenPersonal?.trim()?.takeIf { it.isNotEmpty() }

        fun personalResolution(reason: String): GitHubTokenResolution =
            if (personalToken != null) {
                GitHubTokenResolution(GitHubTokenScope.PERSONAL, personalToken, reason)
            } else {
                GitHubTokenResolution(GitHubTokenScope.NONE, null, "$reason-token-missing")
            }

        fun orgResolution(reason: String): GitHubTokenResolution =
            if (orgToken != null) {
                GitHubTokenResolution(GitHubTokenScope.ORG, orgToken, reason)
            } else {
                GitHubTokenResolution(GitHubTokenScope.NONE, null, "$reason-org-token-missing")
            }

        if (orgTokens.isEmpty() && orgNames.isEmpty()) {
            return personalResolution("default-personal")
        }

        val cleanTarget = targetDir.trimEnd('/').ifEmpty { "/" }
        val rootRemote = readGitOriginUrl(cleanTarget)
        if (rootRemote != null) {
            matchOrgTokenForRemote(rootRemote, orgTokens)?.let { (org, token) ->
                return GitHubTokenResolution(GitHubTokenScope.ORG, token, "root-remote", matchedOrg = org)
            }
            return if (matchesOrgRemote(rootRemote, orgNames)) {
                orgResolution("root-remote")
            } else {
                personalResolution("root-remote-personal")
            }
        }

        val childRemotes = readChildGitOriginUrls(cleanTarget)
        if (childRemotes.isNotEmpty()) {
            childRemotes.firstNotNullOfOrNull { matchOrgTokenForRemote(it, orgTokens) }?.let { (org, token) ->
                return GitHubTokenResolution(GitHubTokenScope.ORG, token, "child-remote", matchedOrg = org)
            }
            return if (childRemotes.any { matchesOrgRemote(it, orgNames) }) {
                orgResolution("child-remote")
            } else {
                personalResolution("child-remote-personal")
            }
        }

        orgTokens
            .firstOrNull { (pattern, _) ->
                !pattern.contains(
                    '/',
                ) &&
                    cleanId.contains(pattern, ignoreCase = true)
            }?.let { (org, token) ->
                return GitHubTokenResolution(GitHubTokenScope.ORG, token, "workspace-name", matchedOrg = org)
            }
        return if (orgNames.any { cleanId.contains(it, ignoreCase = true) }) {
            orgResolution("workspace-name")
        } else {
            personalResolution("default-personal")
        }
    }

    /**
     * Prepares isolated GitHub CLI config, Podman rootless storage config, token scoping, and full PTY environment.
     */
    fun prepareWorkspaceEnv(
        safeId: String,
        targetDir: String,
    ): Map<String, String> {
        val cleanId = sanitizeWorkspaceId(safeId)
        val home = config.homeDir.trimEnd('/').ifEmpty { "/home/ubuntu" }

        val tokenResolution = resolveGitHubToken(cleanId, targetDir)
        val orgPart = tokenResolution.matchedOrg?.let { " org=$it" }.orEmpty()
        onLog("[auth] workspace=$cleanId scope=${tokenResolution.scope.name.lowercase()}$orgPart reason=${tokenResolution.reason}")
        val activeToken = tokenResolution.token
        val enableGh = activeToken != null || fs.fileExists("/usr/bin/gh") || fs.fileExists("/usr/local/bin/gh")
        val ghConfigDir = if (enableGh) "$home/.config/gh_$cleanId".also { fs.mkdirs(it) } else null

        val enablePodman =
            when (config.podmanIsolation) {
                PodmanIsolationMode.ENABLED -> true
                PodmanIsolationMode.DISABLED -> false
                PodmanIsolationMode.AUTO ->
                    fs.fileExists("/usr/bin/podman") && fs.fileExists("/usr/bin/fuse-overlayfs")
            }
        var containerRuntimeDir: String? = null
        var storageConf: String? = null
        if (enablePodman) {
            val containerStorageDir = "$home/.local/share/containers_$cleanId"
            val runtimeDir = "/tmp/run_containers_$cleanId"
            fs.mkdirs(containerStorageDir)
            fs.mkdirs(runtimeDir)
            fs.chmod0700(containerStorageDir)
            fs.chmod0700(runtimeDir)

            val confPath = "$home/.config/containers/storage_$cleanId.conf"
            val storageContent =
                buildString {
                    appendLine("[storage]")
                    appendLine("driver = \"overlay\"")
                    appendLine("runroot = \"$runtimeDir\"")
                    appendLine("graphroot = \"$containerStorageDir\"")
                    appendLine("[storage.options.overlay]")
                    appendLine("mount_program = \"/usr/bin/fuse-overlayfs\"")
                }
            fs.writeText(confPath, storageContent)
            containerRuntimeDir = runtimeDir
            storageConf = confPath
        }

        val existingPath = fs.getEnv("PATH")?.takeIf { it.isNotBlank() } ?: DEFAULT_PATH
        val miseShims = "$home/.local/share/mise/shims"
        val localBin = "$home/.local/bin"
        val pathPrefixes =
            buildList {
                if (fs.isDirectory(miseShims)) {
                    add(miseShims)
                }
                add(localBin)
            }
        val pathSegments =
            (pathPrefixes + existingPath.split(':'))
                .filter { it.isNotBlank() }
                .distinct()
        val effectivePath = pathSegments.joinToString(":")

        val env = LinkedHashMap<String, String>()
        for ((key, value) in fs.getAllEnv()) {
            if (key.isEmpty() || value.isEmpty() || key in STRIPPED_ENV_KEYS) {
                continue
            }
            env[key] = value
        }
        env["HOME"] = home
        env["USER"] = fs.getEnv("USER")?.trim()?.takeIf { it.isNotEmpty() } ?: "ubuntu"
        env["SHELL"] = "/bin/bash"
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["LANG"] = "C.UTF-8"
        env["LC_ALL"] = "C.UTF-8"
        env["CLI_GRAPHICS"] = "kitty"
        env["PATH"] = effectivePath
        if (ghConfigDir != null) {
            env["GH_CONFIG_DIR"] = ghConfigDir
        }
        if (storageConf != null && containerRuntimeDir != null) {
            env["CONTAINERS_STORAGE_CONF"] = storageConf
            env["XDG_RUNTIME_DIR"] = containerRuntimeDir
        }

        if (activeToken != null) {
            env["GH_TOKEN"] = activeToken
            env["GITHUB_TOKEN"] = activeToken
        }
        config.geminiApiKey?.takeIf { it.isNotBlank() }?.let { key ->
            env["GEMINI_API_KEY"] = key
        }

        return env
    }

    /**
     * Discovers available workspace subdirectories under [ServerConfig.workspaceRoot].
     * Returns an empty list if the root is a single-project mount.
     */
    fun discoverWorkspaces(): List<String> {
        if (isSingleProjectWorkspace(config.workspaceRoot)) {
            return emptyList()
        }
        return fs
            .listSubdirectories(config.workspaceRoot)
            .filter { !it.startsWith(".") }
            .sorted()
    }

    private fun readChildGitOriginUrls(cleanTarget: String): List<String> =
        fs
            .listSubdirectories(cleanTarget)
            .asSequence()
            .filter { !it.startsWith(".") }
            .sorted()
            .mapNotNull { child ->
                val childPath = if (cleanTarget == "/") "/$child" else "$cleanTarget/$child"
                readGitOriginUrl(childPath)
            }.toList()

    private fun matchesOrgRemote(
        remoteUrl: String,
        orgNames: List<String>,
    ): Boolean {
        val owner = extractGitRemoteOwner(remoteUrl)
        return orgNames.any { org ->
            when {
                org.contains('/') -> remoteUrl.contains(org, ignoreCase = true)
                owner != null -> owner.equals(org, ignoreCase = true)
                else -> remoteUrl.contains(org, ignoreCase = true)
            }
        }
    }

    private fun parseOriginUrlFromGitConfig(configText: String): String? {
        var inOriginSection = false
        for (rawLine in configText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) {
                continue
            }
            if (trimmed.startsWith("[")) {
                inOriginSection = ORIGIN_SECTION_REGEX.matches(trimmed)
                continue
            }
            if (inOriginSection) {
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx > 0) {
                    val key = trimmed.substring(0, eqIdx).trim()
                    if (key.equals("url", ignoreCase = true)) {
                        val rawValue = trimmed.substring(eqIdx + 1).trim()
                        val unquoted =
                            if (rawValue.length >= 2 && rawValue.startsWith('"') && rawValue.endsWith('"')) {
                                rawValue.substring(1, rawValue.length - 1)
                            } else {
                                rawValue
                            }
                        return unquoted.trim().takeIf { it.isNotEmpty() }
                    }
                }
            }
        }
        return null
    }

    private fun resolveRelativePath(
        baseDir: String,
        target: String,
    ): String {
        val rawCombined =
            if (target.startsWith("/")) {
                target
            } else {
                "${baseDir.trimEnd('/')}/$target"
            }
        val segments = ArrayList<String>()
        for (part in rawCombined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(part)
            }
        }
        return "/" + segments.joinToString("/")
    }

    companion object {
        private val UNSAFE_ID_REGEX = Regex("[^a-zA-Z0-9_-]")
        private val ORIGIN_SECTION_REGEX = Regex("""^\[\s*[Rr][Ee][Mm][Oo][Tt][Ee]\s+"origin"\s*]$""")
        private val SINGLE_PROJECT_MARKERS = listOf(".git", "package.json", "README.md")
        private const val DEFAULT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        private val STRIPPED_ENV_KEYS =
            setOf(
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
    }
}
