package me.rerere.rikkahub.ui.pages.remote

/*
 * Best-effort segmentation of a TUI transcript into "outputs": the text between two user prompt lines.
 * Claude Code prompts look like "> …", its replies start with "⏺ "; opencode draws a "│ " gutter.
 * The pane is a drawn screen, so this can only ever be approximate (spec: worst case copies a bit extra).
 */

internal val PROMPT_LINE = Regex("""^\s*(?:│\s*)?(?:>|❯|›|\$)\s""")
internal val GUTTER = Regex("""^\s*│\s?""")
private val BULLET = Regex("""^⏺\s?""")

/** Segments in transcript order; blank-only segments are dropped; gutters/bullets stripped per line. */
fun segmentTerminalOutputs(transcript: String): List<String> {
    val segments = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    for (line in transcript.lines()) {
        if (PROMPT_LINE.containsMatchIn(line)) {
            segments += current
            current = mutableListOf()
            continue
        }
        current += line.replace(GUTTER, "").replace(BULLET, "").trimEnd()
    }
    segments += current
    return segments
        .map { it.dropWhile(String::isBlank).dropLastWhile(String::isBlank).joinToString("\n") }
        .filter { it.isNotBlank() }
}

/** The last [n] segments, oldest first, separated by a markdown rule. */
fun lastOutputs(transcript: String, n: Int): String =
    segmentTerminalOutputs(transcript).takeLast(n).joinToString("\n\n---\n\n")

/** Bracketed paste: the TUI receives the text as one paste, not as keystrokes. ESC is stripped so a pasted `ESC[201~` cannot end the paste early. */
fun bracketedPaste(text: String): ByteArray =
    ("\u001B[200~" + text.replace("\u001B", "") + "\u001B[201~").toByteArray(Charsets.UTF_8)

private val APPROVAL_PROMPT = Regex("""Do you want to|❯\s*1\.\s*Yes|Yes, and don't ask again|Enter to select|\(y/n\)|\[Y/n\]""")

/** True when the visible screen tail shows a Claude Code / shell approval prompt: Enter would confirm it. */
fun looksLikeApprovalPrompt(screenTail: String): Boolean = APPROVAL_PROMPT.containsMatchIn(screenTail)
