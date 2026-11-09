package me.rerere.ai.provider.providers.npud

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.StringReader

/** One scripted reply per connection, in order. */
private class ScriptedConnections(vararg replies: String) {
    private val queue = ArrayDeque(replies.toList())
    val written = mutableListOf<ByteArrayOutputStream>()
    fun next(): NpudConnection {
        val reply = queue.removeFirst()
        val out = ByteArrayOutputStream().also { written += it }
        return object : NpudConnection {
            override val input: BufferedReader = BufferedReader(StringReader(reply))
            override val output: OutputStream = out
            override var timeoutMs: Int = 0
            override fun close() {}
        }
    }
}

class NpudProviderTest {
    private val setting = ProviderSetting.Npud(socketPath = "/tmp/npud.sock")

    @Test
    fun listModelsKeepsOnlyLlm() = runTest {
        val conns = ScriptedConnections("llm gemma3-1b-it-tensor-g5-ekv4096\nembed eg\nEND\n")
        val provider = NpudProvider { NpudClient(it.socketPath) { conns.next() } }
        val models = provider.listModels(setting)
        assertEquals(1, models.size)
        assertEquals("gemma3-1b-it-tensor-g5-ekv4096", models[0].modelId)
        assertEquals(4096, models[0].contextLength)
    }

    @Test
    fun streamTextEmitsStartDeltaEndFinish() = runTest {
        val conns = ScriptedConnections("BEGIN\nhello\nworld\nEND\n")
        val provider = NpudProvider { NpudClient(it.socketPath) { conns.next() } }
        val model = me.rerere.ai.provider.Model(modelId = "gemma3-1b-it-tensor-g5-ekv4096", displayName = "gemma")
        val chunks = provider.streamText(
            setting,
            listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hi")))),
            TextGenerationParams(model = model),
        ).toList()
        assertEquals(
            listOf(StreamChunk.TextStart::class, StreamChunk.TextDelta::class, StreamChunk.TextEnd::class, StreamChunk.Finish::class),
            chunks.map { it::class },
        )
        assertEquals("hello\nworld", (chunks[1] as StreamChunk.TextDelta).text)
        assertTrue(conns.written.single().toString().startsWith("GEN llm gemma3-1b-it-tensor-g5-ekv4096 User: hi"))
    }
}
