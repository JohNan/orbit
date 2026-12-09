package com.johnan.orbit.tui

import com.johnan.orbit.tui.clipboard.buildOsc52Sequence
import com.johnan.orbit.tui.clipboard.writeSystemClipboard
import com.johnan.orbit.tui.config.CliArgsParser
import com.johnan.orbit.tui.config.TuiSettingsRepository
import com.johnan.orbit.tui.state.OrbitTuiController
import com.johnan.orbit.tui.ui.OrbitTuiScreen
import com.johnan.terminal.tui.TuiAnsiRenderer
import com.johnan.terminal.tui.TuiInputParser
import com.johnan.terminal.tui.TuiSurface
import com.johnan.terminal.tui.createPlatformTerminalIo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

/**
 * Entry point for the Orbit Terminal User Interface (TUI).
 */
fun main(args: Array<String>) {
    val cli = CliArgsParser.parse(args)
    if (cli.showHelp) {
        println(CliArgsParser.helpText())
        return
    }

    val settingsRepo = TuiSettingsRepository()
    val baseSettings = settingsRepo.load()
    val settings = settingsRepo.applyCliOverrides(baseSettings, cli)
    val hasTransientPassword = cli.httpBasicPass != null

    val terminalIo = createPlatformTerminalIo()
    val inputParser = TuiInputParser()
    val ansiRenderer = TuiAnsiRenderer()
    val appScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    runBlocking {
        val pendingOsc52 = Channel<String>(Channel.UNLIMITED)
        val controller =
            OrbitTuiController(
                settingsRepository = settingsRepo,
                initialSettings = settings,
                coroutineScope = appScope,
                onCopyToClipboard = { text ->
                    pendingOsc52.trySend(buildOsc52Sequence(text))
                    appScope.launch(Dispatchers.IO) {
                        writeSystemClipboard(text)
                    }
                },
                hasTransientPassword = hasTransientPassword,
                persistedHttpBasicPass = baseSettings.httpBasicPass,
            )

        terminalIo.enterRawTuiMode()
        try {
            var currentSize = terminalIo.getTerminalSize()
            var surface = TuiSurface(rows = currentSize.rows, cols = currentSize.cols)
            controller.onTerminalResize(currentSize.cols, currentSize.rows)

            val inputBuffer = ByteArray(1024)
            var lastState = controller.state.value
            var lastCursorShape = lastState.activeTab?.terminalState?.cursorShape

            // Force initial differential draw
            OrbitTuiScreen.render(lastState, surface)
            val initialOutput = ansiRenderer.render(surface, forceFullRedraw = true)
            val initialCursorAnsi = lastCursorShape?.let { OrbitTuiScreen.cursorShapeAnsi(it) } ?: ""
            val fullInitialOutput = initialOutput + initialCursorAnsi
            if (fullInitialOutput.isNotEmpty()) {
                terminalIo.writeStdout(fullInitialOutput)
            }

            while (!controller.state.value.shouldQuit) {
                // Poll window resize
                val newSize = terminalIo.getTerminalSize()
                val sizeChanged = newSize.cols != currentSize.cols || newSize.rows != currentSize.rows
                if (sizeChanged && newSize.cols >= 10 && newSize.rows >= 5) {
                    currentSize = newSize
                    surface = TuiSurface(rows = currentSize.rows, cols = currentSize.cols)
                    ansiRenderer.reset()
                    controller.onTerminalResize(currentSize.cols, currentSize.rows)
                }

                // Poll input bytes non-blocking (~16ms timeout)
                val bytesRead = terminalIo.readInput(inputBuffer, timeoutMs = 16)
                if (bytesRead > 0) {
                    val events = inputParser.parse(inputBuffer, bytesRead)
                    for (event in events) {
                        controller.handleEvent(event, inputParser)
                    }
                }

                // Re-render if state, size, or input changed
                val currentState = controller.state.value
                if (currentState !== lastState || sizeChanged || bytesRead > 0) {
                    lastState = currentState
                    OrbitTuiScreen.render(currentState, surface)
                    val output = ansiRenderer.render(surface, forceFullRedraw = sizeChanged)
                    val currentCursorShape = currentState.activeTab?.terminalState?.cursorShape
                    val cursorOutput =
                        if (currentCursorShape != null && currentCursorShape != lastCursorShape) {
                            lastCursorShape = currentCursorShape
                            OrbitTuiScreen.cursorShapeAnsi(currentCursorShape)
                        } else {
                            ""
                        }
                    val fullOutput = output + cursorOutput
                    if (fullOutput.isNotEmpty()) {
                        terminalIo.writeStdout(fullOutput)
                    }
                }

                // Drain any pending OSC 52 clipboard sequences to the host terminal
                while (true) {
                    val seq = pendingOsc52.tryReceive().getOrNull() ?: break
                    terminalIo.writeStdout(seq)
                }

                yield()
            }
        } finally {
            appScope.cancel()
            terminalIo.writeStdout("\u001b[0 q")
            terminalIo.exitRawTuiMode()
        }
    }
}
