package dev.curtana.smartnowbar.root

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.os.Process
import dev.curtana.smartnowbar.core.BluetoothSnapshot
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import java.io.File

/** Reads the icon and L/R/case battery that the earbuds registered with Android (needs root). */
object BluetoothMetadataReader {
    private val dbCandidates = listOf(
        "/data/user_de/0/com.android.bluetooth/databases/bluetooth_db",
        "/data/data/com.android.bluetooth/databases/bluetooth_db"
    )
    private val badUriChars = Regex("""['\s;`$\\]""")

    suspend fun enrich(context: Context, bt: BluetoothSnapshot): BluetoothSnapshot {
        val dir = File(context.cacheDir, "btmeta").apply { mkdirs() }
        val uid = Process.myUid()
        val d = dir.absolutePath
        val copyCmd = buildString {
            append("rm -f \"$d\"/*; SRC=\"\"; ")
            for (cand in dbCandidates) {
                append("if [ -z \"\$SRC\" ] && [ -f \"$cand\" ]; then SRC=\"$cand\"; fi; ")
            }
            append("if [ -n \"\$SRC\" ]; then cp \"\$SRC\"* \"$d\"/ 2>/dev/null; chown \"$uid:$uid\" \"$d\"/* 2>/dev/null; restorecon -R \"$d\" 2>/dev/null; fi")
        }
        RootShell.exec(copyCmd, timeoutMs = 2_500L)

        val localDb = File(dir, "bluetooth_db")
        if (!localDb.exists() || localDb.length() <= 0L) return bt

        val values = HashMap<String, String>()
        runCatching {
            SQLiteDatabase.openDatabase(localDb.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery(
                    "SELECT * FROM metadata WHERE upper(address)=?",
                    arrayOf(bt.address.uppercase())
                ).use { c ->
                    if (c.moveToFirst()) {
                        listOf(
                            "main_icon",
                            "untethered_left_battery",
                            "untethered_right_battery",
                            "untethered_case_battery"
                        ).forEach { name ->
                            val i = c.getColumnIndex(name)
                            if (i >= 0 && !c.isNull(i)) {
                                val raw = readCursorText(c, i)?.trim().orEmpty()
                                if (raw.isNotEmpty() && raw != "null") {
                                    values[name] = raw
                                }
                            }
                        }
                    }
                }
            }
        }

        val uri = values["main_icon"].orEmpty()
        if (uri.startsWith("content://") && !badUriChars.containsMatchIn(uri) &&
            SmartNowBarRuntime.getBluetoothArtwork(context, bt.address) == null
        ) {
            val iconPath = "$d/icon"
            RootShell.exec(
                "(content read --user 0 --uri '$uri' > \"$iconPath\" 2>/dev/null || content read --uri '$uri' > \"$iconPath\" 2>/dev/null); " +
                    "chown \"$uid:$uid\" \"$iconPath\" 2>/dev/null; restorecon \"$iconPath\" 2>/dev/null",
                timeoutMs = 2_500L
            )
            val iconFile = File(iconPath)
            if (iconFile.exists() && iconFile.length() > 0L) {
                runCatching { BitmapFactory.decodeFile(iconPath) }.getOrNull()?.let { bmp ->
                    SmartNowBarRuntime.saveBluetoothArtwork(context, bt.address, bmp)
                }
            }
        }

        fun level(key: String) = values[key]?.toIntOrNull()?.takeIf { it in 0..100 }
        return bt.copy(
            leftPercent = level("untethered_left_battery") ?: bt.leftPercent,
            rightPercent = level("untethered_right_battery") ?: bt.rightPercent,
            casePercent = level("untethered_case_battery") ?: bt.casePercent
        )
    }

    private fun readCursorText(c: Cursor, idx: Int): String? = when (c.getType(idx)) {
        Cursor.FIELD_TYPE_BLOB -> String(c.getBlob(idx), Charsets.UTF_8)
        Cursor.FIELD_TYPE_STRING -> c.getString(idx)
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(idx).toString()
        else -> null
    }
}
