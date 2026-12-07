package com.osama.xtreamtv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase

/**
 * TEST only (7 Dec, owner: "try removing them on the emulator and keep backup for them"): the old library name rows
 * the complete list does not carry. [run] with out = true copies all name_clue rows to old_names_backup.db and then
 * removes them from titles.db; out = false puts them back. Nothing is removed until the copy holds every row.
 */
object OldNamesTest {
    fun run(context: Context, db: SQLiteDatabase, out: Boolean): String {
        val t0 = System.currentTimeMillis()
        val file = context.getDatabasePath("old_names_backup.db")
        val before = java.io.File(db.path).length()
        val bk = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            val cols = db.rawQuery("SELECT * FROM name_clue LIMIT 0", null).use { it.columnNames.toList() }
            val list = cols.joinToString(", ")
            if (out) {
                bk.execSQL("DROP TABLE IF EXISTS name_clue")
                bk.execSQL("CREATE TABLE name_clue (" + cols.joinToString(", ") { "$it" } + ")")
                var copied = 0
                bk.beginTransaction()
                try {
                    db.rawQuery("SELECT $list FROM name_clue", null).use { c ->
                        val ins = bk.compileStatement("INSERT INTO name_clue ($list) VALUES (${cols.joinToString(", ") { "?" }})")
                        while (c.moveToNext()) {
                            ins.clearBindings()
                            for (j in cols.indices) if (c.isNull(j)) ins.bindNull(j + 1) else ins.bindString(j + 1, c.getString(j))
                            ins.executeInsert(); copied++
                        }
                    }
                    bk.setTransactionSuccessful()
                } finally { bk.endTransaction() }
                val have = db.rawQuery("SELECT COUNT(*) FROM name_clue", null).use { it.moveToFirst(); it.getInt(0) }
                val inCopy = bk.rawQuery("SELECT COUNT(*) FROM name_clue", null).use { it.moveToFirst(); it.getInt(0) }
                if (inCopy != have) return "copy holds $inCopy of $have rows: nothing removed"
                db.execSQL("DELETE FROM name_clue")
                runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
                return "$copied rows copied to the backup and removed; titles.db ${before / 1_048_576} -> ${java.io.File(db.path).length() / 1_048_576} MB, backup ${file.length() / 1_048_576} MB, ${System.currentTimeMillis() - t0} ms"
            } else {
                var back = 0
                db.beginTransaction()
                try {
                    RatingsDb.withoutNamesTrigger(db) {
                        bk.rawQuery("SELECT $list FROM name_clue", null).use { c ->
                            while (c.moveToNext()) {
                                val v = ContentValues()
                                for (j in cols.indices) if (!c.isNull(j)) v.put(cols[j], c.getString(j))
                                if (db.insertWithOnConflict("name_clue", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L) back++
                            }
                        }
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                return "$back rows put back; titles.db ${before / 1_048_576} -> ${java.io.File(db.path).length() / 1_048_576} MB, ${System.currentTimeMillis() - t0} ms"
            }
        } finally { bk.close() }
    }
}
