package com.rajma.agent.cloud

import kotlinx.coroutines.flow.Flow

/**
 * A streaming chat backend. Implemented by [FailoverRouter] (cloud, multi-provider) and by
 * `com.rajma.agent.offline.OfflineRouter` (on-device LiteRT-LM). The agent loop depends only on
 * this interface, so swapping cloud ⇄ offline is a routing decision, not a rewrite.
 */
interface ChatEngine {
    fun chat(request: ChatRequest, plan: RoutePlan): Flow<ChatChunk>
}