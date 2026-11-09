package me.rerere.workspace.termux

import me.rerere.workspace.WorkspaceBackend
import me.rerere.workspace.WorkspaceBackgroundCommand
import me.rerere.workspace.WorkspaceCommandResult
import me.rerere.workspace.WorkspaceConfig
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceFileSystem
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceStorageArea
import me.rerere.workspace.WorkspaceTerminalLaunch
import me.rerere.workspace.readResult
import me.rerere.workspace.shellQuote
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Workspace that runs inside the phone's Termux environment. No rootfs: files are plain
 * files under `$HOME/plenum/<root>`, commands run through Termux's bash, and the LINUX
 * area is the real device root as the app's UID sees it.
 */
class TermuxWorkspaceBackend(
    private val root: String,
    private val environment: TermuxEnvironment = TermuxEnvironment(),
    private val config: WorkspaceConfig = WorkspaceConfig(),
) : WorkspaceBackend {
    private val fileSystem = WorkspaceFileSystem(config)
    private val workspaceDir: File = workspaceDir(environment, root)

    override val layout: WorkspaceLayout = layoutOf(environment, root)

    override fun shell(): String = environment.bash

    private fun areaRoot(area: WorkspaceStorageArea): File = when (area) {
        WorkspaceStorageArea.FILES -> workspaceDir.also { it.mkdirs() }
        WorkspaceStorageArea.LINUX -> File("/")
    }

    override fun listFiles(area: WorkspaceStorageArea, path: String): List<WorkspaceFileEntry> =
        fileSystem.list(areaRoot(area), path)

    override fun readText(path: String): String = fileSystem.readText(areaRoot(WorkspaceStorageArea.FILES), path)

    override fun writeText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry =
        fileSystem.writeText(areaRoot(WorkspaceStorageArea.FILES), path, text, overwrite)

    override fun importFile(
        area: WorkspaceStorageArea,
        destinationPath: String,
        fileName: String,
        inputStream: InputStream,
    ): WorkspaceFileEntry {
        val target = if (destinationPath.isBlank()) fileName else "$destinationPath/$fileName"
        return fileSystem.importBytes(areaRoot(area), target, inputStream)
    }

    override fun fileSize(area: WorkspaceStorageArea, path: String): Long {
        val file = fileSystem.resolve(areaRoot(area), path)
        require(file.isFile) { "Path is not a file: $path" }
        return file.length()
    }

    override fun exportFile(area: WorkspaceStorageArea, path: String, outputStream: OutputStream) {
        val file = fileSystem.resolve(areaRoot(area), path)
        require(file.isFile) { "Path is not a file: $path" }
        file.inputStream().use { it.copyTo(outputStream) }
    }

    override fun deleteFile(area: WorkspaceStorageArea, path: String, recursive: Boolean): Boolean {
        require(path.isNotBlank() && path != ".") { "Refusing to delete workspace root" }
        return fileSystem.delete(areaRoot(area), path, recursive)
    }

    override fun absoluteFileSize(path: String): Long {
        val file = File(path)
        require(file.isFile) { "Path is not a file: $path" }
        return file.length()
    }

    override fun exportAbsoluteFile(path: String, outputStream: OutputStream) {
        val file = File(path)
        require(file.isFile) { "Path is not a file: $path" }
        file.inputStream().use { it.copyTo(outputStream) }
    }

    override fun writeAbsoluteText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= config.maxWriteBytes) { "Content is too large to write: ${bytes.size} bytes" }
        val file = File(path)
        require(!file.exists() || overwrite) { "File already exists: $path" }
        require(!file.exists() || file.isFile) { "Path is not a file: $path" }
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return WorkspaceFileEntry(
            path = file.path,
            name = file.name,
            isDirectory = false,
            sizeBytes = file.length(),
            updatedAt = file.lastModified(),
        )
    }

    override fun localFile(area: WorkspaceStorageArea, path: String): File = fileSystem.resolve(areaRoot(area), path)

    override fun localAbsoluteFile(path: String): File = File(path)

    override fun executeCommand(
        command: String,
        cwd: String,
        timeoutMillis: Long,
        stdin: ByteArray?,
    ): WorkspaceCommandResult {
        require(command.isNotBlank()) { "Command is required" }
        blockedTermuxCommandReason(command)?.let { reason ->
            return WorkspaceCommandResult(exitCode = BLOCKED_EXIT_CODE, stdout = "", stderr = reason)
        }
        val workingDir = fileSystem.resolve(areaRoot(WorkspaceStorageArea.FILES), cwd)
        require(workingDir.isDirectory) { "Working directory does not exist: $cwd" }
        // Same setsid wrapper as background commands: the inner login shell is a session leader whose pid is in
        // pidFile, so a timeout or cancel kills the whole tree (a bare destroyForcibly() would orphan `sleep`,
        // dev servers etc. - on the real device, as the system UID, forever).
        val pidDir = File("${environment.prefix}/tmp/plenum-fg").also { it.mkdirs() }
        val pidFile = File(pidDir, "${UUID.randomUUID()}.pid")
        val process = ProcessBuilder(environment.bash, "-c", trackedLoginShell(command, pidFile))
            .directory(workingDir)
            .redirectErrorStream(false)
            .also { it.environment().clear(); it.environment().putAll(environment.env()) }
            .start()
        try {
            return process.readResult(timeoutMillis, stdin) { killProcessGroup(environment, pidFile, this) }
        } finally {
            pidFile.delete()
        }
    }

    /**
     * `setsid -w bash -c 'echo $$ > pidFile; exec bash -lc <command>'`: the inner shell records its own pid, then
     * becomes the command. Under `setsid -w` it is a session/group leader, so `kill -- -pid` reaches the whole tree;
     * `-w` keeps the outer process alive until the command exits so exit status and pipes still work. Without
     * util-linux (no setsid) the command runs in our group and kills target the pid alone.
     */
    private fun trackedLoginShell(command: String, pidFile: File): String {
        val inner = "echo \$\$ > ${pidFile.path.shellQuote()}; exec ${environment.bash} -lc ${command.shellQuote()}"
        return "if command -v setsid >/dev/null 2>&1; then exec setsid -w ${environment.bash} -c ${inner.shellQuote()}; " +
            "else exec ${environment.bash} -c ${inner.shellQuote()}; fi"
    }

    override fun startBackgroundCommand(command: String, cwd: String, id: String): WorkspaceBackgroundCommand {
        require(command.isNotBlank()) { "Command is required" }
        blockedTermuxCommandReason(command)?.let { reason -> throw IllegalArgumentException(reason) }
        val workingDir = fileSystem.resolve(areaRoot(WorkspaceStorageArea.FILES), cwd)
        require(workingDir.isDirectory) { "Working directory does not exist: $cwd" }
        val logDir = File("${environment.prefix}/tmp/plenum-bg").also { it.mkdirs() }
        val logFile = File(logDir, "$id.log").also { it.writeBytes(ByteArray(0)) }
        val pidFile = File(logDir, "$id.pid").also { it.delete() }
        val process = ProcessBuilder(environment.bash, "-c", trackedLoginShell(command, pidFile))
            .directory(workingDir)
            .redirectErrorStream(true)
            .redirectOutput(logFile)
            .also { it.environment().clear(); it.environment().putAll(environment.env()) }
            .start()
        process.outputStream.close()
        return TermuxBackgroundCommand(process, logFile, logFile.path, pidFile, environment)
    }

    /** Interactive terminal: a Termux bash login shell in the workspace directory. */
    fun terminalLaunch(): WorkspaceTerminalLaunch = WorkspaceTerminalLaunch(
        executable = environment.bash,
        cwd = workspaceDir.also { it.mkdirs() }.path,
        args = listOf("-l"),
        env = environment.env().map { (k, v) -> "$k=$v" },
    )

    companion object {
        /** Exit code reported for commands refused by [blockedTermuxCommandReason]. */
        const val BLOCKED_EXIT_CODE = 126

        fun workspaceDir(environment: TermuxEnvironment, root: String): File = File(environment.home, "plenum/$root")

        fun layoutOf(environment: TermuxEnvironment, root: String): WorkspaceLayout {
            val dir = workspaceDir(environment, root).path
            // Termux home is deliberately NOT approval-free: ~/.bashrc, ~/.profile, ~/.termux/boot/* and
            // ~/.ssh run on the next login shell / boot, which would let an unapproved write bypass the
            // workspace_shell approval gate. Writes there go through the normal approval prompt.
            return WorkspaceLayout(
                workspaceDir = dir,
                writableRoots = listOf(dir, "${environment.prefix}/tmp"),
            )
        }
    }
}
