package com.rajma.agent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.rajma.agent.data.AppPaths
import com.rajma.agent.git.JGitEngine
import com.rajma.agent.security.AuditLog
import com.rajma.agent.security.CommandPolicy
import com.rajma.agent.service.AiWorkScope

/**
 * Process-level wiring. Everything long-lived (agent runs, inference) lives inside
 * [AiWorkScope], which is foregrounded by [com.rajma.agent.service.AgentForegroundService].
 */
class RajmaApplication : Application() {

    lateinit var paths: AppPaths
        private set
    lateinit var policy: CommandPolicy
        private set
    lateinit var audit: AuditLog
        private set
    lateinit var git: JGitEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        paths = AppPaths(this)
        policy = CommandPolicy.default()
        audit = AuditLog(paths)
        git = JGitEngine()
        AiWorkScope.install()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_AGENT,
                    getString(R.string.channel_agent),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = getString(R.string.channel_agent_desc) }
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_DOWNLOADS,
                    getString(R.string.channel_downloads),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = getString(R.string.channel_downloads_desc) }
            )
        }
    }

    companion object {
        const val CHANNEL_AGENT = "agent"
        const val CHANNEL_DOWNLOADS = "downloads"

        @Volatile
        lateinit var instance: RajmaApplication
            private set
    }
}