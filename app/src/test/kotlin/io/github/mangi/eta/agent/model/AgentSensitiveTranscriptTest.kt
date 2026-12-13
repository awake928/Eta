package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSensitiveTranscriptTest {
    @Test
    fun durableTranscriptRedactsSensitiveArgumentsResultsAndInlineImages() {
        val callId = "call_personal"
        val messages = listOf(
            AgentMessage.assistant(
                toolCalls = listOf(
                    AgentModelClient.ToolCall(
                        id = callId,
                        name = "search_notification_history",
                        argumentsJson = """{"query":"快递","max_age_hours":24}""",
                    ),
                ),
            ),
            AgentMessage.ToolResult(
                toolCallId = callId,
                content = """{"ok":true,"items":[{"title":"顺丰速运","text":"快件已签收"}]}""",
                images = listOf(
                    AgentModelClient.ModelImage(
                        reference = "data:image/png;base64,INLINE_IMAGE_BYTES",
                        mimeType = "image/png",
                        bytes = 128,
                    ),
                ),
            ),
        )

        val encoded = AgentConversationCodec.transcript(messages, startIndex = 0)
            .joinToString { it.content + it.toolCallsJson }

        assertFalse(encoded.contains("快递"))
        assertFalse(encoded.contains("快件已签收"))
        assertTrue(encoded.contains("redacted"))
        assertFalse(encoded.contains("INLINE_IMAGE_BYTES"))
    }

    @Test
    fun consolidatedNamesProtectResultsEvenForPartialTranscript() {
        for (name in listOf("personal_search", "read_credentials", "device_info", "note", "memory_get", "mcp_test", "terminal")) {
            val messages = listOf(
                AgentMessage.assistant(toolCalls = listOf(AgentModelClient.ToolCall("call", name, "{}"))),
                AgentMessage.ToolResult(toolCallId = "call", content = "fixture-result"),
            )
            val durable = AgentConversationCodec.transcript(messages, startIndex = 1).single()
            if (name == "terminal") assertTrue(durable.content.contains("fixture-result"))
            else assertFalse(name, durable.content.contains("fixture-result"))
        }
    }
}
