package audiostems.app

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File

/** Exports (the mix as heard, a take) as FLAC in Music/Audio Stems, where players and file managers find them. */
object Exports {
    private const val FOLDER = "Music/Audio Stems/"

    /** Whether this app already saved a file of that name there (its own files need no permission to see). */
    fun exists(context: Context, name: String): Boolean = context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
        arrayOf(FOLDER, name), null)?.use { it.count > 0 } == true

    fun save(context: Context, wav: File, rate: Int, name: String) {
        val flac = File.createTempFile("export", ".flac", context.cacheDir)
        try {
            encodeFlac(wav, flac, rate)
            val resolver = context.contentResolver
            val item = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/flac")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1) // hidden from other apps until it is whole
            }) ?: throw java.io.IOException("MediaStore refused $name")
            try {
                resolver.openOutputStream(item)!!.use { out -> flac.inputStream().use { it.copyTo(out) } }
                resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(item, null, null)
                throw e
            }
        } finally {
            flac.delete()
        }
    }
}
