package com.freeturn.app.domain.wallpaper

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Фоны главного экрана: два слота по состоянию VPN (выключен / включён).
 * Файлы живут в приватном каталоге приложения; флага в DataStore не нужно -
 * наличие файла = слот задан. Если своего слота нет - берём соседний.
 * Для совместимости со старыми версиями (4 слота: × день/ночь) при отсутствии
 * новых файлов подхватываем старые.
 */
object WallpaperStore {

    /** Лимит файла фона: видео бывают больше фото, берём с запасом. */
    const val MAX_BYTES = 150L * 1024 * 1024

    /** Старые слоты (вкл/выкл × день/ночь) - только для отката. */
    private val LEGACY_ON = listOf("on_day", "on_night")
    private val LEGACY_OFF = listOf("off_day", "off_night")

    fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "background")

    /** Файл слота по состоянию VPN; существует ли - проверяет вызывающий. */
    fun file(context: Context, vpnActive: Boolean): File =
        File(dir(context), if (vpnActive) "on" else "off")

    private fun legacyFile(context: Context, vpnActive: Boolean): File? {
        for (name in if (vpnActive) LEGACY_ON else LEGACY_OFF) {
            val f = File(dir(context), name)
            if (f.isFile && f.length() > 0) return f
        }
        return null
    }

    /** Новейший random_* файл (случайный режим пишет в файлы с таким префиксом). */
    private fun randomFiles(context: Context): List<File> =
        dir(context)
            .listFiles { f -> f.isFile && f.name.startsWith("random_") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** Последний выбранный документ: чтобы «случайно» не выпал тот же файл. */
    @Volatile private var lastPickedDocId: String? = null

    /**
     * Активный файл: случайный режим (preferRandom) - новейший random_*;
     * иначе свой слот VPN, затем соседний слот, старые слоты; null = фона нет.
     */
    fun activeFile(context: Context, vpnActive: Boolean, preferRandom: Boolean = false): File? {
        if (preferRandom) randomFiles(context).firstOrNull()?.let { return it }
        file(context, vpnActive).takeIf { it.isFile && it.length() > 0 }?.let { return it }
        file(context, !vpnActive).takeIf { it.isFile && it.length() > 0 }?.let { return it }
        legacyFile(context, vpnActive)?.let { return it }
        legacyFile(context, !vpnActive)?.let { return it }
        if (vpnActive) return null
        return randomFiles(context).firstOrNull()
    }

    fun exists(context: Context, vpnActive: Boolean): Boolean =
        file(context, vpnActive).isFile && file(context, vpnActive).length() > 0

    /** Копирование выбранного файла в слот (атомарно). */
    suspend fun set(
        context: Context,
        uri: Uri,
        vpnActive: Boolean
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext false
            if (bytes.isEmpty() || bytes.size > MAX_BYTES) return@withContext false
            val out = file(context, vpnActive)
            out.parentFile?.mkdirs() ?: return@withContext false
            val tmp = File(out.parentFile, "." + out.name + ".tmp")
            tmp.writeBytes(bytes)
            if (out.isFile) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return@withContext false
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Убрать все обои. */
    fun clearAll(context: Context) {
        dir(context).deleteRecursively()
    }

    /**
     * Случайное фото/GIF из папки (tree URI): выбрать документ, скопировать в
     * файл random_<время>. true = файл обновлён, false = папка пуста/недоступна.
     */
    suspend fun setRandomFromFolder(
        context: Context,
        folderUri: Uri
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val treeDocId = android.provider.DocumentsContract.getTreeDocumentId(folderUri)
            val childrenUri = android.provider.DocumentsContract
                .buildChildDocumentsUriUsingTree(folderUri, treeDocId)
            val projection = arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                android.provider.DocumentsContract.Document.COLUMN_SIZE
            )
            val candidates = mutableListOf<String>()
            resolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeCol = c.getColumnIndexOrThrow(android.provider.DocumentsContract.Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    val id = c.getString(idCol) ?: continue
                    val size = c.getLong(sizeCol)
                    if (size <= 0 || size > MAX_BYTES) continue
                    val mime = c.getString(mimeCol) ?: ""
                    val name = c.getString(nameCol) ?: ""
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val isImage = mime.startsWith("image/") ||
                        ext in setOf("jpg", "jpeg", "png", "webp", "gif")
                    // Видео тоже годится: mp4/3gp/mov, webm/mkv.
                    val isVideo = mime.startsWith("video/") ||
                        ext in setOf("mp4", "3gp", "3g2", "mov", "webm", "mkv")
                    if (isImage || isVideo) candidates.add(id)
                }
            } ?: return@withContext false
            // Одиночного кандидата исключать нельзя - иначе список опустеет.
            val pool = candidates.filter { it != lastPickedDocId }.ifEmpty { candidates }
            val pickedId = pool.randomOrNull() ?: return@withContext false
            lastPickedDocId = pickedId
            val docUri = android.provider.DocumentsContract
                .buildDocumentUriUsingTree(folderUri, pickedId)
            val bytes = resolver.openInputStream(docUri)?.use { it.readBytes() }
                ?: return@withContext false
            if (bytes.isEmpty()) return@withContext false
            val out = File(dir(context), "random_" + System.currentTimeMillis())
            out.parentFile?.mkdirs() ?: return@withContext false
            val tmp = File(out.parentFile, "." + out.name + ".tmp")
            tmp.writeBytes(bytes)
            if (out.isFile) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return@withContext false
            }
            // Старые случайные файлы больше не нужны - чистим, чтобы не копились.
            out.parentFile
                ?.listFiles { f -> f.isFile && f.name.startsWith("random_") && f != out }
                ?.forEach { it.delete() }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
