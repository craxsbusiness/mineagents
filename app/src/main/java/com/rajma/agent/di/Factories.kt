package com.rajma.agent.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.rajma.agent.ui.chat.ChatViewModel
import com.rajma.agent.ui.settings.SettingsViewModel
import com.rajma.agent.terminal.TerminalViewModel
import com.rajma.agent.terminal.WorkspaceMiniShell

/** Minimal factory wiring: constructor-injected graphs, no annotation processing. */
object Factories {

    private inline fun <reified T : ViewModel> factory(crossinline create: () -> T): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = create() as VM
        }

    fun chat(graph: AppGraph): ViewModelProvider.Factory = factory { ChatViewModel(graph) }

    fun settings(graph: AppGraph): ViewModelProvider.Factory = factory { SettingsViewModel(graph) }

    fun terminal(graph: AppGraph): ViewModelProvider.Factory {
        val shell = WorkspaceMiniShell(graph.paths, graph.basePolicy, graph.git)
        return factory { TerminalViewModel(shell, graph.proot) }
    }
}