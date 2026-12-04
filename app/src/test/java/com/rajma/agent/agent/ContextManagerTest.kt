package com.rajma.agent.agent

import com.rajma.agent.core.ChatMessage
import com.rajma.agent.core.RollingSummary
import com.rajma.agent.core.Role
import com.rajma.agent.core.ToolInvocation
import com.rajma.agent.core.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextManagerTest {

    private val cm = ContextManager()

    @Test
    fun `budget is respected and newer messages are kept verbatim`() {
        val messages = mutableListOf<ChatMessage>()
        for (i in 1..20) {
            messages += ChatMessage(
                id = "m$i",
                role = if (i % 2 == 0) Role.USER else Role.ASSISTANT,
                text = "Message $i with some content to make it measurable.",
                toolCalls = if (i % 3 == 0) listOf(ToolInvocation(
                    id = "t$i", name = "read_file", argumentsJson = "{}",
                    status = ToolStatus.OK, risk = com.rajma.agent.core.RiskLevel.LOW,
                )) else emptyList(),
            )
        }
        val built = cm.build(ContextManager.ContextInput(
            messages = messages,
            systemPrompt = "System prompt.",
            scratchpad = "",
            memory = emptyList(),
            rollingSummary = RollingSummary.EMPTY,
            model = "test-model",
            budgetTokens = 500, // tight budget
        ))
        assertTrue(built.usedTokens <= built.budgetTokens + 20) // small tolerance
        // The verbatim tail is capped at VERBATIM_TAIL_MAX, but the 25% older-message budget
        // may additionally keep relevant pre-tail history, so wire = kept older + tail.
        assertTrue(built.wire.size >= 8 && built.wire.size <= 20)
        assertEquals(20, built.wire.size + built.droppedMessages) // every message accounted for
        assertTrue(built.droppedMessages > 0)
        assertTrue(built.compressedChars > 0)
    }

    @Test
    fun `relevance scoring prefers recent user query terms`() {
        val recentUser = "need to fix the login bug"
        val oldMessage = ChatMessage(
            id = "old", role = Role.USER,
            text = "how do i deploy to kubernetes",
            toolCalls = emptyList(),
        )
        val recentMessage = ChatMessage(
            id = "recent", role = Role.USER,
            text = "the login button does nothing",
            toolCalls = emptyList(),
        )
        val relevanceOld = cm.relevanceOf(oldMessage, recentUser)
        val relevanceRecent = cm.relevanceOf(recentMessage, recentUser)
        assertTrue(relevanceRecent > relevanceOld)
    }
}