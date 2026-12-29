package com.johnan.orbit.server

import com.johnan.orbit.server.http.OrbitHttpServer
import com.johnan.orbit.server.session.SessionRegistry
import com.johnan.orbit.server.workspace.WorkspaceResolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

fun main() {
    val config = ServerConfig.fromEnv()
    val resolver = WorkspaceResolver(config, onLog = ::println)
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val registry = SessionRegistry(config, resolver, scope, onLog = ::println)
    val server = OrbitHttpServer(config, resolver, registry)
    val shutdownSignal = CompletableDeferred<Unit>()

    Runtime.getRuntime().addShutdownHook(
        Thread {
            runBlocking {
                server.stop()
                scope.cancel()
                shutdownSignal.complete(Unit)
            }
        },
    )

    runBlocking {
        server.start(wait = false)
        registry.startReaper()
        println(
            "Orbit server listening on ${config.host}:${config.port} " +
                "(compatApiPort=${config.compatApiPort})",
        )
        println(
            "Orbit GitHub auth config: org=${config.ghOrgName ?: "<unset>"}, " +
                "orgToken=${if (config.ghTokenOrg != null) "configured" else "unset"}, " +
                "personalToken=${if (config.ghTokenPersonal != null) "configured" else "unset"}",
        )
        shutdownSignal.await()
    }
}
