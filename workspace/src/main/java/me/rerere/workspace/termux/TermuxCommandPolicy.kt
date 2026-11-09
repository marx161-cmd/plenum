package me.rerere.workspace.termux

/**
 * Commands the Termux workspace refuses to run. Ported verbatim from the old Plenum
 * `TermuxSandboxManager` (root shell always disabled): the AI already runs as the
 * system UID with Termux's full environment, so this only blocks escalation and
 * bricking, not ordinary data loss — `workspace_shell` keeps its approval gate for that.
 */
private val ROOT_ESCALATION = Regex("""(^|[;&|(){}\s])(sudo\s+su|sudo|su|tsu|magisk)(\s|[;&|()]|$)""")
private val DESTRUCTIVE_SYSTEM = Regex("""(^|[;&|(){}\s])(reboot|shutdown|fastboot|flash_image)(\s|[;&|()]|$)""")
private val BLOCK_DEVICE_WRITE =
    Regex("""(^|[;&|(){}\s])(mkfs(\.[A-Za-z0-9_+-]+)?(\s|[;&|()]|$)|dd\s+[^;&|]*\b(if|of)=/dev/block\S*)""")

/** Returns the reason a command is blocked, or null when it may run. */
fun blockedTermuxCommandReason(command: String): String? {
    val normalized = command.replace('\n', ' ').replace('\r', ' ').trim()
    return when {
        ROOT_ESCALATION.containsMatchIn(normalized) ->
            "Root escalation is blocked in the Termux workspace."
        DESTRUCTIVE_SYSTEM.containsMatchIn(normalized) ->
            "System power/bootloader commands are blocked in the Termux workspace."
        BLOCK_DEVICE_WRITE.containsMatchIn(normalized) ->
            "Block-device formatting or raw block-device dd commands are blocked in the Termux workspace."
        else -> null
    }
}
