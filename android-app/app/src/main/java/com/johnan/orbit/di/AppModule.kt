package com.johnan.orbit.di

import com.johnan.orbit.network.AndroidNetworkMonitor
import com.johnan.orbit.network.NetworkMonitor
import com.johnan.orbit.network.WorkspaceClient
import com.johnan.orbit.notification.AndroidBackgroundMonitorController
import com.johnan.orbit.notification.BackgroundMonitorController
import com.johnan.orbit.notification.SessionNotificationManager
import com.johnan.orbit.state.SettingsRepository
import com.johnan.orbit.state.TerminalViewModel
import com.johnan.orbit.ui.AgyViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val appModule =
    module {
        single { SettingsRepository(androidContext()) }
        single { WorkspaceClient.createDefaultHttpClient() }
        single { SessionNotificationManager(androidContext()) }
        single<NetworkMonitor> { AndroidNetworkMonitor(androidContext()) }
        single<BackgroundMonitorController> { AndroidBackgroundMonitorController(androidContext()) }

        single {
            TerminalViewModel(
                get(),
                get(),
                getOrNull(),
                networkMonitor = get(),
                backgroundMonitorController = get(),
            )
        }
        viewModel { AgyViewModel(get(), get()) }
    }
