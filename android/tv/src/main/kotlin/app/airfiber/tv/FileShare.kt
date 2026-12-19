package app.airfiber.tv

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/** Lets other apps (a video player, the package installer) read a received file we hand them. */
class FileShare : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun file(uri: Uri): File {
        Hub.init(context!!)
        val root = Hub.dir().canonicalFile
        val f = File(root, uri.path?.trimStart('/') ?: "").canonicalFile
        if (!f.path.startsWith(root.path + File.separator) || !f.isFile) throw FileNotFoundException(uri.toString())
        return f
    }

    override fun getType(uri: Uri): String = mime(file(uri))

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = file(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "app.airfiber.tv.files"

        fun uri(f: File): Uri {
            val rel = f.canonicalFile.relativeTo(Hub.dir().canonicalFile).path
            return Uri.Builder().scheme("content").authority(AUTHORITY).path(rel).build()
        }

        fun mime(f: File): String {
            val ext = f.extension.lowercase()
            return when (ext) {
                "apk" -> "application/vnd.android.package-archive"
                "mkv" -> "video/x-matroska"
                "ts", "m2ts" -> "video/mp2t"
                "srt" -> "application/x-subrip"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
        }
    }
}
