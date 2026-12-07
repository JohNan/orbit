package com.johnan.orbit.tui.config

/**
 * Command-line options passed to the Orbit TUI application.
 */
data class CliOptions(
    val serverUrl: String? = null,
    val httpBasicUser: String? = null,
    val httpBasicPass: String? = null,
    val workspace: String? = null,
    val theme: String? = null,
    val showHelp: Boolean = false,
)

/**
 * Parser for command-line arguments and environment variable fallbacks.
 */
object CliArgsParser {
    fun parse(
        args: Array<String>,
        envProvider: (String) -> String? = ::getPlatformEnv,
    ): CliOptions {
        var serverUrl: String? = null
        var httpBasicUser: String? = null
        var httpBasicPass: String? = null
        var workspace: String? = null
        var theme: String? = null
        var showHelp = false

        var i = 0
        while (i < args.size) {
            val arg = args[i]
            when {
                arg == "-h" || arg == "--help" -> {
                    showHelp = true
                }
                arg == "-u" || arg == "--url" -> {
                    if (i + 1 < args.size) {
                        serverUrl = args[++i]
                    }
                }
                arg.startsWith("--url=") -> {
                    serverUrl = arg.substringAfter("--url=")
                }
                arg == "--user" -> {
                    if (i + 1 < args.size) {
                        httpBasicUser = args[++i]
                    }
                }
                arg.startsWith("--user=") -> {
                    httpBasicUser = arg.substringAfter("--user=")
                }
                arg == "--password" || arg == "--pass" -> {
                    if (i + 1 < args.size) {
                        httpBasicPass = args[++i]
                    }
                }
                arg.startsWith("--password=") -> {
                    httpBasicPass = arg.substringAfter("--password=")
                }
                arg.startsWith("--pass=") -> {
                    httpBasicPass = arg.substringAfter("--pass=")
                }
                arg == "-w" || arg == "--workspace" -> {
                    if (i + 1 < args.size) {
                        workspace = args[++i]
                    }
                }
                arg.startsWith("--workspace=") -> {
                    workspace = arg.substringAfter("--workspace=")
                }
                arg == "-t" || arg == "--theme" -> {
                    if (i + 1 < args.size) {
                        theme = args[++i]
                    }
                }
                arg.startsWith("--theme=") -> {
                    theme = arg.substringAfter("--theme=")
                }
            }
            i++
        }

        val resolvedServerUrl = serverUrl ?: envProvider("ORBIT_WS_URL")
        val resolvedUser = httpBasicUser ?: envProvider("ORBIT_USER")
        val resolvedPass = httpBasicPass ?: envProvider("ORBIT_PASSWORD")
        val resolvedTheme = theme ?: envProvider("ORBIT_THEME")

        return CliOptions(
            serverUrl = resolvedServerUrl,
            httpBasicUser = resolvedUser,
            httpBasicPass = resolvedPass,
            workspace = workspace,
            theme = resolvedTheme,
            showHelp = showHelp,
        )
    }

    fun helpText(): String =
        """
        Orbit Terminal TUI

        Usage:
          orbit-tui [options]

        Options:
          -u, --url <url>               WebSocket server URL (e.g. ws://localhost:7681)
              --user <user>             HTTP Basic Auth username
              --pass, --password <pass> HTTP Basic Auth password
          -w, --workspace <id>          Initial workspace ID to open
          -t, --theme <theme>           Color theme (orbit-dark, github-dark, dracula, nord, one-dark)
          -h, --help                    Show this help message and exit

        Environment Variables:
          ORBIT_WS_URL                  Default server URL
          ORBIT_USER                    Default HTTP Basic Auth username
          ORBIT_PASSWORD                Default HTTP Basic Auth password
          ORBIT_THEME                   Default color theme
        """.trimIndent()
}
