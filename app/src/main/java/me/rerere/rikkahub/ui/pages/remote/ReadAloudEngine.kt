package me.rerere.rikkahub.ui.pages.remote

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce

/**
 * Glue between the live Remote session and the voice (scope.md 2026-11-09): every debounced redraw tick reads
 * the current screen, hands it to a [ReadAloudNarrator] for the session's TUI flavor (a fresh one whenever the
 * session name changes) and speaks whatever came out, in order. Pure Kotlin so it is unit-testable; the
 * foreground service owns the coroutine and the TtsController.
 */
class ReadAloudEngine(
    private val ticks: Flow<Unit>,
    private val screenText: () -> String?,
    private val sessionName: () -> String?,
    private val speak: (String) -> Unit,
    private val debounceMs: Long = 400,
    private val narratorFor: (TuiFlavor) -> ReadAloudNarrator = { ReadAloudNarrator(it) },
) {
    @OptIn(FlowPreview::class)
    suspend fun run() {
        var narrator: ReadAloudNarrator? = null
        var narratorSession: String? = null
        ticks.debounce(debounceMs).collect {
            val text = screenText() ?: return@collect
            val name = sessionName()
            if (narrator == null || name != narratorSession) {
                narratorSession = name
                narrator = narratorFor(tuiFlavorFor(name))
            }
            narrator.onFrame(text).forEach(speak)
        }
    }
}
