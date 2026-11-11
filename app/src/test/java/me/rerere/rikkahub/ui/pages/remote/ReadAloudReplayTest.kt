package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Diagnostic replay, skipped unless READALOUD_FRAMES points at a folder of recorded screen frames
 * (`NNNNN.txt`, one per changed screen). Prints what the narrator would say, with the frame index.
 */
class ReadAloudReplayTest {
    @Test
    fun replayRecordedFrames() {
        val dir = System.getenv("READALOUD_FRAMES")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val out = File(System.getenv("READALOUD_OUT") ?: "/dev/stdout")
        val n = ReadAloudNarrator(TuiFlavor.CLAUDE)
        val log = StringBuilder()
        dir!!.listFiles()!!.filter { it.name.endsWith(".txt") }.sortedBy { it.name }.forEach { f ->
            n.onFrame(f.readText()).forEach { log.append(f.name).append(" | ").append(it).append('\n') }
        }
        out.writeText(log.toString())
    }
}
