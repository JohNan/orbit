package com.johnan.orbit.server.session

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import com.johnan.orbit.server.workspace.WorkspaceFs
import com.johnan.orbit.server.workspace.WorkspaceResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RegistryTestFs : WorkspaceFs {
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
        val slash = path.lastIndexOf('/')
        if (slash > 0) {
            addDir(path.substring(0, slash))
        }
        files[path] = content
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

private class RegistryFakePty(
    override val pid: Int,
) : PtyProcess {
    private val outputChannel = Channel<ByteArray>(Channel.UNLIMITED)
    var terminated = false
    var closed = false
    private var exitCode: Int? = null

    fun emitOutput(text: String) {
        outputChannel.trySend(text.encodeToByteArray())
    }

    fun finishWithExitCode(code: Int) {
        exitCode = code
        outputChannel.close()
    }

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        val next =
            withTimeoutOrNull(timeoutMs.toLong()) {
                outputChannel.receiveCatching().getOrNull()
            }
        if (next == null) {
            return if (outputChannel.isClosedForReceive) -1 else 0
        }
        val n = minOf(next.size, buffer.size)
        next.copyInto(buffer, 0, 0, n)
        return n
    }

    override suspend fun writeInput(data: ByteArray): Boolean = true

    override fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int,
        ypixel: Int,
    ): Boolean = true

    override fun pollExitCode(): Int? = exitCode

    override fun readCurrentWorkingDirectory(): String = "/workspace"

    override suspend fun terminate(graceMs: Long): Int? {
        terminated = true
        if (exitCode == null) {
            exitCode = 0
        }
        outputChannel.close()
        return exitCode
    }

    override fun close() {
        closed = true
        outputChannel.close()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRegistryTest {
    private fun createResolver(fs: RegistryTestFs): WorkspaceResolver =
        WorkspaceResolver(
            config = ServerConfig(workspaceRoot = "/workspace", homeDir = "/home/ubuntu", personaDir = "/opt/persona"),
            fs = fs,
        )

    @Test
    fun reapIdleSessionsReapsDetachedIdleSessionsOnly() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val ptys = linkedMapOf<String, RegistryFakePty>()
            var nextPid = 100
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 0,
                    sessionIdleTimeoutMs = 60_000L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        val id = spec.cwd.substringAfterLast('/')
                        RegistryFakePty(nextPid++).also { ptys[id] = it }
                    },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val idleSession = registry.getOrCreate("idle-old")
            val attachedSession = registry.getOrCreate("attached-old")
            val busySession = registry.getOrCreate("busy-old")
            runCurrent()

            attachedSession.attachClient()
            ptys.getValue("busy-old").emitOutput("\u001B]2;⚙ working | busy-old\u0007")
            runCurrent()

            assertTrue(busySession.isAgentBusy())
            assertFalse(idleSession.isAgentBusy())

            now += 60_000L
            val reaped = registry.reapIdleSessions()

            assertEquals(listOf("idle-old"), reaped)
            assertNull(registry.get("idle-old"))
            assertNotNull(registry.get("attached-old"))
            assertNotNull(registry.get("busy-old"))
            assertTrue(ptys.getValue("idle-old").terminated)
            assertFalse(ptys.getValue("attached-old").terminated)
            assertFalse(ptys.getValue("busy-old").terminated)

            registry.shutdownAll()
        }

    @Test
    fun reapIdleSessionsRespectsRecentClientDetach() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val ptys = linkedMapOf<String, RegistryFakePty>()
            var nextPid = 200
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 0,
                    sessionIdleTimeoutMs = 60_000L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        val id = spec.cwd.substringAfterLast('/')
                        RegistryFakePty(nextPid++).also { ptys[id] = it }
                    },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val session = registry.getOrCreate("ws-a")
            val handle = session.attachClient()
            runCurrent()

            now += 120_000L
            session.detachClient(handle)

            assertEquals(emptyList(), registry.reapIdleSessions())
            assertNotNull(registry.get("ws-a"))

            now += 59_999L
            assertEquals(emptyList(), registry.reapIdleSessions())

            now += 1L
            assertEquals(listOf("ws-a"), registry.reapIdleSessions())
            assertNull(registry.get("ws-a"))
            assertTrue(ptys.getValue("ws-a").terminated)

            registry.shutdownAll()
        }

    @Test
    fun reapIdleSessionsDisabledWhenTimeoutIsZero() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 0,
                    sessionIdleTimeoutMs = 0L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { RegistryFakePty(300) },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            registry.getOrCreate("ws-keep")
            runCurrent()

            now += 86_400_000L
            assertEquals(emptyList(), registry.reapIdleSessions())
            assertEquals(1, registry.sessionCount())

            registry.shutdownAll()
        }

    @Test
    fun maxSessionsEvictsLeastRecentlyUsedDetachedSessionAndPrefersExited() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val ptys = linkedMapOf<String, RegistryFakePty>()
            val events = mutableListOf<String>()
            var nextPid = 400
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 2,
                    sessionIdleTimeoutMs = 0L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        val id = spec.cwd.substringAfterLast('/')
                        events.add("spawn:$id")
                        RegistryFakePty(nextPid++).also { ptys[id] = it }
                    },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            registry.getOrCreate("s1")
            runCurrent()
            now += 10_000L

            registry.getOrCreate("s2")
            runCurrent()
            now += 10_000L

            // Make s2 exited even though it is newer than s1; exited session should be evicted first.
            ptys.getValue("s2").finishWithExitCode(0)
            runCurrent()

            registry.getOrCreate("s3")
            runCurrent()

            assertEquals(2, registry.sessionCount())
            assertNotNull(registry.get("s1"))
            assertNull(registry.get("s2"))
            assertNotNull(registry.get("s3"))
            assertTrue(ptys.getValue("s2").closed)

            // Now both remaining sessions are running; opening s4 should evict older s1.
            now += 10_000L
            registry.getOrCreate("s4")
            runCurrent()

            assertEquals(2, registry.sessionCount())
            assertNull(registry.get("s1"))
            assertNotNull(registry.get("s3"))
            assertNotNull(registry.get("s4"))
            assertTrue(ptys.getValue("s1").terminated)

            registry.shutdownAll()
        }

    @Test
    fun maxSessionsNeverEvictsAttachedOrBusySessions() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val ptys = linkedMapOf<String, RegistryFakePty>()
            var nextPid = 500
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 1,
                    sessionIdleTimeoutMs = 0L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        val id = spec.cwd.substringAfterLast('/')
                        RegistryFakePty(nextPid++).also { ptys[id] = it }
                    },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val s1 = registry.getOrCreate("s1")
            runCurrent()
            val handle = s1.attachClient()

            now += 5_000L
            val s2 = registry.getOrCreate("s2")
            runCurrent()
            val s2Handle = s2.attachClient()
            assertEquals(2, registry.sessionCount())

            // Detach s1 but mark it busy; neither s1 (busy) nor s2 (attached) may be evicted.
            s1.detachClient(handle)
            ptys.getValue("s1").emitOutput("\u001B]2;⚙ thinking | s1\u0007")
            runCurrent()
            assertTrue(s1.isAgentBusy())
            assertEquals(emptyList(), registry.evictExcessSessionsIfNeeded())
            assertEquals(2, registry.sessionCount())

            // Once s1 becomes idle (while s2 remains attached), eviction trims registry down to maxSessions.
            ptys.getValue("s1").emitOutput("\u001B]2;✓ idle | s1\u0007")
            runCurrent()
            assertFalse(s1.isAgentBusy())
            assertEquals(listOf("s1"), registry.evictExcessSessionsIfNeeded())
            assertEquals(1, registry.sessionCount())
            assertNull(registry.get("s1"))
            assertNotNull(registry.get("s2"))
            s2.detachClient(s2Handle)

            registry.shutdownAll()
        }

    @Test
    fun reopeningReapedWorkspaceCreatesFreshSessionWithContinue() =
        runTest {
            val fs = RegistryTestFs()
            var now = 1_000L
            val specs = mutableListOf<PtySpawnSpec>()
            var nextPid = 600
            val config =
                ServerConfig(
                    workspaceRoot = "/workspace",
                    homeDir = "/home/ubuntu",
                    personaDir = "/opt/persona",
                    maxSessions = 0,
                    sessionIdleTimeoutMs = 30_000L,
                )
            val registry =
                SessionRegistry(
                    config = config,
                    resolver = createResolver(fs),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        specs.add(spec)
                        RegistryFakePty(nextPid++)
                    },
                    nowMs = { now },
                    dirExists = { fs.isDirectory(it) },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            registry.getOrCreate("demo")
            runCurrent()
            assertEquals(1, specs.size)
            assertTrue("--continue" in specs[0].args)

            now += 30_000L
            assertEquals(listOf("demo"), registry.reapIdleSessions())
            assertEquals(0, registry.sessionCount())

            registry.getOrCreate("demo")
            runCurrent()
            assertEquals(2, specs.size)
            assertTrue("--continue" in specs[1].args)

            registry.shutdownAll()
        }
}
