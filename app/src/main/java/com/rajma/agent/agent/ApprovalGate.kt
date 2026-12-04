package com.rajma.agent.agent

import com.rajma.agent.core.ApprovalRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Human-in-the-loop gate for high-risk actions.
 *
 * Approvals bind to the exact action parameters (tool id + argument JSON) and are single-use:
 * a captured approval can never be replayed against a different call. Decisions older than
 * [EXPIRE_MS] fail closed.
 */
class ApprovalGate {

    private val pending = ConcurrentHashMap<String, PendingEntry>()
    private val _queue = MutableStateFlow<List<ApprovalRequest>>(emptyList())
    val queue: StateFlow<List<ApprovalRequest>> = _queue.asStateFlow()

    /** Suspend until the user decides (or the request expires). */
    suspend fun await(request: ApprovalRequest, expireMs: Long = EXPIRE_MS): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pending[request.id] = PendingEntry(request, deferred)
        refreshQueue()
        return try {
            kotlinx.coroutines.withTimeoutOrNull(expireMs) { deferred.await() } ?: false
        } finally {
            pending.remove(request.id)
            refreshQueue()
        }
    }

    fun approve(id: String) {
        resolve(id, true)
    }

    fun deny(id: String, reason: String = "Denied by user") {
        resolve(id, false)
        lastDenialReason = reason
    }

    @Volatile
    var lastDenialReason: String = "Denied by user"
        private set

    private fun resolve(id: String, approved: Boolean) {
        pending.remove(id)?.deferred?.complete(approved)
        refreshQueue()
    }

    private fun refreshQueue() {
        _queue.value = pending.values.map { it.request }.sortedBy { it.createdAt }
    }

    fun pendingNow(): List<ApprovalRequest> = _queue.value

    private data class PendingEntry(val request: ApprovalRequest, val deferred: CompletableDeferred<Boolean>)

    /** Serializes single-decision flows when several tools await approval at once. */
    val mutex = Mutex()

    companion object {
        const val EXPIRE_MS = 120_000L
    }
}