package me.rerere.workspace.termux

import me.rerere.workspace.WorkspaceBackgroundCommand
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/** A command started in the Termux environment with stdout+stderr going to [logFile]. */
internal class TermuxBackgroundCommand(
    private val process: Process,
    private val logFile: File,
    override val logPath: String,
    private val pidFile: File,
    private val environment: TermuxEnvironment,
) : WorkspaceBackgroundCommand {
    override fun waitFor(): Int = process.waitFor()

    override fun outputSize(): Long = logFile.length()

    override fun readOutput(offset: Long, maxBytes: Int): ByteArray {
        if (!logFile.isFile) return ByteArray(0)
        return RandomAccessFile(logFile, "r").use { file ->
            val available = (file.length() - offset).coerceAtLeast(0)
            val buffer = ByteArray(minOf(available, maxBytes.toLong()).toInt())
            file.seek(offset)
            file.readFully(buffer)
            buffer
        }
    }

    /** TERM the whole process group (the command ran under setsid), then force-kill the leader. */
    override fun kill() {
        if (!process.isAlive) return
        killProcessGroup(environment, pidFile, process)
    }
}

/**
 * Stop a command started through the setsid wrapper: TERM its process group (pid from [pidFile]), give it a
 * moment, KILL the group, then make sure the outer process we hold is gone. Falls back to the bare pid when
 * the group signal fails (no setsid available).
 */
internal fun killProcessGroup(environment: TermuxEnvironment, pidFile: File, process: Process) {
    val pid = pidFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
    if (pid != null) {
        signalGroup(environment, pid, "TERM")
        if (!process.waitFor(GROUP_TERM_GRACE_MS, TimeUnit.MILLISECONDS)) {
            signalGroup(environment, pid, "KILL")
        }
    }
    if (!process.waitFor(GROUP_KILL_GRACE_MS, TimeUnit.MILLISECONDS)) {
        process.destroyForcibly()
        process.waitFor(GROUP_KILL_GRACE_MS, TimeUnit.MILLISECONDS)
    }
}

private fun signalGroup(environment: TermuxEnvironment, pid: Long, signal: String) {
    runCatching {
        ProcessBuilder(environment.bash, "-c", "kill -$signal -- -$pid 2>/dev/null || kill -$signal $pid")
            .redirectErrorStream(true)
            .start()
            .waitFor(2, TimeUnit.SECONDS)
    }
}

private const val GROUP_TERM_GRACE_MS = 1_500L
private const val GROUP_KILL_GRACE_MS = 3_000L
