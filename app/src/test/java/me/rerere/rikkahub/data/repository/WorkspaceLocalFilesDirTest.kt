package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceType
import me.rerere.workspace.termux.TermuxEnvironment
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceLocalFilesDirTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun termuxWorkspaceResolvesIntoTermuxHome() {
        val env = TermuxEnvironment(prefix = tmp.newFolder("usr").path, home = tmp.newFolder("home").path)
        val manager = WorkspaceManager(baseDir = tmp.newFolder("ws"))
        val ws = WorkspaceEntity(id = "abc", name = "t", root = "abc", createdAt = 0, updatedAt = 0, type = WorkspaceType.TERMUX.name)
        assertEquals(File(env.home, "plenum/abc"), localFilesDirOf(ws, manager, env))
    }

    @Test
    fun localWorkspaceStillResolvesIntoManager() {
        val manager = WorkspaceManager(baseDir = tmp.newFolder("ws"))
        val ws = WorkspaceEntity(id = "abc", name = "t", root = "abc", createdAt = 0, updatedAt = 0)
        assertEquals(manager.filesDir("abc"), localFilesDirOf(ws, manager, TermuxEnvironment()))
    }
}
