package com.rajma.agent.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rajma.agent.di.AppGraph
import com.rajma.agent.di.Factories
import com.rajma.agent.ui.chat.ChatScreen
import com.rajma.agent.ui.chat.ChatViewModel
import com.rajma.agent.ui.settings.SettingsScreen
import com.rajma.agent.ui.settings.SettingsViewModel
import com.rajma.agent.ui.sessions.SessionsSheet
import com.rajma.agent.ui.theme.RajmaTheme
import com.rajma.agent.ui.terminal.TerminalScreen
import com.rajma.agent.ui.terminal.TerminalViewModel
import kotlinx.coroutines.launch

@Composable
fun RajmaApp() {
    val graph = AppGraph.from(LocalContext.current)
    val context = LocalContext.current
    RajmaTheme {
        val nav = rememberNavController()
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val chatViewModel: ChatViewModel = viewModel(factory = Factories.chat(graph))
        val settingsViewModel: SettingsViewModel = viewModel(factory = Factories.settings(graph))
        val terminalViewModel: TerminalViewModel = viewModel(factory = Factories.terminal(graph))
        val chatState by chatViewModel.state.collectAsState()
        val sessions by graph.sessions.sessions.collectAsState()

        // SAF pickers: attachments are copied into the session workspace; exports go anywhere.
        val attachLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> uri?.let(chatViewModel::attach) }
        val exportLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")
        ) { uri ->
            chatViewModel.exportZip { zipFile ->
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        zipFile.inputStream().use { it.copyTo(out) }
                    }
                }
            }
        }

        ModalNavigationDrawer(
            drawerState = drawer,
            drawerContent = {
                ModalDrawerSheet {
                    SessionsSheet(
                        sessions = sessions,
                        activeId = chatState.session?.id,
                        onNewSession = {
                            chatViewModel.newSession()
                            scope.launch { drawer.close() }
                        },
                        onSelect = { id ->
                            chatViewModel.selectSession(id)
                            scope.launch { drawer.close() }
                        },
                        onDelete = chatViewModel::deleteSession,
                        onOpenTerminal = {
                            scope.launch { drawer.close() }
                            nav.navigate("terminal")
                        },
                        onOpenSettings = {
                            scope.launch { drawer.close() }
                            nav.navigate("settings")
                        },
                        onExport = {
                            exportLauncher.launch("rajma-session.zip")
                        },
                    )
                }
            },
        ) {
            NavHost(navController = nav, startDestination = "chat") {
                composable("chat") {
                    ChatScreen(
                        state = chatState,
                        onMenu = { scope.launch { drawer.open() } },
                        onDraftChange = chatViewModel::updateDraft,
                        onSend = chatViewModel::send,
                        onStop = chatViewModel::stop,
                        onAttach = { attachLauncher.launch(arrayOf("*/*")) },
                        onRemoveAttachment = chatViewModel::removeAttachment,
                        onApprove = chatViewModel::approve,
                        onDeny = chatViewModel::deny,
                        onSelectModel = { model ->
                            chatViewModel.selectModelAndCloud(model)
                        },
                        onExport = { exportLauncher.launch("rajma-session.zip") },
                        onToggleOffline = { chatViewModel.toggleOffline() },
                        onDismissError = chatViewModel::dismissError,
                    )
                }
                composable("settings") {
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        sessionId = chatState.session?.id,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable("terminal") {
                    TerminalScreen(
                        viewModel = terminalViewModel,
                        sessionId = chatState.session?.id,
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }

        // Refresh the session list when the active session changes.
        LaunchedEffect(chatState.session?.id) {
            chatState.session?.let { graph.sessions.refresh() }
        }
    }
}
