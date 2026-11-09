package me.rerere.ai.provider.providers.npud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.StringReader

/** Scripted npud: replies with [reply] regardless of the command, records what was written. */
private class FakeConnection(reply: String) : NpudConnection {
    val written = ByteArrayOutputStream()
    override val input: BufferedReader = BufferedReader(StringReader(reply))
    override val output: OutputStream = written
    override var timeoutMs: Int = 0
    var closed = false
    override fun close() {
        closed = true
    }
}

class NpudClientTest {
    @Test
    fun listParsesKindAndName() {
        val conn = FakeConnection("llm gemma3-1b-it-tensor-g5-ekv4096\nembed eg\nEND\n")
        val models = NpudClient("/tmp/npud.sock") { conn }.list()
        assertEquals(2, models.size)
        assertEquals("llm", models[0].kind)
        assertEquals("gemma3-1b-it-tensor-g5-ekv4096", models[0].name)
        assertEquals("LIST\n", conn.written.toString())
        assertTrue(conn.closed)
    }

    @Test
    fun generateReturnsBodyBetweenBeginAndEnd() {
        val conn = FakeConnection("BEGIN\nhello\nworld\nEND\n")
        val body = NpudClient("/tmp/npud.sock") { conn }.generate("llm", "m", "User: hi\nAssistant:")
        assertEquals("hello\nworld", body)
        assertEquals("GEN llm m User: hi\\nAssistant:\n", conn.written.toString())
    }

    @Test
    fun errLineThrowsNpudException() {
        val conn = FakeConnection("ERR no such model\n")
        val e = assertThrows(NpudException::class.java) {
            NpudClient("/tmp/npud.sock") { conn }.generate("llm", "m", "x")
        }
        assertEquals("no such model", e.message)
    }

    @Test
    fun generateReportsSocketFailure() {
        val e = assertThrows(NpudException::class.java) {
            NpudClient("/data/data/com.termux/files/usr/tmp/npud.sock") { throw IOException("ECONNREFUSED") }.list()
        }
        assertTrue(e.message!!, e.message!!.contains("/data/data/com.termux/files/usr/tmp/npud.sock"))
    }
}
