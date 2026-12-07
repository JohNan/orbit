package com.johnan.orbit.hud

object HudRunner {
    private const val USAGE =
        "Usage: orbit-hud [statusline|title|--help]\n" +
            "Reads Antigravity CLI status JSON from stdin and writes formatted output to stdout."

    fun run(
        args: Array<String>,
        stdinProvider: () -> String = { PlatformIo.readAllStdin() },
        stdoutConsumer: (String) -> Unit = { PlatformIo.writeStdout(it) },
        env: HudEnvironment = PlatformIo,
    ) {
        runCatching {
            when (args.firstOrNull()) {
                "--help", "-h", "help" -> {
                    stdoutConsumer("$USAGE\n")
                }

                null, "statusline" -> {
                    val raw = stdinProvider()
                    val obj = PayloadParser.parseElement(raw) ?: return@runCatching
                    DebugCapture.maybeCapture(obj, env)
                    val payload = PayloadParser.decode(obj) ?: return@runCatching
                    val options =
                        StatusLineOptions(
                            classicMode = env.getEnv("AGY_CLASSIC_MODE") == "1",
                            nowEpochSeconds =
                                env.getEnv("AGY_STATUSLINE_NOW")?.toLongOrNull()
                                    ?: env.currentEpochSeconds(),
                        )
                    stdoutConsumer("${StatusLineRenderer.render(payload, options)}\n")
                }

                "title" -> {
                    val raw = stdinProvider()
                    val obj = PayloadParser.parseElement(raw) ?: return@runCatching
                    val payload = PayloadParser.decode(obj) ?: return@runCatching
                    stdoutConsumer("${TitleRenderer.render(payload)}\n")
                }

                else -> {
                    Unit
                }
            }
        }
    }
}
