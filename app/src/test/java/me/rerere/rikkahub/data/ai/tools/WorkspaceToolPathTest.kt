package me.rerere.rikkahub.data.ai.tools

import me.rerere.workspace.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceToolPathTest {
    private val layout = WorkspaceLayout(
        workspaceDir = "/data/data/com.termux/files/home/plenum/ws1",
        writableRoots = listOf("/data/data/com.termux/files/home/plenum/ws1", "/data/data/com.termux/files/usr/tmp"),
    )

    @Test
    fun dotDotIsResolvedBeforeTheWritableCheck() {
        val sneaky = "/data/data/com.termux/files/home/plenum/ws1/../../../usr/etc/bash.bashrc"
        assertEquals("/data/data/com.termux/files/usr/etc/bash.bashrc", normalizeToolPath(sneaky))
        assertFalse(layout.isWritable(normalizeToolPath(sneaky)))
    }

    @Test
    fun plainPathInsideWorkspaceStaysWritable() {
        val path = normalizeToolPath("/data/data/com.termux/files/home/plenum/ws1/./notes/../a.md")
        assertEquals("/data/data/com.termux/files/home/plenum/ws1/a.md", path)
        assertTrue(layout.isWritable(path))
    }

    @Test
    fun relativeAndBlankPathsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { normalizeToolPath("notes/a.md") }
        assertThrows(IllegalArgumentException::class.java) { normalizeToolPath("   ") }
    }
}
