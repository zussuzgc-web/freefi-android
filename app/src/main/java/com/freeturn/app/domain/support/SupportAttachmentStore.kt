package com.freeturn.app.domain.support

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class SupportAttachmentStore(context: Context) {

    sealed interface CopyResult {
        data class Ok(val file: File, val name: String, val mime: String, val size: Long) : CopyResult
        data object TooLarge : CopyResult
        data object Unreadable : CopyResult
    }

    companion object {
        const val MAX_BYTES = 25L * 1024 * 1024

        internal fun boundedCopy(input: InputStream, output: OutputStream, limit: Long): Long? {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return total
                if (total + read > limit) return null
                output.write(buffer, 0, read)
                total += read
            }
        }

        internal fun sanitizeName(raw: String?): String {
            val clean = raw.orEmpty()
                .replace('/', '_')
                .replace('\\', '_')
                .replace('\r', '_')
                .replace('\n', '_')
                .trim()
                .take(120)
            return clean.ifBlank { "attachment" }
        }
    }

    private val appContext = context.applicationContext

    private fun dir(): File = File(appContext.cacheDir, "support-uploads")

    suspend fun copy(uri: Uri): CopyResult = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val input = try {
            resolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        } ?: return@withContext CopyResult.Unreadable

        input.use { stream ->
            val name = displayName(uri)
            val mime = try {
                resolver.getType(uri)
            } catch (_: Exception) {
                null
            }?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            val outDir = dir()
            if (!outDir.isDirectory && !outDir.mkdirs()) return@withContext CopyResult.Unreadable
            val target = File(outDir, UUID.randomUUID().toString())
            try {
                val size = FileOutputStream(target).use { output ->
                    boundedCopy(stream, output, MAX_BYTES)
                }
                if (size == null) {
                    target.delete()
                    return@withContext CopyResult.TooLarge
                }
                if (size == 0L) {
                    target.delete()
                    return@withContext CopyResult.Unreadable
                }
                CopyResult.Ok(target, name, mime, size)
            } catch (_: Exception) {
                target.delete()
                CopyResult.Unreadable
            }
        }
    }

    fun delete(file: File) {
        file.delete()
    }

    fun saveDownloaded(name: String, bytes: ByteArray): File {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw IllegalArgumentException("bad_attachment_size")
        val outDir = File(appContext.cacheDir, "support-downloads")
        if (!outDir.isDirectory && !outDir.mkdirs()) throw IllegalStateException("no_cache_dir")
        val target = File(outDir, "${UUID.randomUUID()}-${sanitizeName(name)}")
        FileOutputStream(target).use { it.write(bytes) }
        return target
    }

    private fun displayName(uri: Uri): String {
        val fromColumn = try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
        val fromDocument = if (fromColumn.isNullOrBlank() && DocumentsContract.isDocumentUri(appContext, uri)) {
            runCatching { DocumentsContract.getDocumentId(uri) }
                .getOrNull()
                ?.substringAfterLast(':')
        } else null
        return sanitizeName(fromColumn ?: fromDocument ?: uri.lastPathSegment)
    }
}
