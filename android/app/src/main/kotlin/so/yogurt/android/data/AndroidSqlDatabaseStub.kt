package so.yogurt.android.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import so.yogurt.kit.store.SqlDatabase
import so.yogurt.kit.store.SqlValue

/**
 * STUB until the real AndroidSqlDatabase lands (delete this file then). The kit's SqlDatabase over Android's SQLite,
 * keeping its rules: values bound by position with their own type, columns read back with the type SQLite stored,
 * nested transactions joining the outer one.
 *
 * It opens the file itself rather than through SQLiteOpenHelper: the helper sets `user_version`, which the Store keeps
 * for its own schema version.
 */
class AndroidSqlDatabase(context: Context, name: String) : SqlDatabase {
    private val db: SQLiteDatabase = context.getDatabasePath(name).let { file ->
        file.parentFile?.mkdirs()
        SQLiteDatabase.openDatabase(
            file.path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
        )
    }

    override fun exec(sql: String, args: List<SqlValue>) {
        db.compileStatement(sql).use { st ->
            bind(st, args)
            st.execute()
        }
    }

    override fun query(sql: String, args: List<SqlValue>): List<List<SqlValue>> {
        val factory = SQLiteDatabase.CursorFactory { _, driver, editTable, q ->
            bind(q, args)
            SQLiteCursor(driver, editTable, q)
        }
        return db.rawQueryWithFactory(factory, sql, null, "").use { cursor ->
            val out = ArrayList<List<SqlValue>>(cursor.count.coerceAtLeast(0))
            val n = cursor.columnCount
            while (cursor.moveToNext()) {
                out.add(List(n) { i -> read(cursor, i) })
            }
            out
        }
    }

    override fun <T> transaction(body: () -> T): T {
        db.beginTransaction()
        try {
            val result = body()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    private fun bind(p: SQLiteProgram, args: List<SqlValue>) {
        args.forEachIndexed { i, v ->
            val at = i + 1
            when (v) {
                SqlValue.Null -> p.bindNull(at)
                is SqlValue.Int -> p.bindLong(at, v.value)
                is SqlValue.Real -> p.bindDouble(at, v.value)
                is SqlValue.Text -> p.bindString(at, v.value)
                is SqlValue.Blob -> p.bindBlob(at, v.value)
            }
        }
    }

    private fun read(c: Cursor, i: Int): SqlValue = when (c.getType(i)) {
        Cursor.FIELD_TYPE_INTEGER -> SqlValue.Int(c.getLong(i))
        Cursor.FIELD_TYPE_FLOAT -> SqlValue.Real(c.getDouble(i))
        Cursor.FIELD_TYPE_STRING -> SqlValue.Text(c.getString(i))
        Cursor.FIELD_TYPE_BLOB -> SqlValue.Blob(c.getBlob(i))
        else -> SqlValue.Null
    }
}
