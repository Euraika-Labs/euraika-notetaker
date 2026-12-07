package net.euraika.notetaker.android.data

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteProgram
import net.euraika.notetaker.kit.store.DatabaseException
import net.euraika.notetaker.kit.store.SqlDatabase
import net.euraika.notetaker.kit.store.SqlValue
import java.io.File

/**
 * The Store's [SqlDatabase] over Android's own SQLite. Every value is bound with its own type (bindLong, bindDouble,
 * bindString, bindNull, bindBlob) on a compiled statement or, for queries, through a CursorFactory on the
 * SQLiteQuery, never as `rawQuery`'s strings. Columns come back with the type SQLite stored. Use it from one thread
 * (the engine's), as the Store does.
 */
class AndroidSqlDatabase(val db: SQLiteDatabase) : SqlDatabase, AutoCloseable {
    override fun exec(sql: String, args: List<SqlValue>) {
        // a PRAGMA can answer with a row (journal_mode = WAL does), which a compiled statement refuses: read and drop it
        if (sql.trimStart().startsWith("PRAGMA", ignoreCase = true)) {
            query(sql, args)
            return
        }
        try {
            db.compileStatement(sql).use { st ->
                bind(st, args)
                st.execute()
            }
        } catch (e: SQLiteException) {
            throw DatabaseException(-1, e.message ?: "exec failed", e)
        }
    }

    override fun query(sql: String, args: List<SqlValue>): List<List<SqlValue>> {
        val factory = SQLiteDatabase.CursorFactory { _, driver, editTable, query ->
            bind(query, args)
            SQLiteCursor(driver, editTable, query)
        }
        try {
            db.rawQueryWithFactory(factory, sql, null, "").use { c ->
                val n = c.columnCount
                val rows = ArrayList<List<SqlValue>>(c.count.coerceAtLeast(0))
                while (c.moveToNext()) rows.add((0 until n).map { read(c, it) })
                return rows
            }
        } catch (e: SQLiteException) {
            throw DatabaseException(-1, e.message ?: "query failed", e)
        }
    }

    override fun <T> transaction(body: () -> T): T {
        // nested ones join the outer one: any failure rolls the whole of it back
        db.beginTransactionNonExclusive()
        try {
            val result = body()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()

    private fun bind(p: SQLiteProgram, args: List<SqlValue>) {
        p.clearBindings()
        args.forEachIndexed { i, a ->
            val at = i + 1
            when (a) {
                SqlValue.Null -> p.bindNull(at)
                is SqlValue.Int -> p.bindLong(at, a.value)
                is SqlValue.Real -> p.bindDouble(at, a.value)
                is SqlValue.Text -> p.bindString(at, a.value)
                is SqlValue.Blob -> p.bindBlob(at, a.value)
            }
        }
    }

    private fun read(c: Cursor, i: Int): SqlValue = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> SqlValue.Null
        Cursor.FIELD_TYPE_INTEGER -> SqlValue.Int(c.getLong(i))
        Cursor.FIELD_TYPE_FLOAT -> SqlValue.Real(c.getDouble(i))
        Cursor.FIELD_TYPE_STRING -> SqlValue.Text(text(c.getBlob(i)))
        else -> SqlValue.Blob(c.getBlob(i) ?: ByteArray(0))
    }

    /**
     * A TEXT column read as the UTF-8 the cursor window keeps, so a NUL inside it comes back too (the window stores
     * strings with a terminating NUL, which is dropped).
     */
    private fun text(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val end = if (bytes[bytes.size - 1] == 0.toByte()) bytes.size - 1 else bytes.size
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    companion object {
        /** Opens (or makes) the database file, with write-ahead logging. */
        fun open(file: File): AndroidSqlDatabase {
            file.parentFile?.mkdirs()
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            db.enableWriteAheadLogging()
            return AndroidSqlDatabase(db)
        }
    }
}
