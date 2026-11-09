package me.rerere.rikkahub.ui.pages.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import java.util.concurrent.TimeUnit

data class CommandOutcome(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
    val error: String get() = (stderr.ifBlank { stdout }).trim().ifEmpty { "exit code $exitCode" }
}

/** scp/ssh helpers for moving files between the phone and comrade's drop folder; arg builders are pure. */
object RemoteFileTransfer {
    // -O: the phone's OpenSSH 10.6 scp defaults to SFTP, which never runs the remote path through a shell,
    // so our shell quoting arrived as literal quotes ("dest open 'drop/x': No such file"). Legacy protocol fixes it.
    private val SCP_OPTS = listOf("-O", "-q", "-o", "StrictHostKeyChecking=accept-new", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10")
    private val SAFE_CHAR = Regex("""[^A-Za-z0-9._-]""")

    fun mkdirArgs(s: RemoteTerminalSettings, dropDir: String): List<String> =
        RemoteCommands.sshBaseArgs(s) + listOf("--", "mkdir -p ${RemoteCommands.quoteRemotePath(dropDir)}")

    /** scp hands the remote path to the remote shell too, hence the same quoting. */
    fun uploadArgs(s: RemoteTerminalSettings, localPath: String, remoteName: String, dropDir: String): List<String> =
        SCP_OPTS + listOf(localPath, "${s.user}@${s.host}:${RemoteCommands.quoteRemotePath(remoteDropPath(dropDir, remoteName))}")

    fun remoteDropPath(dropDir: String, remoteName: String): String = dropDir.trimEnd('/') + "/" + remoteName

    /** `stat -c '%s %F'` -> "<bytes> <type>" on comrade. */
    fun statArgs(s: RemoteTerminalSettings, remotePath: String): List<String> =
        RemoteCommands.sshBaseArgs(s) + listOf("--", "stat -L -c '%s %F' ${RemoteCommands.quoteRemotePath(remotePath)}")

    fun downloadArgs(s: RemoteTerminalSettings, remotePath: String, localPath: String): List<String> =
        // -T: the legacy protocol's strict filename check rejects the shell-quoted source name
        SCP_OPTS + listOf("-T", "${s.user}@${s.host}:${RemoteCommands.quoteRemotePath(remotePath)}", localPath)

    const val MAX_DOWNLOAD_BYTES: Long = 64L * 1024 * 1024

    /**
     * Fetch [remotePath] into `cacheDir/remote-view/<basename>`: stat first (must be a regular file under
     * [MAX_DOWNLOAD_BYTES]), then scp. Failures carry the remote tool's own message.
     */
    suspend fun download(
        s: RemoteTerminalSettings,
        remotePath: String,
        cacheDir: java.io.File,
        runner: suspend (executable: String, args: List<String>) -> CommandOutcome = { exe, args -> run(exe, args) },
    ): Result<java.io.File> = runCatching {
        val stat = runner(RemoteCommands.SSH, statArgs(s, remotePath))
        if (!stat.ok) error(stat.error)
        val parts = stat.stdout.trim().split(" ", limit = 2)
        val size = parts.getOrNull(0)?.toLongOrNull() ?: error("unexpected stat output: ${stat.stdout.trim()}")
        val type = parts.getOrNull(1).orEmpty()
        if (!type.startsWith("regular")) error("not a regular file ($type)")
        if (size > MAX_DOWNLOAD_BYTES) error("file is ${size / (1024 * 1024)} MB, limit 64 MB")
        val dir = java.io.File(cacheDir, "remote-view").also { it.mkdirs() }
        val local = java.io.File(dir, remotePath.substringAfterLast('/').ifEmpty { "file" })
        val scp = runner(RemoteCommands.SCP, downloadArgs(s, remotePath, local.path))
        if (!scp.ok) error(scp.error)
        local
    }

    /** A file name comrade's shell and the TUI can take without quoting; extension from the mime when missing. */
    fun safeRemoteName(displayName: String?, mime: String?): String {
        val base = displayName.orEmpty().trim().replace(SAFE_CHAR, "_").trim('_', '.')
        val name = base.ifEmpty { "upload-${System.currentTimeMillis() / 1000}" }
        if (name.contains('.')) return name
        val ext = mime?.let { EXT_BY_MIME[it.lowercase()] }
        return if (ext != null) "$name.$ext" else name
    }

    /** Run a Termux binary with Termux's env; never throws, [timeoutMs] kills it. */
    suspend fun run(executable: String, args: List<String>, timeoutMs: Long = 120_000): CommandOutcome =
        withContext(Dispatchers.IO) {
            runCatching {
                val builder = ProcessBuilder(listOf(executable) + args)
                builder.environment().clear()
                RemoteCommands.childEnv().forEach { kv ->
                    val (k, v) = kv.split("=", limit = 2)
                    builder.environment()[k] = v
                }
                val process = builder.start()
                process.outputStream.close()
                val stdout = StringBuilder()
                val stderr = StringBuilder()
                val outThread = Thread { stdout.append(process.inputStream.bufferedReader().readText()) }.apply { start() }
                val errThread = Thread { stderr.append(process.errorStream.bufferedReader().readText()) }.apply { start() }
                if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    outThread.join(1_000); errThread.join(1_000)
                    return@runCatching CommandOutcome(-1, stdout.toString(), "timed out after ${timeoutMs / 1000} s")
                }
                outThread.join(2_000); errThread.join(2_000)
                CommandOutcome(process.exitValue(), stdout.toString(), stderr.toString())
            }.getOrElse { CommandOutcome(-1, "", it.message ?: it.toString()) }
        }

    private val EXT_BY_MIME = mapOf(
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif", "image/heic" to "heic",
        "video/mp4" to "mp4", "audio/mpeg" to "mp3", "audio/ogg" to "ogg", "application/pdf" to "pdf",
        "text/plain" to "txt", "text/markdown" to "md", "application/json" to "json", "application/zip" to "zip",
    )
}
