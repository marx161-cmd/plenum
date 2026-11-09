package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteShelfKeysTest {
    private fun labels(name: String?) = shelfKeysFor(name).map { it.label }

    @Test
    fun claudeSessionGetsClaudeKeys() {
        val l = labels("claude")
        assertTrue(l.containsAll(listOf("/model", "/effort", "/clear", "/compact", "^B background", "tmux")))
        assertEquals(listOf("\u0002"), shelfKeysFor("claude").first { it.label == "^B background" }.steps)
    }

    @Test
    fun opencodeSessionGetsLeaderKeys() {
        val model = shelfKeysFor("opencode").first { it.label == "model" }
        assertEquals(listOf("\u0018", "m"), model.steps)
        assertEquals(listOf("\u001B[Z"), shelfKeysFor("opencode").first { it.label == "⇧TAB agent" }.steps)
    }

    @Test
    fun otherSessionsGetGenericKeys() {
        assertTrue("HOME" in labels("zeal_render"))
        assertTrue("HOME" in labels(null))
    }

    @Test
    fun tmuxKeyIsCtrlSpace() = assertEquals(listOf("\u0000"), shelfKeysFor("claude").first { it.label == "tmux" }.steps)
}
