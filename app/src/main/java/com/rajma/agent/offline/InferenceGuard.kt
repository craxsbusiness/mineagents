package com.rajma.agent.offline

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thermal + thread guidance for on-device inference.
 *
 * Two spec'd mitigation techniques live here:
 *  1. **Big-core thread capping.** Decoding on efficiency cores drags throughput down and makes
 *     heat worse. [recommendedThreadCount] counts only prime/performance cores.
 *  2. **Thermal back-pressure.** [currentStatus] surfaces the OS thermal state so the engine can
 *     fall back to a smaller backend or pause long generations instead of being throttled to a
 *     crawl mid-stream.
 */
class InferenceGuard(private val context: Context) {

    /** Cached big-core count (AOSP's cpufreq sysfs; -1 = unavailable). */
    @Volatile private var cachedThreads: Int = -1

    suspend fun recommendedThreadCount(): Int = withContext(Dispatchers.IO) {
        if (cachedThreads > 0) return@withContext cachedThreads
        val frequencies = readCoreFrequencies()
        cachedThreads = if (frequencies.size < 2) {
            Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        } else {
            val max = frequencies.max()
            frequencies.count { it >= max * 0.7f }.coerceAtLeast(1)
        }
        cachedThreads
    }

    private fun readCoreFrequencies(): List<Long> {
        val cpuDir = File("/sys/devices/system/cpu/")
        if (!cpuDir.isDirectory) return emptyList()
        return cpuDir.listFiles()
            ?.filter { it.name.matches(Regex("cpu\\d+")) }
            ?.mapNotNull { cpu ->
                val freqFile = File(cpu, "cpufreq/cpuinfo_max_freq")
                if (freqFile.canRead()) freqFile.readText().trim().toLongOrNull() else null
            }
            .orEmpty()
    }

    /** Android thermal status (PowerManager THERMAL_STATUS_*). 0 = not throttling. */
    fun currentStatus(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return try {
            val pm = context.getSystemService(PowerManager::class.java) ?: return 0
            pm.currentThermalStatus
        } catch (_: Throwable) {
            0
        }
    }

    val isThrottling: Boolean get() = currentStatus() >= 3 // THERMAL_STATUS_SEVERE

    /**
     * PerformanceHintManager (API 33+): asks the OS to keep clocks high for the length of an
     * inference burst. Returns a live [android.os.PerformanceHintManager.Session] or null.
     */
    fun beginHint(durationNs: Long): Any? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            val phm = context.getSystemService("performance_hint")
            if (phm is android.os.PerformanceHintManager) {
                val tids = intArrayOf(android.os.Process.myTid())
                phm.createHintSession(tids, durationNs)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun reportHint(session: Any?, actualDurationNs: Long) {
        if (session !is android.os.PerformanceHintManager.Session) return
        runCatching { session.reportActualWorkDuration(actualDurationNs) }
    }

    fun endHint(session: Any?) {
        if (session !is android.os.PerformanceHintManager.Session) return
        runCatching { session.close() }
    }
}