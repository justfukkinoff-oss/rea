package tools.rea.android

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

class ReaEngine(
    private val nodeBinary: File,
    private val runtimeDir: File,
    private val workspaceDir: File,
    private val cacheDir: File,
    private val filesDir: File,
    private val listener: Listener,
) {
    enum class State {
        STOPPED,
        STARTING,
        READY,
        FAILED,
    }

    interface Listener {
        fun onEvent(event: JSONObject)
        fun onState(state: State, message: String?)
    }

    @Volatile
    var state: State = State.STOPPED
        private set

    val isReady: Boolean
        get() = state == State.READY

    private val writeLock = Any()
    private val tailLock = Any()
    private val stderrTail = ArrayDeque<String>()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var stopping = false
    private var failureReported = false

    fun start() {
        synchronized(this) {
            if (state == State.STARTING || state == State.READY) return
            state = State.STARTING
            stopping = false
            failureReported = false
        }
        Thread({ runProcess() }, "rea-engine").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopping = true
        try {
            writer?.close()
        } catch (_: IOException) {
        }
        process?.destroy()
        state = State.STOPPED
    }

    fun send(command: JSONObject): Boolean {
        val target = writer ?: return false
        synchronized(writeLock) {
            return try {
                target.write(command.toString())
                target.newLine()
                target.flush()
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    private fun runProcess() {
        var fatalMessage: String? = null
        try {
            if (!nodeBinary.isFile) {
                throw IOException("The Node runtime library is missing from this build.")
            }
            val bridge = File(runtimeDir, "bridge/bridge.mjs")
            if (!bridge.isFile) {
                throw IOException("The REA bridge is missing. Reinstall the app.")
            }
            val nativeDir = nodeBinary.parentFile?.absolutePath ?: filesDir.absolutePath
            val builder = ProcessBuilder(
                nodeBinary.absolutePath,
                bridge.absolutePath,
                "--runtime-dir",
                runtimeDir.absolutePath,
                "--workspace-dir",
                workspaceDir.absolutePath,
            )
            builder.directory(runtimeDir)
            val environment = builder.environment()
            environment["PATH"] = "/system/bin:/vendor/bin:$nativeDir"
            environment["LD_LIBRARY_PATH"] = nativeDir
            environment["HOME"] = filesDir.absolutePath
            environment["TMPDIR"] = cacheDir.absolutePath
            environment["SSL_CERT_FILE"] = File(runtimeDir, "certs/cert.pem").absolutePath
            environment["NODE_OPTIONS"] = "--max-old-space-size=768"
            environment["NODE_NO_WARNINGS"] = "1"
            environment["REA_ANDROID"] = "1"
            environment["LANG"] = "C.UTF-8"
            environment["TURBO_TELEMETRY_DISABLED"] = "1"
            environment["DO_NOT_TRACK"] = "1"

            val started = builder.start()
            process = started
            writer = BufferedWriter(OutputStreamWriter(started.outputStream, Charsets.UTF_8))
            if (stopping) {
                started.destroy()
                return
            }
            val stderrThread = Thread({ readStderr(started) }, "rea-engine-stderr").apply {
                isDaemon = true
                start()
            }
            BufferedReader(InputStreamReader(started.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val event = try {
                        JSONObject(line)
                    } catch (_: Exception) {
                        continue
                    }
                    val type = event.optString("type")
                    if (type == "fatal") {
                        fatalMessage = event.optString("message", "The REA engine stopped unexpectedly.")
                        break
                    }
                    listener.onEvent(event)
                    if (type == "ready" && !stopping && state == State.STARTING) {
                        state = State.READY
                        listener.onState(State.READY, null)
                    }
                }
            }
            try {
                if (!started.waitFor(2, TimeUnit.SECONDS)) started.destroy()
            } catch (_: InterruptedException) {
                started.destroy()
            }
            stderrThread.join(400)
        } catch (error: Exception) {
            if (!stopping) {
                fatalMessage = fatalMessage ?: ("REA could not start on this phone. ${error.message ?: "Unknown error."}")
            }
        }
        if (stopping) {
            state = State.STOPPED
            return
        }
        reportFailure(fatalMessage ?: "The REA engine stopped unexpectedly.")
    }

    private fun readStderr(process: Process) {
        try {
            BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    synchronized(tailLock) {
                        stderrTail.addLast(line.take(400))
                        while (stderrTail.size > TAIL_LINES) stderrTail.removeFirst()
                    }
                }
            }
        } catch (_: IOException) {
        }
    }

    private fun reportFailure(baseMessage: String) {
        synchronized(this) {
            if (failureReported || stopping) return
            failureReported = true
            state = State.FAILED
        }
        val tail = synchronized(tailLock) { stderrTail.joinToString("\n") }
        val message = if (tail.isBlank()) baseMessage else "$baseMessage\n\nEngine log:\n$tail"
        listener.onState(State.FAILED, message)
    }

    companion object {
        private const val TAIL_LINES = 8
    }
}
