package audiostems.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * Lends a project's files to the app the user shares them with: content://<package>.stems/<asset_id>/<name> (and the
 * set of songs being shared, content://<package>.stems/set/<name>, from the cache), read
 * only, and only with the grant the share carries (not exported). A plain provider instead of AndroidX's
 * FileProvider: the app has no AndroidX.
 */
class StemsProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File? = uri.pathSegments.firstOrNull()
        ?.let { if (it == "set") File(context!!.cacheDir, "set.audiostems") else Projects.store(context!!).asset(it)?.second }?.takeIf { it.isFile }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        return ParcelFileDescriptor.open(file(uri) ?: throw java.io.FileNotFoundException(uri.toString()), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val found = file(uri)
        return MatrixCursor(columns).apply {
            if (found != null) addRow(columns.map { if (it == OpenableColumns.SIZE) found.length() else if (it == OpenableColumns.DISPLAY_NAME) uri.lastPathSegment else null })
        }
    }

    override fun getType(uri: Uri) = uri.lastPathSegment.orEmpty().let {
        if (it.endsWith(".wav")) "audio/wav" else if (it.endsWith(".audiostems")) "application/json" else "audio/flac" }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
