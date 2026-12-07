package com.johnan.orbit.server.session

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.currentTimeMillis
import com.johnan.orbit.server.http.RemoteSessionStatus
import com.johnan.orbit.server.isDirectory
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import com.johnan.orbit.server.spawnPty
import com.johnan.orbit.server.workspace.WorkspaceResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Thread-safe registry mapping sanitized workspace IDs to persistent [WorkspaceSession] instances.
 */
class SessionRegistry(
    private val config: ServerConfig,
    private val resolver: WorkspaceResolver,
    private val scope: CoroutineScope,
    private val ptySpawner: (PtySpawnSpec) -> PtyProcess = ::spawnPty,
    private val nowMs: () -> Long = ::currentTimeMillis,
    private val dirExists: (String) -> Boolean = ::isDirectory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val sessions = LinkedHashMap<String, WorkspaceSession>()
    private var lastCleanupMs: Long = 0L

    /**
     * Returns the current number of registered sessions without locking individual session states.
     */
    suspend fun sessionCount(): Int = mutex.withLock { sessions.size }

    /**
     * Returns an active [WorkspaceSession] for [rawWorkspaceId], creating and starting it if needed.
     */
    suspend fun getOrCreate(rawWorkspaceId: String): WorkspaceSession {
        val safeId = resolver.sanitizeWorkspaceId(rawWorkspaceId)
        mutex.withLock { sessions[safeId] }?.let { existing ->
            existing.ensureStarted()
            return existing
        }
        val targetDir = withContext(ioDispatcher) { resolver.resolveTargetDirectory(safeId) }
        val session =
            mutex.withLock {
                sessions.getOrPut(safeId) {
                    WorkspaceSession(
                        workspaceId = safeId,
                        targetDir = targetDir,
                        env = emptyMap(),
                        config = config,
                        scope = scope,
                        ptySpawner = ptySpawner,
                        projectIdProvider = { resolver.ensureWorkspaceProject(safeId, targetDir) },
                        envProvider = { resolver.prepareWorkspaceEnv(safeId, targetDir) },
                        nowMs = nowMs,
                        ioDispatcher = ioDispatcher,
                    )
                }
            }
        session.ensureStarted()
        return session
    }

    /**
     * Looks up an existing [WorkspaceSession] by [rawWorkspaceId] without creating one.
     */
    suspend fun get(rawWorkspaceId: String): WorkspaceSession? {
        val safeId = resolver.sanitizeWorkspaceId(rawWorkspaceId)
        return mutex.withLock { sessions[safeId] }
    }

    /**
     * Captures status snapshots for all registered sessions.
     */
    suspend fun listStatuses(): List<RemoteSessionStatus> {
        val snapshot = mutex.withLock { sessions.values.toList() }
        return snapshot.map { it.snapshotStatus() }
    }

    /**
     * Restarts an existing session for [rawWorkspaceId]. Returns false if no session is registered.
     */
    suspend fun restart(
        rawWorkspaceId: String,
        continueSession: Boolean = true,
    ): Boolean {
        val safeId = resolver.sanitizeWorkspaceId(rawWorkspaceId)
        val session = mutex.withLock { sessions[safeId] } ?: return false
        session.restart(continueSession)
        return true
    }

    /**
     * Removes and closes the session for [rawWorkspaceId]. Returns false if no session is registered.
     */
    suspend fun remove(rawWorkspaceId: String): Boolean {
        val safeId = resolver.sanitizeWorkspaceId(rawWorkspaceId)
        val session = mutex.withLock { sessions.remove(safeId) } ?: return false
        session.close()
        return true
    }

    /**
     * Throttled cleanup removing sessions whose target workspace directories no longer exist.
     */
    suspend fun cleanupOrphanedSessions(): List<String> {
        val candidates =
            mutex.withLock {
                val now = nowMs()
                if (lastCleanupMs > 0L && now - lastCleanupMs < config.orphanCleanupIntervalMs) {
                    return emptyList()
                }
                lastCleanupMs = now
                sessions.values.filter { it.connectedClientCount() == 0 }
            }
        if (candidates.isEmpty()) return emptyList()
        val missingDirs =
            withContext(ioDispatcher) {
                candidates.filter { !dirExists(it.targetDir) }
            }
        if (missingDirs.isEmpty()) return emptyList()
        val orphans =
            mutex.withLock {
                missingDirs.mapNotNull { candidate ->
                    val current = sessions[candidate.workspaceId]
                    if (current === candidate && current.connectedClientCount() == 0) {
                        sessions.remove(candidate.workspaceId)
                    } else {
                        null
                    }
                }
            }
        for (orphan in orphans) {
            orphan.close()
        }
        return orphans.map { it.workspaceId }
    }

    /**
     * Terminates all active sessions and clears the registry.
     */
    suspend fun shutdownAll() {
        val all =
            mutex.withLock {
                val list = sessions.values.toList()
                sessions.clear()
                list
            }
        for (session in all) {
            session.close()
        }
    }
}
