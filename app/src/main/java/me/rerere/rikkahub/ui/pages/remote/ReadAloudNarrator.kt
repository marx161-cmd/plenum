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
internal data class Frame(
    val blocks: List<Block>,
    val spinning: Boolean,
    val doneLines: List<String>,
    /** The user's own messages (prompt line + its wrapped lines), never spoken; remembered so a top-cut tail stays quiet. */
    val echoes: List<String> = emptyList(),
)

internal sealed class Utterance(val text: String) {
    class Say(text: String) : Utterance(text)
    class Tool(text: String) : Utterance(text)
    class Ask(text: String) : Utterance(text)
}

private val BULLET_LINE = Regex("""^\s*[●⏺]\s?""")
private val RESULT_LINE = Regex("""^\s*⎿""")
private val RESULT_CONTINUATION = Regex("""^ {4,}\S""")
// collapsed tool-group summaries: "Ran 6 shell commands", "Listed 1 directory, ran 4 shell commands",
// "Read 3 files, searched for 2 patterns", "Running 1 shell command…" (2.1.x wording, seen 2026-11-11)
private val SUMMARY_PART = """(?:ran|running|read|reading|listed|listing|searched|searching|wrote|writing|edited|editing|updated|updating|fetched|fetching)(?: for)? \d+ [\w ]+?"""
private val RAN_SUMMARY = Regex("""^\s*(?:[●⏺]\s?)?$SUMMARY_PART(?:,\s*$SUMMARY_PART)*\s*…?\s*$""", RegexOption.IGNORE_CASE)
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
private val TMUX_STATUS = Regex("""^\[[^\]]+] \d+:""")                  // tmux status row: "[claude] 0:bash* "title" 22:44 …"
private val NOTICE = Regex("""Update installed|Restart to update""")
// a running tool's live timer ("● Reading files · 4s", "· 1m 5s"): ticks every second, must not make the line "new"
private val TIMER = Regex("""\s+·\s+\d+[hms](?:\s\d+[ms])*\s*$""")

internal fun normalise(text: String): String = text.replace(BULLET_LINE, "").replace(WS, " ").trim()

private fun isOpencodeFooter(line: String): Boolean {
    val t = line.trim()
    return t.startsWith("✓ Server") || (t.contains("~/") && t.contains("%"))
}

internal fun parseFrame(screenText: String, flavor: TuiFlavor): Frame {
    val blocks = mutableListOf<Block>()
    val doneLines = mutableListOf<String>()
    val echoes = mutableListOf<String>()
    var spinning = false
    var current = mutableListOf<String>()
    var echo: MutableList<String>? = null
    fun flush() {
        if (current.isNotEmpty()) { blocks += Block(current); current = mutableListOf() }
        echo?.let { echoes += normalise(it.joinToString(" ")) }
        echo = null
    }
    for (raw in screenText.lines()) {
        // Claude Code draws a no-break space after ❯ in its input box; regex \s does not match it
        val line = raw.replace('\u00A0', ' ').trimEnd().replace(BOX_EDGES, "").replace(TIMER, "")
        when {
            BOX_ONLY.matches(line) -> flush()
            SPINNER.containsMatchIn(line) -> { spinning = true; flush() }
            DONE.containsMatchIn(line) -> { doneLines += line.trim(); flush() }
            RULE.matches(line) || STATUS.containsMatchIn(line) || EMPTY_PROMPT.matches(line) -> flush()
            TMUX_STATUS.containsMatchIn(line) || NOTICE.containsMatchIn(line) -> flush()
            RAN_SUMMARY.matches(line) -> flush()
            flavor == TuiFlavor.OPENCODE && isOpencodeFooter(line) -> flush()
            // user echo / input box: the prompt line AND its wrapped continuation lines, up to the next blank line
            !OPTION_LINE.containsMatchIn(line) && PROMPT_LINE.containsMatchIn(line) -> {
                flush()
                echo = mutableListOf(line.replace(PROMPT_LINE, ""))
            }
            echo != null -> echo!! += line
            else -> current += line
        }
    }
    flush()
    return Frame(blocks, spinning, doneLines, echoes)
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
    // a tool call (with or without its own bullet - grouped calls under a narration have none): only the description
    // above the first `⎿` is spoken; the command / result lines below it never are (their wrapped lines carry no `⎿`)
    if (lines.any { RESULT_LINE.containsMatchIn(it) }) {
        return Utterance.Tool(normalise(lines.takeWhile { !RESULT_LINE.containsMatchIn(it) }.joinToString(" "))).takeIf { it.text.isNotEmpty() }
    }
    return Utterance.Say(normalise(lines.joinToString(" "))).takeIf { it.text.isNotEmpty() }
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

    /**
     * Utterances to speak now, in screen order. The first frame after [reset] only seeds what is already on screen.
     * Stability is judged on what WOULD be spoken (not the raw block): a tool's changing result lines or live timer
     * never make its description "new" again (re-reads reported 2026-11-11).
     */
    fun onFrame(screenText: String): List<String> {
        val frame = parseFrame(screenText, flavor)
        frame.echoes.forEach { if (it.isNotEmpty() && spoken.none { s -> s == it }) remember(it) }
        val utterances = frame.blocks.map { classify(it, flavor) }
        val keys = utterances.map { it?.let { u -> u::class.simpleName + ":" + u.text } }
        if (!seeded) {
            seeded = true
            utterances.forEach { u -> u?.let { remember(it.text) } }
            spokenDone += frame.doneLines
            previousKeys = keys.filterNotNull().toSet()
            olderKeys = previousKeys
            return emptyList()
        }
        val out = mutableListOf<String>()
        utterances.forEachIndexed { i, u ->
            if (u == null || keys[i] !in previousKeys) return@forEachIndexed     // nothing to say / still changing
            val complete = u !is Utterance.Say || i < utterances.lastIndex || !frame.spinning
            if (!complete) return@forEachIndexed
            // an approval menu that just appeared is news even if the same words were heard before (the same
            // menu comes back every time); narration and tool descriptions keep the strict dedupe
            val fresh = u is Utterance.Ask && keys[i] !in olderKeys
            dedupe(u.text, fresh)?.let { out += it }
        }
        frame.doneLines.forEach { if (spokenDone.add(it)) out += "Done" }
        olderKeys = previousKeys
        previousKeys = keys.filterNotNull().toSet()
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
