package me.rerere.ai.provider.providers.npud

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Test

class NpudPromptTest {
    @Test
    fun flattensRolesAndEndsWithAssistantCue() {
        val msgs = listOf(
            UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("Be brief."))),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Hi"))),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Hello!"))),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Name?"))),
        )
        assertEquals("Be brief.\n\nUser: Hi\nAssistant: Hello!\nUser: Name?\nAssistant:", buildNpudPrompt(msgs))
    }

    @Test
    fun contextLengthFromEkvSuffix() {
        assertEquals(8192, npudContextLength("gemma3-1b-it-tensor-g5-ekv8192"))
        assertEquals(4096, npudContextLength("qwen25-05b-splitcache64-g5"))
    }
}
