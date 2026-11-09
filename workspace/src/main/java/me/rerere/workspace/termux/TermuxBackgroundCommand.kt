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
        val pid = pidFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
        if (pid != null) {
            runCatching {
                ProcessBuilder(environment.bash, "-c", "kill -TERM -- -$pid 2>/dev/null || kill -TERM $pid")
                    .redirectErrorStream(true)
                    .start()
                    .waitFor(2, TimeUnit.SECONDS)
            }
        }
        if (!process.waitFor(TERMINATE_GRACE_MS, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(TERMINATE_GRACE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private companion object {
        const val TERMINATE_GRACE_MS = 3_000L
    }
}
