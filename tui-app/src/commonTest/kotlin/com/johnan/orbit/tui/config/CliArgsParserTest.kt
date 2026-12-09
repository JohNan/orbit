package com.johnan.orbit.tui.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CliArgsParserTest {
    @Test
    fun testCliArgsParserFlags() {
        val args =
            arrayOf(
                "-u",
                "http://remote:7681",
                "--user",
                "bob",
                "--pass",
                "secret",
                "-w",
                "my-workspace",
                "-t",
                "dracula",
            )
        val options = CliArgsParser.parse(args) { null }

        assertEquals("http://remote:7681", options.serverUrl)
        assertEquals("bob", options.httpBasicUser)
        assertEquals("secret", options.httpBasicPass)
        assertEquals("my-workspace", options.workspace)
        assertEquals("dracula", options.theme)
        assertFalse(options.showHelp)
    }

    @Test
    fun testCliArgsParserEqualsSyntax() {
        val args =
            arrayOf(
                "--url=ws://localhost:7681",
                "--user=alice",
                "--password=pass123",
                "--workspace=main",
                "--theme=nord",
            )
        val options = CliArgsParser.parse(args) { null }

        assertEquals("ws://localhost:7681", options.serverUrl)
        assertEquals("alice", options.httpBasicUser)
        assertEquals("pass123", options.httpBasicPass)
        assertEquals("main", options.workspace)
        assertEquals("nord", options.theme)
        assertFalse(options.showHelp)
    }

    @Test
    fun testCliArgsParserEnvFallback() {
        val envMap =
            mapOf(
                "ORBIT_WS_URL" to "ws://orbit.local:9000",
                "ORBIT_USER" to "envUser",
                "ORBIT_PASSWORD" to "envPass",
                "ORBIT_THEME" to "one-dark",
            )
        val options = CliArgsParser.parse(emptyArray()) { envMap[it] }

        assertEquals("ws://orbit.local:9000", options.serverUrl)
        assertEquals("envUser", options.httpBasicUser)
        assertEquals("envPass", options.httpBasicPass)
        assertEquals("one-dark", options.theme)
        assertFalse(options.showHelp)
    }

    @Test
    fun testCliArgsParserFlagsOverrideEnv() {
        val envMap =
            mapOf(
                "ORBIT_WS_URL" to "ws://env:9000",
                "ORBIT_USER" to "envUser",
            )
        val args = arrayOf("--url", "ws://cli:7681", "--user", "cliUser")
        val options = CliArgsParser.parse(args) { envMap[it] }

        assertEquals("ws://cli:7681", options.serverUrl)
        assertEquals("cliUser", options.httpBasicUser)
    }

    @Test
    fun testCliArgsParserHelp() {
        val optionsH = CliArgsParser.parse(arrayOf("-h"))
        assertTrue(optionsH.showHelp)

        val optionsHelp = CliArgsParser.parse(arrayOf("--help"))
        assertTrue(optionsHelp.showHelp)

        val help = CliArgsParser.helpText()
        assertTrue(help.contains("Usage:"))
        assertTrue(help.contains("--url"))
        assertTrue(help.contains("ORBIT_WS_URL"))
    }

    @Test
    fun testThemeOption() {
        assertEquals(ThemeOption.ORBIT_DARK, ThemeOption.fromId("orbit-dark"))
        assertEquals(ThemeOption.DRACULA, ThemeOption.fromId("DrAcUlA"))
        assertEquals(ThemeOption.ORBIT_DARK, ThemeOption.fromId("unknown"))

        val palette = ThemeOption.ORBIT_DARK.toTerminalPalette()
        assertEquals("orbit-dark", palette.id)
        assertEquals(0x090D16, palette.background)
        assertEquals(0xEC4899, palette.cursor)
    }

    @Test
    fun testTuiSettingsRepositoryLoadDefaults() {
        val repo =
            TuiSettingsRepository(
                configPath = "/dummy/config.json",
                fileReader = { null },
                fileWriter = { _, _ -> },
            )
        val settings = repo.load()
        assertEquals("ws://localhost:7681", settings.serverUrl)
        assertEquals("orbit-dark", settings.theme)
        assertEquals(listOf("default"), settings.openWorkspaces)
        assertEquals("default", settings.activeWorkspace)
    }

    @Test
    fun testTuiSettingsRepositorySaveAndLoad() {
        var writtenContent: String? = null
        val repo =
            TuiSettingsRepository(
                configPath = "/dummy/config.json",
                fileReader = { writtenContent },
                fileWriter = { _, content -> writtenContent = content },
            )

        val custom =
            TuiSettings(
                serverUrl = "wss://orbit.acme.com",
                httpBasicUser = "user1",
                httpBasicPass = "secret1",
                theme = "dracula",
                openWorkspaces = listOf("repo-a", "repo-b"),
                activeWorkspace = "repo-b",
            )
        repo.save(custom)

        val loaded = repo.load()
        assertEquals(custom, loaded)
    }

    @Test
    fun testApplyCliOverrides() {
        val repo = TuiSettingsRepository()
        val base =
            TuiSettings(
                serverUrl = "ws://localhost:7681",
                openWorkspaces = listOf("default", "dev"),
                activeWorkspace = "default",
            )

        val cli =
            CliOptions(
                serverUrl = "wss://remote:8443",
                workspace = "feature-x",
                theme = "nord",
            )

        val updated = repo.applyCliOverrides(base, cli)
        assertEquals("wss://remote:8443", updated.serverUrl)
        assertEquals("feature-x", updated.activeWorkspace)
        assertEquals(listOf("default", "dev", "feature-x"), updated.openWorkspaces)
        assertEquals("nord", updated.theme)

        // When workspace is already present in openWorkspaces:
        val cliExisting = CliOptions(workspace = "dev")
        val updatedExisting = repo.applyCliOverrides(base, cliExisting)
        assertEquals("dev", updatedExisting.activeWorkspace)
        assertEquals(listOf("default", "dev"), updatedExisting.openWorkspaces)
    }

    @Test
    fun testCliPasswordPresenceForTransientTracking() {
        val fromCli = CliArgsParser.parse(arrayOf("--password", "cli-secret")) { null }
        assertEquals("cli-secret", fromCli.httpBasicPass)

        val fromEnv = CliArgsParser.parse(emptyArray()) { if (it == "ORBIT_PASSWORD") "env-secret" else null }
        assertEquals("env-secret", fromEnv.httpBasicPass)

        val none = CliArgsParser.parse(arrayOf("--url", "ws://localhost:7681")) { null }
        assertEquals(null, none.httpBasicPass)
    }
}
