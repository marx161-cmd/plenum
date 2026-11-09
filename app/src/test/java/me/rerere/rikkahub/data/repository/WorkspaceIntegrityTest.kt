package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceShellStatus
import me.rerere.workspace.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceIntegrityTest {
    private fun ws(type: WorkspaceType, status: WorkspaceShellStatus) =
        WorkspaceEntity(id = "a", name = "t", root = "a", createdAt = 0, updatedAt = 0, type = type.name, shellStatus = status.name)

    @Test
    fun termuxWithMissingDirIsRecreatedAndStaysReady() {
        assertEquals(IntegrityAction.RECREATE_READY, integrityActionFor(ws(WorkspaceType.TERMUX, WorkspaceShellStatus.READY), dirExists = false, hasRootfs = false))
        assertEquals(IntegrityAction.RECREATE_READY, integrityActionFor(ws(WorkspaceType.TERMUX, WorkspaceShellStatus.BROKEN), dirExists = false, hasRootfs = false))
    }

    @Test
    fun termuxWithDirPresentNeedsNothingEvenWithoutRootfs() {
        assertEquals(IntegrityAction.NONE, integrityActionFor(ws(WorkspaceType.TERMUX, WorkspaceShellStatus.READY), dirExists = true, hasRootfs = false))
    }

    @Test
    fun localKeepsTheOldRules() {
        assertEquals(IntegrityAction.MARK_BROKEN, integrityActionFor(ws(WorkspaceType.LOCAL, WorkspaceShellStatus.READY), dirExists = false, hasRootfs = true))
        assertEquals(IntegrityAction.DISABLE_SHELL, integrityActionFor(ws(WorkspaceType.LOCAL, WorkspaceShellStatus.READY), dirExists = true, hasRootfs = false))
        assertEquals(IntegrityAction.NONE, integrityActionFor(ws(WorkspaceType.LOCAL, WorkspaceShellStatus.DISABLED), dirExists = true, hasRootfs = false))
    }
}
