package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

private val CLAUDE_TRANSCRIPT = """
> run ls

⏺ Bash(ls ~)
  ⎿  Desktop  Downloads  homelab

⏺ Here are your files: Desktop, Downloads and homelab.

> thanks

⏺ You're welcome.
""".trimIndent()

private val OPENCODE_TRANSCRIPT = """
│ > what time is it
│
│ It is 03:58.
│
│ > ok
│ hello
""".trimIndent()

class TerminalOutputSegmenterTest {
    @Test
    fun lastOutputIsTextAfterLastPrompt() = assertEquals("You're welcome.", lastOutputs(CLAUDE_TRANSCRIPT, 1))

    @Test
    fun earlierSegmentKeepsToolLinesWithoutBulletGutter() {
        val segments = segmentTerminalOutputs(CLAUDE_TRANSCRIPT)
        assertEquals(2, segments.size)
        assertEquals("Bash(ls ~)\n  ⎿  Desktop  Downloads  homelab\n\nHere are your files: Desktop, Downloads and homelab.", segments[0])
    }

    @Test
    fun lastFiveReturnsAtMostFiveMostRecentSegmentsOldestFirst() {
        val transcript = (1..7).joinToString("\n") { "> q$it\nanswer $it" }
        val joined = lastOutputs(transcript, 5)
        assertEquals(listOf("answer 3", "answer 4", "answer 5", "answer 6", "answer 7"), joined.split("\n\n---\n\n"))
    }

    @Test
    fun gutterIsStrippedFromOpencodeLines() {
        val segments = segmentTerminalOutputs(OPENCODE_TRANSCRIPT)
        assertEquals(listOf("It is 03:58.", "hello"), segments)
    }

    @Test
    fun transcriptWithoutPromptIsOneSegment() = assertEquals(1, segmentTerminalOutputs("plain\noutput").size)

    @Test
    fun bracketedPasteWrapsText() = assertArrayEquals("\u001B[200~hi\n\u001B[201~".toByteArray(), bracketedPaste("hi\n"))

    @Test
    fun bracketedPasteStripsEscapeSoThePasteCannotEndEarly() =
        assertArrayEquals("\u001B[200~a[201~b\u001B[201~".toByteArray(), bracketedPaste("a\u001B[201~b"))

    @Test
    fun approvalPromptIsDetectedOnScreenTail() {
        val tail = "Bash command\n  rm -rf build\n\nDo you want to proceed?\n❯ 1. Yes\n  2. Yes, and don't ask again for rm commands\n  3. No\n"
        assertEquals(true, looksLikeApprovalPrompt(tail))
        assertEquals(false, looksLikeApprovalPrompt("⏺ Done.\n\n> "))
    }
}
