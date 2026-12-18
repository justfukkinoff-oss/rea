package tools.rea.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.Locale

data class WorkspaceFile(
    val name: String,
    val size: Long,
    val lastModified: Long,
)

class WorkspaceStore(
    private val context: Context,
    val directory: File,
) {
    fun ensure() {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create the workspace folder.")
        }
    }

    fun list(): List<WorkspaceFile> {
        ensure()
        return (directory.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase(Locale.US) }
            .map { WorkspaceFile(it.name, it.length(), it.lastModified()) }
    }

    fun copyFromUri(uri: Uri): File {
        ensure()
        val displayName = queryDisplayName(uri) ?: "file"
        val size = querySize(uri)
        if (size > 0 && size > directory.usableSpace - MIN_FREE_BYTES) {
            throw IOException("Not enough free space for this file.")
        }
        val target = uniqueFile(sanitizeName(displayName))
        val temp = File(directory, ".import-${System.nanoTime()}.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open the selected file.")
            input.use { source ->
                temp.outputStream().use { sink ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return target
        } catch (error: Exception) {
            temp.delete()
            throw IOException(error.message ?: "Could not copy the file.", error)
        }
    }

    fun remove(name: String): Boolean {
        val file = fileFor(name) ?: return false
        return if (file.exists()) file.delete() else false
    }

    fun absolutePath(name: String): String = File(directory, name).absolutePath

    private fun fileFor(name: String): File? {
        val candidate = File(directory, name).canonicalFile
        val root = directory.canonicalFile
        return if (candidate.parentFile == root) candidate else null
    }

    private fun uniqueFile(safeName: String): File {
        var candidate = File(directory, safeName)
        var index = 1
        while (candidate.exists()) {
            val dot = safeName.lastIndexOf('.')
            val stem = if (dot > 0) safeName.substring(0, dot) else safeName
            val extension = if (dot > 0) safeName.substring(dot) else ""
            candidate = File(directory, "$stem-$index$extension")
            index++
        }
        return candidate
    }

    private fun sanitizeName(raw: String): String {
        var name = raw.substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(Regex("[\\u0000-\\u001F\\u007F]"), "").trim().trim('.', ' ')
        if (name.isEmpty()) name = "file"
        if (name.length > 110) {
            val dot = name.lastIndexOf('.')
            val extension = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
            name = name.substring(0, 110 - extension.length) + extension
        }
        return name
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun querySize(uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    companion object {
        private const val MIN_FREE_BYTES = 16L * 1024 * 1024

        fun formatSize(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val units = arrayOf("KB", "MB", "GB")
            var value = bytes.toDouble() / 1024.0
            var unitIndex = 0
            while (value >= 1024.0 && unitIndex < units.lastIndex) {
                value /= 1024.0
                unitIndex++
            }
            return if (value >= 100.0) {
                String.format(Locale.US, "%.0f %s", value, units[unitIndex])
            } else {
                String.format(Locale.US, "%.1f %s", value, units[unitIndex])
            }
        }
    }
}
