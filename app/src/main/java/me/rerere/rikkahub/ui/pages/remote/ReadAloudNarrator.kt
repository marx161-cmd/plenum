package me.rerere.rikkahub.ui.pages.remote

/*
 * tmux read-aloud (scope.md 2026-11-09): turns consecutive *screen frames* of the live Remote session into
 * utterances. Claude Code 2.1.x and opencode draw on the alternate screen (no scrollback anywhere), so the
 * visible screen is all there is; this is a best-effort diff, same class as the COPY button.
 *
 * Spoken: narration paragraphs (`●`/`⏺`), tool-call description lines, questions / approval menus, the turn
 * end as "Done". Never: `⎿` tool results, `Ran N shell commands`, spinner, status bar, rules, user echo.
 */

enum class TuiFlavor { CLAUDE, OPENCODE, GENERIC }

/** Same rule as the shelf key sets: claude* / opencode* / anything else. */
fun tuiFlavorFor(sessionName: String?): TuiFlavor = when {
    sessionName == null -> TuiFlavor.GENERIC
    sessionName.startsWith("claude") -> TuiFlavor.CLAUDE
    sessionName.startsWith("opencode") -> TuiFlavor.OPENCODE
    else -> TuiFlavor.GENERIC
}

internal data class Block(val lines: List<String>)

/** Content blocks (chrome removed, blank-line separated), whether a spinner is drawn, and the turn-end lines. */
internal data class Frame(val blocks: List<Block>, val spinning: Boolean, val doneLines: List<String>)

internal sealed class Utterance(val text: String) {
    class Say(text: String) : Utterance(text)
    class Tool(text: String) : Utterance(text)
    class Ask(text: String) : Utterance(text)
}

private val BULLET_LINE = Regex("""^\s*[●⏺]\s?""")
private val RESULT_LINE = Regex("""^\s*⎿""")
private val RESULT_CONTINUATION = Regex("""^ {4,}\S""")
private val RAN_SUMMARY = Regex("""^\s*Ran \d+ (shell )?commands?\s*$""")
private val SPINNER = Regex("""^\s*[✶✻✢✳✽·*⠁-⣿]\s.*…\s*\(""")
private val DONE = Regex("""^\s*✻ Worked for """)
private val RULE = Regex("""^\s*─{3,}\s*$""")
private val EMPTY_PROMPT = Regex("""^\s*[❯>]\s*$""")   // the idle input box; chrome, not a block (review 2026-11-09)
private val STATUS = Regex("""^\s*⏵⏵""")
private val BOX_ONLY = Regex("""^[\s╭╮╰╯│┃╹▀─━]*$""")
private val BOX_EDGES = Regex("""^\s*[│┃]\s?|\s*[│┃]\s*$""")
private val OPTION_LINE = Regex("""^\s*(❯\s*)?\d+\.\s""")
private val OPTION_MARK = Regex("""^\s*❯\s*""")
private val ASK_WORDS = Regex("""Do you want to|\(y/n\)|\[Y/n]""")
private val WS = Regex("""\s+""")

internal fun normalise(text: String): String = text.replace(BULLET_LINE, "").replace(WS, " ").trim()

private fun isOpencodeFooter(line: String): Boolean {
    val t = line.trim()
    return t.startsWith("✓ Server") || (t.contains("~/") && t.contains("%"))
}

internal fun parseFrame(screenText: String, flavor: TuiFlavor): Frame {
    val blocks = mutableListOf<Block>()
    val doneLines = mutableListOf<String>()
    var spinning = false
    var current = mutableListOf<String>()
    fun flush() { if (current.isNotEmpty()) { blocks += Block(current); current = mutableListOf() } }
    for (raw in screenText.lines()) {
        val line = raw.trimEnd().replace(BOX_EDGES, "")
        when {
            BOX_ONLY.matches(line) -> flush()
            SPINNER.containsMatchIn(line) -> { spinning = true; flush() }
            DONE.containsMatchIn(line) -> { doneLines += line.trim(); flush() }
            RULE.matches(line) || STATUS.containsMatchIn(line) || EMPTY_PROMPT.matches(line) -> flush()
            RAN_SUMMARY.matches(line) -> flush()
            flavor == TuiFlavor.OPENCODE && isOpencodeFooter(line) -> flush()
            !OPTION_LINE.containsMatchIn(line) && PROMPT_LINE.containsMatchIn(line) -> flush()   // user echo / input box
            else -> current += line
        }
    }
    flush()
    return Frame(blocks, spinning, doneLines)
}

internal fun classify(block: Block, flavor: TuiFlavor): Utterance? {
    val lines = block.lines
    if (lines.isEmpty() || RESULT_LINE.containsMatchIn(lines.first())) return null
    // a `⎿` result whose first line scrolled off the top leaves its continuation lines (indent 5) as a block of
    // their own; narration/description continuations are indented 2, so this cannot swallow them
    if (flavor == TuiFlavor.CLAUDE && RESULT_CONTINUATION.containsMatchIn(lines.first()) && !OPTION_LINE.containsMatchIn(lines.first())) return null
    val joined = lines.joinToString(" ")
    if (ASK_WORDS.containsMatchIn(joined) || lines.count { OPTION_LINE.containsMatchIn(it) } >= 2) {
        return Utterance.Ask(normalise(lines.joinToString(" ") { it.replace(OPTION_MARK, "") }))
    }
    if (flavor == TuiFlavor.CLAUDE && BULLET_LINE.containsMatchIn(lines.first()) && lines.any { RESULT_LINE.containsMatchIn(it) }) {
        return Utterance.Tool(normalise(lines.takeWhile { !RESULT_LINE.containsMatchIn(it) }.joinToString(" ")))
    }
    return Utterance.Say(normalise(lines.filterNot { RESULT_LINE.containsMatchIn(it) }.joinToString(" "))).takeIf { it.text.isNotEmpty() }
}

class ReadAloudNarrator(val flavor: TuiFlavor) {
    private var seeded = false
    private var previousKeys: Set<String> = emptySet()
    private var olderKeys: Set<String> = emptySet()   // the frame before [previousKeys]: a block absent there is "fresh"
    private val spoken = ArrayDeque<String>()
    private val spokenDone = HashSet<String>()

    fun reset() {
        seeded = false
        previousKeys = emptySet()
        olderKeys = emptySet()
        spoken.clear()
        spokenDone.clear()
    }

    /** Utterances to speak now, in screen order. The first frame after [reset] only seeds what is already on screen. */
    fun onFrame(screenText: String): List<String> {
        val frame = parseFrame(screenText, flavor)
        val keys = frame.blocks.map { normalise(it.lines.joinToString(" ")) }
        if (!seeded) {
            seeded = true
            frame.blocks.forEach { b -> classify(b, flavor)?.let { remember(it.text) } }
            spokenDone += frame.doneLines
            previousKeys = keys.toSet()
            olderKeys = previousKeys
            return emptyList()
        }
        val out = mutableListOf<String>()
        frame.blocks.forEachIndexed { i, block ->
            if (keys[i] !in previousKeys) return@forEachIndexed            // still changing
            val u = classify(block, flavor) ?: return@forEachIndexed
            val complete = u !is Utterance.Say || i < frame.blocks.lastIndex || !frame.spinning
            if (!complete) return@forEachIndexed
            // a question or tool call that just appeared is news even if the same words were heard before
            // (the same approval menu comes back every time); narration keeps strict equality dedupe
            val fresh = u !is Utterance.Say && keys[i] !in olderKeys
            dedupe(u.text, fresh)?.let { out += it }
        }
        frame.doneLines.forEach { if (spokenDone.add(it)) out += "Done" }
        olderKeys = previousKeys
        previousKeys = keys.toSet()
        return out
    }

    /** null = already heard (equal unless [fresh], a top-cut tail, or a prefix of something heard); a grown paragraph speaks only the new part. */
    private fun dedupe(text: String, fresh: Boolean): String? {
        if (fresh) { remember(text); return text }
        if (spoken.any { it == text }) return null
        if (text.length >= MIN_PARTIAL && spoken.any { it.endsWith(text) }) return null
        if (text.length >= MIN_PARTIAL && spoken.any { it.startsWith(text) }) return null
        val grownFrom = spoken.lastOrNull { it.length >= MIN_PARTIAL && text.startsWith(it) }
        remember(text)
        return if (grownFrom != null) text.removePrefix(grownFrom).trim().ifEmpty { null } else text
    }

    private fun remember(text: String) {
        spoken.addLast(text)
        while (spoken.size > MAX_SPOKEN) spoken.removeFirst()
    }

    private companion object {
        const val MAX_SPOKEN = 400
        const val MIN_PARTIAL = 20
    }
}
