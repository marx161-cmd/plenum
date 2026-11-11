package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Fixtures are copied from a real `tmux capture-pane -p -J -t claude` of 2026-11-09 (Claude Code 2.1.319,
 * fullscreen renderer, 58-column pane) and from the opencode 2.2.5 pane. See scope.md "tmux read-aloud".
 */

private const val PARA_1 = "● Let me look at scope.md's current style and the\n  internals the plan has to fit, then write the entry."
private const val PARA_1_SPOKEN = "Let me look at scope.md's current style and the internals the plan has to fit, then write the entry."
private const val PARA_2 = "● Plenum's TTS player handles PCM and WAV natively through\n  ExoPlayer, so Kokoro can serve WAV directly. A few more\n  live checks, then I write scope.md."
private const val PARA_2_SPOKEN = "Plenum's TTS player handles PCM and WAV natively through ExoPlayer, so Kokoro can serve WAV directly. A few more live checks, then I write scope.md."
private const val TOOL_BLOCK = "● Gather TTS controller wiring, drawer rows, DI, settings,\n  flavor checks, FGS template and a full Claude pane\n  frame\n  ⎿  \$ cd ~/builds/android/rikkahub/rikkahub && echo \"===\n     mp3 encoders:\"; ffmpeg -hide_banner -encoders\n     2>/dev/null | rg -i 'mp3|shine' | head -3; echo \"===…"
private const val TOOL_SPOKEN = "Gather TTS controller wiring, drawer rows, DI, settings, flavor checks, FGS template and a full Claude pane frame"
private const val RESULT_ONLY = "  ⎿  \$ systemctl --user restart kokoro-tts && sleep 8\n     echo \"--- listeners:\" && ss -ltnp | rg 8774"
private const val RAN_SUMMARY = "  Ran 6 shell commands"
private const val SPINNER = "✢ Transmuting… (3m 46s · ↓ 12.4k tokens)"
private const val SPINNER_2 = "· Transmuting… (2m 33s · ↓ 8.0k tokens)"
private const val DONE_LINE = "✻ Worked for 1m 5s · done 4:18 PM"
private const val USER_ECHO = "❯ Yeah let's go for it 🔥"
private const val CHROME = "──────────────────────────────────────────────────────────\n❯ \n──────────────────────────────────────────────────────────\n  ⏵⏵ bypass permissions on (shift+tab to cycle) · esc t…"
private const val APPROVAL = " Do you want to run this command?\n ❯ 1. Yes\n   2. Yes, and don't ask again for this session\n   3. No"

private fun frame(vararg parts: String) = parts.joinToString("\n\n")

class ReadAloudNarratorTest {
    private fun claude() = ReadAloudNarrator(TuiFlavor.CLAUDE)

    /** First frame after toggle-on is only seeded (nothing read back), so tests prime with an idle frame. */
    private fun primed(): ReadAloudNarrator = claude().also { it.onFrame(frame(USER_ECHO, CHROME)) }

    @Test
    fun firstFrameIsSeededNotSpoken() {
        assertEquals(emptyList<String>(), claude().onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME)))
    }

    @Test
    fun narrationParagraphSpokenWhenNextBlockStarts() {
        val n = primed()
        assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, PARA_1, SPINNER, CHROME)))
        assertEquals(listOf(PARA_1_SPOKEN), n.onFrame(frame(USER_ECHO, PARA_1, PARA_2, SPINNER, CHROME)))
    }

    @Test
    fun streamingParagraphSpokenOnceWhenNextBlockStarts() {
        val n = primed()
        val growing = listOf(
            "● Plenum's TTS player handles",
            "● Plenum's TTS player handles PCM and WAV natively through\n  ExoPlayer, so Kokoro",
            PARA_2,
        )
        growing.forEach { assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, it, SPINNER, CHROME))) }
        assertEquals(listOf(PARA_2_SPOKEN), n.onFrame(frame(USER_ECHO, PARA_2, TOOL_BLOCK, SPINNER, CHROME)).filter { it == PARA_2_SPOKEN })
        assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, PARA_2, TOOL_BLOCK, SPINNER, CHROME)).filter { it == PARA_2_SPOKEN })
    }

    @Test
    fun toolBlockSpeaksDescriptionOnly() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, TOOL_BLOCK, SPINNER, CHROME))
        val out = n.onFrame(frame(USER_ECHO, TOOL_BLOCK, SPINNER, CHROME))
        assertEquals(listOf(TOOL_SPOKEN), out)
        assertFalse(out.any { it.contains("cd ~/builds") })
    }

    @Test
    fun resultLinesAndSummariesNeverSpoken() {
        val n = primed()
        val f = frame(RESULT_ONLY, RAN_SUMMARY, SPINNER_2, CHROME)
        n.onFrame(f)
        assertEquals(emptyList<String>(), n.onFrame(f))
    }

    @Test
    fun spinnerStatusChromeAndEchoNeverSpoken() {
        val n = primed()
        val f = frame(USER_ECHO, SPINNER, CHROME)
        n.onFrame(f)
        assertEquals(emptyList<String>(), n.onFrame(f))
    }

    @Test
    fun lastParagraphSpokenWhenSpinnerGone() {
        val n = primed()
        assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, PARA_1, SPINNER, CHROME)))
        assertEquals(listOf(PARA_1_SPOKEN, "Done"), n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME)))
    }

    @Test
    fun doneOnlyOnce() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, PARA_1, SPINNER, CHROME))
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))
        assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME)))
    }

    @Test
    fun identicalFrameEmitsNothing() {
        val n = primed()
        val f = frame(USER_ECHO, PARA_1, PARA_2, DONE_LINE, CHROME)
        n.onFrame(f)
        n.onFrame(f)
        assertEquals(emptyList<String>(), n.onFrame(f))
    }

    @Test
    fun scrollBackRepeatsNothing() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, PARA_1, PARA_2, DONE_LINE, CHROME))
        n.onFrame(frame(USER_ECHO, PARA_1, PARA_2, DONE_LINE, CHROME))
        // user swipes up: the same blocks appear shifted, the done line scrolled off the bottom
        val scrolled = frame(RESULT_ONLY, USER_ECHO, PARA_1, PARA_2)
        n.onFrame(scrolled)
        assertEquals(emptyList<String>(), n.onFrame(scrolled))
    }

    @Test
    fun topCutBlockNotRespoken() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, PARA_2, DONE_LINE, CHROME))
        n.onFrame(frame(USER_ECHO, PARA_2, DONE_LINE, CHROME))
        val cut = frame("  ExoPlayer, so Kokoro can serve WAV directly. A few more\n  live checks, then I write scope.md.", DONE_LINE, CHROME)
        n.onFrame(cut)
        assertEquals(emptyList<String>(), n.onFrame(cut))
    }

    @Test
    fun approvalPromptSpokenInFull() {
        val n = primed()
        val f = frame(USER_ECHO, TOOL_BLOCK, APPROVAL, CHROME)
        n.onFrame(f)
        val out = n.onFrame(f)
        val ask = out.single { it.contains("Do you want to run this command") }
        assertTrue(ask, ask.contains("1. Yes") && ask.contains("3. No"))
        assertFalse(ask.contains("❯"))
    }

    @Test
    fun opencodeGutterStrippedAndFooterSkipped() {
        val n = ReadAloudNarrator(TuiFlavor.OPENCODE)
        n.onFrame("│ > what time is it\n│\n  ╹▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀\n  ~/homelab                         132.1K (13%) · \$0.04\n\n ✓ Server  ○ UI  Theme  Tools  Experiments")
        val f = "│ > what time is it\n│\n│ It is 03:58.\n│\n  ╹▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀\n  ~/homelab                         132.1K (13%) · \$0.04\n\n ✓ Server  ○ UI  Theme  Tools  Experiments"
        n.onFrame(f)
        assertEquals(listOf("It is 03:58."), n.onFrame(f))
    }

    @Test
    fun flavorFromSessionName() {
        assertEquals(TuiFlavor.CLAUDE, tuiFlavorFor("claude"))
        assertEquals(TuiFlavor.CLAUDE, tuiFlavorFor("claude-2"))
        assertEquals(TuiFlavor.OPENCODE, tuiFlavorFor("opencode"))
        assertEquals(TuiFlavor.GENERIC, tuiFlavorFor("lab"))
        assertEquals(TuiFlavor.GENERIC, tuiFlavorFor(null))
    }

    @Test
    fun resetForgetsEverything() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))
        n.reset()
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))   // seeds again
        assertEquals(emptyList<String>(), n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME)))
    }

    // --- review findings 2026-11-09 ---

    @Test
    fun resultContinuationCutAtTopNotSpoken() {
        val n = primed()
        val f1 = frame(RESULT_ONLY, SPINNER, CHROME)
        n.onFrame(f1); n.onFrame(f1)
        // the `⎿ $ cmd` line scrolled off the top; its continuation lines remain as a block of their own
        val f2 = frame("     echo \"--- listeners:\" && ss -ltnp | rg 8774", PARA_1, SPINNER, CHROME)
        n.onFrame(f2)
        assertEquals(emptyList<String>(), n.onFrame(f2).filter { it.contains("listeners") })
    }

    @Test
    fun repeatedApprovalPromptSpokenAgain() {
        val n = primed()
        val ask = frame(USER_ECHO, TOOL_BLOCK, APPROVAL, CHROME)
        n.onFrame(ask)
        assertTrue(n.onFrame(ask).any { it.contains("Do you want") })
        val idle = frame(USER_ECHO, SPINNER, CHROME)
        n.onFrame(idle); n.onFrame(idle)
        n.onFrame(ask)
        assertTrue(n.onFrame(ask).any { it.contains("Do you want") })
    }

    @Test
    fun shortNewBlockThatPrefixesOldParagraphIsSpoken() {
        val n = primed()
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))
        n.onFrame(frame(USER_ECHO, PARA_1, DONE_LINE, CHROME))
        val f = frame(USER_ECHO, "● Let me look", "✻ Worked for 2m 1s · done 4:30 PM", CHROME)
        n.onFrame(f)
        assertEquals(listOf("Let me look"), n.onFrame(f).filter { it != "Done" })
    }

    // ---- 2026-11-11 regressions, fixtures from real 58-column frames of this session ----

    private val wrappedEcho = "❯ Okay, the tap test did work now. That's great. Maybe it\n  was just... ...some weird bug or something. Yeah, for\n  the read aloud, it's super flaky at the moment."
    private val nbspInputBox = "──────────────────────────────────────────────────────────\n❯\u00A0Press up to edit queued messages\n──────────────────────────────────────────────────────────\n  ⏵⏵ bypass permissions on (shift+tab to cycle) · esc t…\n[claude] 0:bash* \"✳ Plenum sharing and read aloud\" 22:44 11-Nov-26"
    private val queuedEcho = "❯ Audio focus doesn't stop stuff on my phone. That's\n  intentional. So I can have stuff read over music\n  ctrl+x ctrl+s to send now"
    private val groupedTool = "  Starting 15-minute pane frame recorder in background\n  ⎿  \$ mkdir -p /tmp/claude-1000/-home-comrade-homelab/152\n     457bc-790f-4826-b29e-9758a6ea01a1/scratchpad/frames\n     && cd /tmp/claude-1000 && cat"
    private fun timedTool(sec: Int) = "● Adding frame replay diagnostic test · ${sec}s\n  ⎿  \$ S=/tmp/claude-1000/x; cd ~ &&\n     READALOUD_FRAMES=\$S/frames (${sec}s)"

    @Test
    fun wrappedUserMessageNeverSpoken() {
        val n = primed()
        val f = frame(wrappedEcho, PARA_1, SPINNER, CHROME)
        n.onFrame(f)
        assertEquals(emptyList<String>(), n.onFrame(f))
        // its top-cut tail (prompt line scrolled off) stays quiet too
        val tail = "  was just... ...some weird bug or something. Yeah, for\n  the read aloud, it's super flaky at the moment."
        n.onFrame(frame(tail, PARA_1, SPINNER, CHROME))
        assertEquals(emptyList<String>(), n.onFrame(frame(tail, PARA_1, SPINNER, CHROME)))
    }

    @Test
    fun queuedMessageAndNbspInputBoxAndTmuxStatusNeverSpoken() {
        val n = primed()
        listOf(21, 22).forEach { m ->
            val f = frame(queuedEcho, SPINNER, nbspInputBox.replace("22:44", "22:$m"))
            n.onFrame(f)
            assertEquals(emptyList<String>(), n.onFrame(f))
        }
    }

    @Test
    fun groupedToolWithoutBulletSpeaksDescriptionOnly() {
        val n = primed()
        n.onFrame(frame(groupedTool, SPINNER, CHROME))
        assertEquals(listOf("Starting 15-minute pane frame recorder in background"), n.onFrame(frame(groupedTool, SPINNER, CHROME)))
    }

    @Test
    fun runningToolTimerDoesNotRepeatTheDescription() {
        val n = primed()
        val heard = (4..12).flatMap { sec -> List(2) { n.onFrame(frame(timedTool(sec), SPINNER, CHROME)) }.flatten() }
        assertEquals(listOf("Adding frame replay diagnostic test"), heard)
    }

    @Test
    fun toolGroupSummariesNeverSpoken() {
        val n = primed()
        val f = frame(PARA_1, "  Listed 1 directory, ran 4 shell commands", "● Running 1 shell command…", "  Read 3 files, searched for 2 patterns", PARA_2, SPINNER, CHROME)
        n.onFrame(f)
        assertEquals(listOf(PARA_1_SPOKEN), n.onFrame(f))
    }
}
