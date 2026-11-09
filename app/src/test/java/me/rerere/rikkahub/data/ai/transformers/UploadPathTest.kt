package me.rerere.rikkahub.data.ai.transformers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class UploadPathTest {
    private val uploaded = File("/data/user/0/com.termux.plenum/files/upload/report.pdf")

    @Test
    fun prootWorkspaceSeesTheUploadMount() = assertEquals("/upload/report.pdf", uploadPathFor(uploaded, filesAreOnDevice = false))

    @Test
    fun termuxWorkspaceGetsTheRealPath() =
        assertEquals("/data/user/0/com.termux.plenum/files/upload/report.pdf", uploadPathFor(uploaded, filesAreOnDevice = true))

    @Test
    fun filesOutsideUploadHaveNoPath() = assertNull(uploadPathFor(File("/data/user/0/com.termux.plenum/files/chat/x.png"), filesAreOnDevice = true))
}
