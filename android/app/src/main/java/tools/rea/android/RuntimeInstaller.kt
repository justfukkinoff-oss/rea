package tools.rea.android

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

class RuntimeInstaller(private val context: Context) {
    private val filesDir: File get() = context.filesDir

    val runtimeDir: File get() = File(filesDir, "runtime")
    private val tempDir: File get() = File(filesDir, "runtime.tmp")
    private val markerFile: File get() = File(filesDir, ".runtime-sha256")

    fun isInstalled(): Boolean {
        val marker = try {
            if (markerFile.isFile) markerFile.readText().trim() else null
        } catch (_: IOException) {
            null
        }
        return marker == BuildConfig.RUNTIME_SHA256 &&
            BuildConfig.RUNTIME_SHA256.isNotBlank() &&
            File(runtimeDir, "bridge/bridge.mjs").isFile &&
            File(runtimeDir, "scripts/rea.mjs").isFile
    }

    fun install(onProgress: (Int) -> Unit) {
        if (BuildConfig.RUNTIME_SHA256.isBlank()) {
            throw IOException("This build has no runtime checksum.")
        }
        if (isInstalled()) return
        deleteRecursive(tempDir)
        if (!tempDir.mkdirs()) throw IOException("Could not create the runtime folder.")
        val tempCanonical = tempDir.canonicalFile
        val allowedPrefix = tempCanonical.path + File.separator
        var entries = 0
        var lastReported = 0
        var totalBytes = 0L
        context.assets.open("rea-runtime.zip").use { raw ->
            ZipInputStream(raw.buffered(256 * 1024)).use { zip ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val outFile = File(tempCanonical, entry.name).canonicalFile
                    if (outFile.path != tempCanonical.path && !outFile.path.startsWith(allowedPrefix)) {
                        throw IOException("The runtime archive has an unsafe path.")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { sink ->
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                sink.write(buffer, 0, read)
                                totalBytes += read
                            }
                        }
                    }
                    zip.closeEntry()
                    entries++
                    if (entries - lastReported >= 80) {
                        lastReported = entries
                        onProgress(entries)
                    }
                }
            }
        }
        if (entries == 0 || totalBytes == 0L) {
            deleteRecursive(tempDir)
            throw IOException("The runtime archive is empty.")
        }
        deleteRecursive(runtimeDir)
        if (!tempDir.renameTo(runtimeDir)) {
            tempDir.copyRecursively(runtimeDir, overwrite = true)
            deleteRecursive(tempDir)
        }
        markerFile.writeText(BuildConfig.RUNTIME_SHA256)
        onProgress(entries)
    }

    private fun deleteRecursive(file: File) {
        if (file.exists()) file.deleteRecursively()
    }
}
