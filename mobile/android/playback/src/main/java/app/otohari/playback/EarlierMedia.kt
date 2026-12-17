package app.otohari.playback

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import app.otohari.core.EarlierDownloads
import java.io.File

// Android can expose /data/user/0 as /data/data inside the app process.
// Resolve the trusted root only. Reject redirected subdirectories and files.
internal fun checkedEarlierDatabase(root: File, file: File): File {
    val expected = File(root.canonicalFile, file.relativeTo(root).path)
    require(file.startsWith(root) && file.canonicalFile == expected)
    return expected
}

/** Open only the installed app's private stores. Never let the default corruption handler delete them. */
internal class EarlierMedia(context: Context) {
    private val root = context.dataDir
    private val queue = context.getDatabasePath("dn-manual-downloads.db")
    private val directory = context.noBackupFilesDir
    val hasQueue get() = queue.isFile

    private fun open(file: File): SQLiteDatabase? {
        if (!file.isFile) return null
        val database = checkedEarlierDatabase(root, file)
        return SQLiteDatabase.openDatabase(database.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, { /* Leave recovery to the owner. */ })
    }

    // Only track metadata from pending, failed or interrupted local admissions. No saved credentials.
    fun pending(owner: String, visit: (String, String) -> Unit) {
        open(queue)?.use { db ->
            db.rawQuery("""SELECT id, CASE WHEN length(CAST(track AS BLOB)) <= 65536 THEN track ELSE '' END
                FROM songs WHERE owner=? AND state IN (0,2,3) ORDER BY rowid""", arrayOf(owner)).use { rows ->
                while (rows.moveToNext()) visit(rows.getString(0), rows.getString(1))
            }
        }
    }

    fun companions(owner: String): SQLiteDatabase? = runCatching {
        require(owner.matches(Regex("[0-9a-f]{64}")))
        open(File(directory, "dn-offline/$owner/companions.db"))
    }.getOrNull()

    fun read(db: SQLiteDatabase?, digest: String): EarlierDownloads.Extras? = runCatching {
        db?.rawQuery("""SELECT CASE WHEN length(t.lyrics) <= 262144 THEN t.lyrics END,
            CASE WHEN length(t.peaks) <= 8192 THEN t.peaks END,
            CASE WHEN length(c.data) BETWEEN 1 AND 786432 THEN c.data END
            FROM tracks t LEFT JOIN covers c ON c.path=t.cover WHERE t.id=?""", arrayOf(digest))?.use { row ->
            if (!row.moveToFirst()) return@use null
            val cover = if (row.isNull(2)) null else row.getBlob(2).takeIf { data ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096
            }
            EarlierDownloads.Extras(row.getString(0), row.getString(1), cover)
        }
    }.getOrNull()
}
