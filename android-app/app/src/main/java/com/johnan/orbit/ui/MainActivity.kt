package com.johnan.orbit.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.johnan.orbit.notification.SessionNotificationManager
import com.johnan.orbit.ui.theme.AgyTheme
import org.koin.androidx.viewmodel.ext.android.viewModel

/**
 * Main Activity for the Antigravity Android UI.
 */
class MainActivity : ComponentActivity() {
    private val agyViewModel: AgyViewModel by viewModel()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleIntent(intent)

        setContent {
            AgyTheme {
                AgyApp(viewModel = agyViewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val targetWorkspaceId = intent?.getStringExtra(SessionNotificationManager.EXTRA_WORKSPACE_ID)
        if (!targetWorkspaceId.isNullOrBlank()) {
            agyViewModel.selectWorkspace(targetWorkspaceId)
        }
    }
}
