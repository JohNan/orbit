package com.johnan.orbit.server

import com.johnan.orbit.server.cinterop.pty.orbit_install_shutdown_signals
import com.johnan.orbit.server.cinterop.pty.orbit_shutdown_requested
import com.johnan.orbit.server.http.OrbitHttpServer
import com.johnan.orbit.server.session.SessionRegistry
import com.johnan.orbit.server.workspace.WorkspaceResolver
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import platform.posix.fflush
import kotlin.concurrent.Volatile
import kotlin.system.exitProcess

private object ShutdownState {
    @Volatile
    var stopping: Boolean = false
}

@OptIn(ExperimentalForeignApi::class)
fun main() {
    orbit_install_shutdown_signals()

    val config = ServerConfig.fromEnv()
    val resolver =
        WorkspaceResolver(
            config = config,
            onLog = { line ->
                println(line)
                fflush(null)
            },
        )
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val registry =
        SessionRegistry(
            config = config,
            resolver = resolver,
            scope = scope,
            onLog = { line ->
                println(line)
                fflush(null)
            },
        )
    val server =
        OrbitHttpServer(
            config = config,
            resolver = resolver,
            registry = registry,
            onStarted = { orbit_install_shutdown_signals() },
            onStopping = { ShutdownState.stopping = true },
        )

    runBlocking {
        server.start(wait = false)
        registry.startReaper()
        orbit_install_shutdown_signals()
        println(
            "Orbit server listening on ${config.host}:${config.port} " +
                "(compatApiPort=${config.compatApiPort})",
        )
        println(
            "Orbit GitHub auth config: org=${config.ghOrgName ?: "<unset>"}, " +
                "orgToken=${if (config.ghTokenOrg != null) "configured" else "unset"}, " +
                "personalToken=${if (config.ghTokenPersonal != null) "configured" else "unset"}",
        )
        fflush(null)
        while (orbit_shutdown_requested() == 0 && !ShutdownState.stopping) {
            delay(100)
        }
        println("Shutdown signal received, stopping Orbit server...")
        fflush(null)
        server.stop()
        scope.cancel()
        fflush(null)
    }
    exitProcess(0)
}
