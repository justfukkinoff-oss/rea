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
    private val prootBinary: File,
    private val prootLoader: File,
    private val rootfsDir: File,
    private val runtimeDir: File,
    private val workspaceDir: File,
    private val cacheDir: File,
    private val filesDir: File,
    private val resolvConf: File,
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
            if (!prootBinary.isFile || !prootLoader.isFile) {
                throw IOException("The Linux runtime launcher is missing from this build.")
            }
            if (!File(rootfsDir, "opt/rea/node/bin/node").isFile ||
                !File(rootfsDir, "usr/lib/jvm/java-17-openjdk-arm64/bin/java").isFile ||
                !File(rootfsDir, "usr/local/bin/apktool").isFile
            ) {
                throw IOException("The Linux workspace is missing. Reinstall the app.")
            }
            val bridge = File(runtimeDir, "bridge/bridge.mjs")
            if (!bridge.isFile) {
                throw IOException("The REA bridge is missing. Reinstall the app.")
            }
            val nativeDir = prootBinary.parentFile?.absolutePath ?: filesDir.absolutePath
            val appDataDir = filesDir.parentFile?.absoluteFile ?: filesDir.absoluteFile
            File(rootfsDir, appDataDir.path.trimStart('/')).mkdirs()
            if (!resolvConf.isFile) {
                resolvConf.parentFile?.mkdirs()
                resolvConf.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
            }
            val prootTmpDir = File(cacheDir, "proot").apply { mkdirs() }
            val workspace = workspaceDir.apply { mkdirs() }
            val guestEnv = listOf(
                "HOME=/root",
                "LANG=C.UTF-8",
                "LC_ALL=C.UTF-8",
                "TMPDIR=/tmp",
                "PATH=/opt/rea/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64",
                "REA_JADX_MCP_JAR=/opt/rea/android/jadx-headless-mcp-0.8.0-all.jar",
                "REA_APKTOOL_COMMAND=/usr/local/bin/apktool",
                "REA_SIGROK_COMMAND=/usr/bin/sigrok-cli",
                "SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt",
                "NODE_OPTIONS=--max-old-space-size=768",
                "NODE_NO_WARNINGS=1",
                "DO_NOT_TRACK=1",
                "TURBO_TELEMETRY_DISABLED=1",
            )
            val command = mutableListOf(
                prootBinary.absolutePath,
                "--kill-on-exit",
                "--link2symlink",
                "--change-id=0:0",
                "-L",
                "--rootfs=${rootfsDir.absolutePath}",
                "--cwd=${workspace.absolutePath}",
                "--bind=/dev",
                "--bind=/proc",
                "--bind=/sys",
                "--bind=${appDataDir.absolutePath}:${appDataDir.absolutePath}",
                "--bind=${resolvConf.absolutePath}:/etc/resolv.conf",
                "/usr/bin/env",
                "-i",
            )
            command.addAll(guestEnv)
            command.addAll(
                listOf(
                    "/opt/rea/node/bin/node",
                    bridge.absolutePath,
                    "--runtime-dir",
                    runtimeDir.absolutePath,
                    "--workspace-dir",
                    workspace.absolutePath,
                ),
            )
            val builder = ProcessBuilder(command)
            builder.directory(runtimeDir)
            val environment = builder.environment()
            environment["PATH"] = "/system/bin:/vendor/bin:$nativeDir"
            environment["LD_LIBRARY_PATH"] = nativeDir
            environment["PROOT_LOADER"] = prootLoader.absolutePath
            environment["PROOT_TMP_DIR"] = prootTmpDir.absolutePath
            environment["HOME"] = filesDir.absolutePath
            environment["TMPDIR"] = prootTmpDir.absolutePath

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
