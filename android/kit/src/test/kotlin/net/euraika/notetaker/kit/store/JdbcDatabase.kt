package net.euraika.notetaker.kit.store

import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types

/** [SqlDatabase] over sqlite-jdbc, for tests. Nested transactions are savepoints, as on the iPhone. */
class JdbcDatabase(val file: File) : SqlDatabase, AutoCloseable {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
    private var depth = 0

    init {
        query("PRAGMA journal_mode = WAL")
    }

    override fun exec(sql: String, args: List<SqlValue>) {
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            st.execute()
        }
    }

    override fun query(sql: String, args: List<SqlValue>): List<List<SqlValue>> =
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            if (!st.execute()) return emptyList()
            st.resultSet.use { rs ->
                val n = rs.metaData.columnCount
                val rows = ArrayList<List<SqlValue>>()
                while (rs.next()) {
                    rows.add((1..n).map { col ->
                        when (val v = rs.getObject(col)) {
                            null -> SqlValue.Null
                            is Int -> SqlValue.Int(v.toLong())
                            is Long -> SqlValue.Int(v)
                            is Double -> SqlValue.Real(v)
                            is Float -> SqlValue.Real(v.toDouble())
                            is String -> SqlValue.Text(v)
                            is ByteArray -> SqlValue.Blob(v)
                            else -> SqlValue.Text(v.toString())
                        }
                    })
                }
                rows
            }
        }

    override fun <T> transaction(body: () -> T): T {
        val name = "tx$depth"
        exec("SAVEPOINT $name")
        depth += 1
        try {
            val result = body()
            depth -= 1
            exec("RELEASE $name")
            return result
        } catch (e: Throwable) {
            depth -= 1
            exec("ROLLBACK TO $name")
            exec("RELEASE $name")
            throw e
        }
    }

    private fun bind(st: java.sql.PreparedStatement, args: List<SqlValue>) {
        args.forEachIndexed { i, a ->
            val at = i + 1
            when (a) {
                SqlValue.Null -> st.setNull(at, Types.NULL)
                is SqlValue.Int -> st.setLong(at, a.value)
                is SqlValue.Real -> st.setDouble(at, a.value)
                is SqlValue.Text -> st.setString(at, a.value)
                is SqlValue.Blob -> st.setBytes(at, a.value)
            }
        }
    }

    override fun close() = conn.close()

    companion object {
        /** A fresh database file in its own temp folder, so reopen tests read the real file back. */
        fun tempFile(): File = Files.createTempDirectory("euraika-notetaker-kit-").toFile().resolve("store.sqlite")
    }
}

/** A Store on a fresh file; its home (for audio paths) is the file's folder. */
fun tempStore(): Store = openStore(JdbcDatabase.tempFile())

fun openStore(file: File): Store = Store(JdbcDatabase(file), file.parentFile)

/** Changes as the desktop sends them on `pull` (app/src/main/companion/records.ts). */
fun changes(json: String): List<Change> = Change.listFromJson(json)
