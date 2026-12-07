package net.euraika.notetaker.kit.store

/** A value bound into, or read out of, one SQL column. */
sealed class SqlValue {
    data object Null : SqlValue()
    data class Int(val value: Long) : SqlValue()
    data class Real(val value: Double) : SqlValue()
    data class Text(val value: String) : SqlValue()
    /** only read back (matchinfo); the store never binds one */
    class Blob(val value: ByteArray) : SqlValue() {
        override fun equals(other: Any?) = other is Blob && value.contentEquals(other.value)
        override fun hashCode() = value.contentHashCode()
        override fun toString() = "Blob(${value.size} bytes)"
    }

    val string: String? get() = (this as? Text)?.value
    val long: Long? get() = when (this) {
        is Int -> value
        is Real -> clampedLong(value)
        else -> null
    }

    companion object {
        fun of(s: String?): SqlValue = if (s == null) Null else Text(s)
        fun of(i: Long?): SqlValue = if (i == null) Null else Int(i)
        fun of(i: kotlin.Int): SqlValue = Int(i.toLong())
    }
}

/**
 * Long(Double) as Swift's clampedInt64: rounded half away from zero, NaN is 0, out of range is clamped. A malformed
 * record must not crash the app.
 */
fun clampedLong(d: Double): Long {
    if (!d.isFinite()) return 0
    if (d >= 9.2e18) return Long.MAX_VALUE
    if (d <= -9.2e18) return Long.MIN_VALUE
    return (if (d >= 0) kotlin.math.floor(d + 0.5) else kotlin.math.ceil(d - 0.5)).toLong()
}

class DatabaseException(val code: Int, message: String, cause: Throwable? = null) : Exception("SQLite $code: $message", cause)

/**
 * The smallest SQLite the Store needs. The app implements it over android.database.sqlite.SQLiteDatabase, tests over
 * sqlite-jdbc. Not thread-safe: the Store that owns it keeps it on one thread or dispatcher.
 *
 * Rules every implementation keeps:
 * - Values are always bound by position (`?`), never spliced into SQL, and bound with their own type: an [SqlValue.Int]
 *   as an integer, not as text. On Android, `rawQuery` binds only strings, so bind through
 *   `rawQueryWithFactory` (a CursorFactory whose newCursor calls `SQLiteQuery.bindLong/bindDouble/bindString/bindNull`)
 *   or a compiled statement.
 * - A text value is bound and read whole, a NUL character inside it too.
 * - Columns are read back with the type SQLite stored (`Cursor.getType`): INTEGER as [SqlValue.Int], FLOAT as
 *   [SqlValue.Real], TEXT as [SqlValue.Text], BLOB as [SqlValue.Blob], NULL as [SqlValue.Null].
 * - Errors are thrown (any exception); the Store lets them through or hides them as Swift's `try?` does.
 *
 * The schema needs only what Android's SQLite has from API 29 (SQLite 3.22): FTS4 with the unicode61 tokenizer and
 * its `notindexed` option. It uses no FTS5, no JSON1 and no UPSERT (`ON CONFLICT DO UPDATE`, 3.24).
 */
interface SqlDatabase {
    /** A statement that returns no rows (INSERT, UPDATE, DELETE, CREATE, PRAGMA x = y). */
    fun exec(sql: String, args: List<SqlValue> = emptyList())

    /** Every row of the result, each as its columns in order. */
    fun query(sql: String, args: List<SqlValue> = emptyList()): List<List<SqlValue>>

    /**
     * All or nothing: when [body] throws, everything written since the outermost transaction began is rolled back and
     * the exception goes on. A transaction inside another one joins it (Android's nested beginTransaction, or
     * savepoints); the Store never catches an inner failure and goes on, so either works.
     */
    fun <T> transaction(body: () -> T): T
}
