package me.rerere.rikkahub.ui.pages.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private const val PARA_1 = "● Let me look at scope.md's current style and the\n  internals the plan has to fit, then write the entry."
private const val PARA_1_SPOKEN = "Let me look at scope.md's current style and the internals the plan has to fit, then write the entry."
private const val PARA_2 = "● Plenum's TTS player handles PCM and WAV natively through\n  ExoPlayer, so Kokoro can serve WAV directly."
private const val SPINNER = "✢ Transmuting… (3m 46s · ↓ 12.4k tokens)"
private const val USER_ECHO = "❯ Yeah let's go for it 🔥"

private fun frame(vararg parts: String) = parts.joinToString("\n\n")

@OptIn(ExperimentalCoroutinesApi::class)
class ReadAloudEngineTest {
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Test
    fun burstOfTicksReadsScreenOnceAfterDebounce() = runTest {
        var reads = 0
        val job = launch { ReadAloudEngine(ticks, { reads++; frame(USER_ECHO, SPINNER) }, { "claude" }, {}, debounceMs = 400).run() }
        runCurrent()
        repeat(5) { ticks.emit(Unit); advanceTimeBy(50) }
        advanceTimeBy(500)
        assertEquals(1, reads)
        job.cancel()
    }

    @Test
    fun stableParagraphIsSpokenAfterDebouncedFrames() = runTest {
        val frames = ArrayDeque(listOf(frame(USER_ECHO, SPINNER), frame(PARA_1, SPINNER), frame(PARA_1, PARA_2, SPINNER)))
        val spoken = mutableListOf<String>()
        val job = launch { ReadAloudEngine(ticks, { frames.removeFirst() }, { "claude" }, spoken::add, debounceMs = 400).run() }
        runCurrent()
        repeat(3) { ticks.emit(Unit); advanceTimeBy(500) }
        assertEquals(listOf(PARA_1_SPOKEN), spoken)
        job.cancel()
    }

    @Test
    fun sessionNameChangeGetsFreshNarrator() = runTest {
        var name = "claude"
        val flavors = mutableListOf<TuiFlavor>()
        val job = launch {
            ReadAloudEngine(ticks, { frame(USER_ECHO, SPINNER) }, { name }, {}, debounceMs = 400, narratorFor = { flavors += it; ReadAloudNarrator(it) }).run()
        }
        runCurrent()
        ticks.emit(Unit); advanceTimeBy(500)
        ticks.emit(Unit); advanceTimeBy(500)
        name = "opencode"
        ticks.emit(Unit); advanceTimeBy(500)
        ticks.emit(Unit); advanceTimeBy(500)
        assertEquals(listOf(TuiFlavor.CLAUDE, TuiFlavor.OPENCODE), flavors)
        job.cancel()
    }

    @Test
    fun nullScreenTextIsIgnored() = runTest {
        val spoken = mutableListOf<String>()
        val job = launch { ReadAloudEngine(ticks, { null }, { "claude" }, spoken::add, debounceMs = 400).run() }
        runCurrent()
        repeat(3) { ticks.emit(Unit); advanceTimeBy(500) }
        assertEquals(emptyList<String>(), spoken)
        job.cancel()
    }
}
