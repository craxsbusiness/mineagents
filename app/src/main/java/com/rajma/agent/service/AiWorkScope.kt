package com.rajma.agent.service

import android.content.Context
import com.rajma.agent.core.AppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The foreground-service-backed execution scope.
 *
 * All AI work (cloud streaming, on-device inference, file processing) runs in this scope.
 * [AgentForegroundService] binds a real foreground service to it for as long as a run is
 * active so Android never kills long generations while the app is backgrounded. Android 14+
 * requires the FGS type to match usage; agent work is a data-sync workload.
 */
object AiWorkScope {
    @Volatile private var scopeInternal: CoroutineScope? = null
    @Volatile private var dispatchersInternal: AppDispatchers? = null

    val scope: CoroutineScope
        get() = scopeInternal ?: error("AiWorkScope.install() was not called")

    val dispatchers: AppDispatchers
        get() = dispatchersInternal ?: AppDispatchers()

    fun install(dispatchers: AppDispatchers = AppDispatchers()) {
        if (scopeInternal == null) {
            synchronized(this) {
                if (scopeInternal == null) {
                    dispatchersInternal = dispatchers
                    scopeInternal = CoroutineScope(SupervisorJob() + dispatchers.io)
                }
            }
        }
    }

    /** Request the foreground service; no-op when the service is already running. */
    fun ensureForeground(context: Context, title: String) {
        AgentForegroundService.start(context, title)
    }

    fun releaseForeground(context: Context) {
        AgentForegroundService.stop(context)
    }

    /** Test seam: teardown between unit tests. */
    fun resetForTests() {
        synchronized(this) {
            scopeInternal?.cancel()
            scopeInternal = null
            dispatchersInternal = null
        }
    }
}