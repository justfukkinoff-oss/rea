package tools.rea.android

import android.content.Context
import android.system.ErrnoException
import android.system.Os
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
            File(runtimeDir, "scripts/rea.mjs").isFile &&
            File(runtimeDir, "rootfs/opt/rea/node/bin/node").isFile &&
            File(runtimeDir, "rootfs/usr/lib/jvm/java-17-openjdk-arm64/bin/java").isFile &&
            File(runtimeDir, "rootfs/usr/local/bin/apktool").isFile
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
                    val name = entry.name
                    val outFile = File(tempCanonical, name).canonicalFile
                    if (outFile.path != tempCanonical.path && !outFile.path.startsWith(allowedPrefix)) {
                        throw IOException("The runtime archive has an unsafe path.")
                    }
                    val inRootfs = name == "rootfs" || name.startsWith("rootfs/")
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                        if (inRootfs) chmod(outFile, 0x1ED)
                    } else {
                        outFile.parentFile?.mkdirs()
                        if (name.startsWith("rootfs/")) {
                            outFile.parentFile?.let { parent -> chmod(parent, 0x1ED) }
                            chmod(File(tempCanonical, "rootfs"), 0x1ED)
                        }
                        FileOutputStream(outFile).use { sink ->
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                sink.write(buffer, 0, read)
                                totalBytes += read
                            }
                        }
                        if (inRootfs) chmod(outFile, 0x1ED)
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
        applySymlinks(File(tempCanonical, "rootfs"), File(tempCanonical, "rootfs-symlinks.tsv"))
        deleteRecursive(runtimeDir)
        if (!tempDir.renameTo(runtimeDir)) {
            tempDir.copyRecursively(runtimeDir, overwrite = true)
            deleteRecursive(tempDir)
        }
        markerFile.writeText(BuildConfig.RUNTIME_SHA256)
        onProgress(entries)
    }

    private fun chmod(file: File, mode: Int) {
        try {
            Os.chmod(file.path, mode)
        } catch (_: ErrnoException) {
        }
    }

    private fun applySymlinks(rootfs: File, manifest: File) {
        if (!manifest.isFile) {
            throw IOException("The runtime archive is missing its workspace link map.")
        }
        val rootfsCanonical = rootfs.canonicalFile
        val prefix = rootfsCanonical.path + File.separator
        var applied = 0
        for (line in manifest.readLines(Charsets.UTF_8)) {
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab != line.lastIndexOf('\t')) {
                throw IOException("The runtime archive has an invalid workspace link.")
            }
            val relativePath = line.substring(0, tab)
            val target = line.substring(tab + 1)
            if (relativePath.startsWith("/") ||
                relativePath.contains('\\') ||
                relativePath.contains('\u0000') ||
                target.isEmpty() ||
                target.contains('\u0000') ||
                target.contains('\n') ||
                target.contains('\r') ||
                target.contains('\t')
            ) {
                throw IOException("The runtime archive has an unsafe workspace link.")
            }
            val segments = relativePath.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
                throw IOException("The runtime archive has an unsafe workspace link.")
            }
            val linkFile = File(rootfsCanonical, relativePath).canonicalFile
            if (!linkFile.path.startsWith(prefix)) {
                throw IOException("The runtime archive has an unsafe workspace link.")
            }
            linkFile.parentFile?.mkdirs()
            try {
                Os.symlink(target, linkFile.absolutePath)
            } catch (error: ErrnoException) {
                throw IOException("Could not restore a workspace link: $relativePath", error)
            }
            applied++
        }
        if (applied == 0) {
            throw IOException("The runtime archive has no workspace links.")
        }
        manifest.delete()
    }

    private fun deleteRecursive(file: File) {
        if (file.exists()) file.deleteRecursively()
    }
}
