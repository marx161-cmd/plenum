package me.rerere.ai.provider.providers.npud

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * npud's llm worker takes one flat text prompt. Text parts only: system text first (blank line after it),
 * then `User:` / `Assistant:` turns, ending with the `Assistant:` cue. Tool and media parts are skipped.
 */
fun buildNpudPrompt(messages: List<UIMessage>): String {
    val system = mutableListOf<String>()
    val turns = mutableListOf<String>()
    for (message in messages) {
        val text = message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }.trim()
        if (text.isEmpty()) continue
        when (message.role) {
            MessageRole.SYSTEM -> system += text
            MessageRole.USER -> turns += "User: $text"
            MessageRole.ASSISTANT -> turns += "Assistant: $text"
            else -> Unit
        }
    }
    return buildString {
        if (system.isNotEmpty()) {
            append(system.joinToString("\n"))
            append("\n\n")
        }
        for (turn in turns) {
            append(turn)
            append('\n')
        }
        append("Assistant:")
    }
}

private val EKV_SUFFIX = Regex("""ekv(\d+)""")

/** Context window encoded in npud model names like `gemma3-1b-it-tensor-g5-ekv4096`; 4096 when absent. */
fun npudContextLength(modelName: String): Int =
    EKV_SUFFIX.find(modelName)?.groupValues?.get(1)?.toIntOrNull() ?: 4096
