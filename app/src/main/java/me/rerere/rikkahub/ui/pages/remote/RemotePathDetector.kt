package me.rerere.rikkahub.ui.pages.remote

/*
 * Paths comrade's tools print ("Saved to /home/comrade/tmp/render.png", "⎿ Wrote ~/shots/a.md") become tappable.
 * Absolute paths under the usual roots or ~/…; URLs are excluded by the look-behind (no word char, slash,
 * dot or colon right before). Trailing punctuation is trimmed.
 */
private val PATH_REGEX = Regex("""(?<![\w/.:~])(?:~|/(?:home|tmp|srv|var|opt|mnt|run|data|etc|usr|root|builds))/[^\s"'`<>()\[\]{}|;:$&*!=\\]+""")
private val TRAILING = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')

/** The path under [index] in [line], or null when the tap is not on one. */
fun findRemotePathAt(line: String, index: Int): String? {
    for (match in PATH_REGEX.findAll(line)) {
        val value = match.value.trimEnd(*TRAILING)
        val end = match.range.first + value.length - 1
        if (index in match.range.first..end) return value
    }
    return null
}
