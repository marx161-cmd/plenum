package me.rerere.ai.provider.providers.npud

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStream

/** One model npud can serve; [kind] is the npud.conf section (`llm`, `embed`, ...). */
data class NpudModel(val kind: String, val name: String)

class NpudException(message: String) : Exception(message)

/** The transport under [NpudClient]; injectable so the protocol is unit-testable without a Unix socket. */
interface NpudConnection : Closeable {
    val input: BufferedReader
    val output: OutputStream
    var timeoutMs: Int
}

/** Real transport: `android.net.LocalSocket` on a filesystem path (the app shares Termux's UID, so `$PREFIX/tmp` is ours). */
fun localSocketConnection(socketPath: String): NpudConnection {
    val socket = LocalSocket()
    socket.soTimeout = CONNECT_TIMEOUT_MS
    socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
    return object : NpudConnection {
        override val input: BufferedReader = BufferedReader(InputStreamReader(socket.inputStream))
        override val output: OutputStream = socket.outputStream
        override var timeoutMs: Int
            get() = socket.soTimeout
            set(value) {
                socket.soTimeout = value
            }

        override fun close() = socket.close()
    }
}

private const val CONNECT_TIMEOUT_MS = 15_000

/**
 * Client for npud, the resident NPU model daemon on the phone (ported from the old Plenum).
 * Line protocol: `LIST` -> `<kind> <name>` lines then `END`; `GEN <kind> <model> <payload>` -> `BEGIN` ... `END`;
 * errors are `ERR <msg>`. `GEN` is not streaming: the whole body arrives at once. There is deliberately no
 * in-process fallback: a broken npud path must surface as an error, not silently degrade.
 */
class NpudClient(
    private val socketPath: String,
    private val connect: (String) -> NpudConnection = ::localSocketConnection,
) {
    /** True when the daemon is up and accepting connections. */
    fun isAvailable(): Boolean = try {
        connect(socketPath).close()
        true
    } catch (_: Exception) {
        false
    }

    /** npud rescans its model directory on every call. */
    fun list(): List<NpudModel> = request("LIST") { reader ->
        val out = mutableListOf<NpudModel>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line == "END") break
            if (line.startsWith("ERR ")) throw NpudException(line.removePrefix("ERR "))
            val parts = line.split(' ', limit = 2)
            if (parts.size == 2) out.add(NpudModel(parts[0], parts[1]))
        }
        out
    }

    /** One request against a model; [payload] goes to the worker verbatim (newlines escaped, npud is line-oriented). */
    fun generate(kind: String, model: String, payload: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): String =
        request("GEN $kind $model $payload", timeoutMs) { reader ->
            val body = StringBuilder()
            var started = false
            while (true) {
                val line = reader.readLine() ?: throw NpudException("connection closed mid-response")
                when {
                    line.startsWith("ERR ") -> throw NpudException(line.removePrefix("ERR "))
                    line == "BEGIN" -> started = true
                    line == "END" -> return@request body.toString()
                    started -> {
                        if (body.isNotEmpty()) body.append('\n')
                        body.append(line)
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            body.toString()
        }

    private fun <T> request(command: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS, parse: (BufferedReader) -> T): T {
        val connection = try {
            connect(socketPath)
        } catch (e: Exception) {
            throw NpudException(
                "npud is not reachable at $socketPath (${e.message}). Is the daemon running? Check \$PREFIX/tmp/npud.log",
            )
        }
        return connection.use { c ->
            c.timeoutMs = timeoutMs
            c.output.write((command.replace("\n", "\\n") + "\n").toByteArray())
            c.output.flush()
            parse(c.input)
        }
    }

    companion object {
        /** Cold start has to load the model; be generous rather than flap. */
        const val DEFAULT_TIMEOUT_MS = 180_000
        const val KIND_LLM = "llm"
    }
}
