package app.keysagain.backend

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.Base64

/**
 * The backend's SQLite database (one file in the data dir). A single connection guarded by a lock: this is a
 * single-user server, so contention is negligible and SQLite's own locking stays simple. WAL mode keeps reads cheap.
 */
class Db(path: Path) : AutoCloseable {
    private val conn: Connection
    private val lock = Any()

    init {
        Files.createDirectories(path.parent)
        conn = DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}")
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA foreign_keys=ON")
            st.execute("PRAGMA busy_timeout=5000")
        }
        migrate()
    }

    /** Runs [block] in one transaction. Callers on coroutines should wrap this in `withContext(Dispatchers.IO)`. */
    fun <T> tx(block: Connection.() -> T): T = synchronized(lock) {
        conn.autoCommit = false
        try {
            val r = conn.block()
            conn.commit()
            r
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = true
        }
    }

    private fun migrate() = tx {
        val version = createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { if (it.next()) it.getInt(1) else 0 } }
        if (version < 1) {
            createStatement().use { st ->
                st.executeUpdate(
                    """CREATE TABLE oauth_clients(
                        client_id TEXT PRIMARY KEY, client_secret_hash TEXT, client_name TEXT NOT NULL,
                        redirect_uris TEXT NOT NULL, auth_method TEXT NOT NULL, created_ms INTEGER NOT NULL,
                        last_used_ms INTEGER, revoked INTEGER NOT NULL DEFAULT 0)""",
                )
                st.executeUpdate(
                    """CREATE TABLE auth_codes(
                        code_hash TEXT PRIMARY KEY, client_id TEXT NOT NULL, redirect_uri TEXT NOT NULL,
                        code_challenge TEXT NOT NULL, scope TEXT NOT NULL, resource TEXT NOT NULL,
                        expires_ms INTEGER NOT NULL, used INTEGER NOT NULL DEFAULT 0)""",
                )
                st.executeUpdate(
                    """CREATE TABLE refresh_tokens(
                        token_hash TEXT PRIMARY KEY, client_id TEXT NOT NULL, scope TEXT NOT NULL, resource TEXT NOT NULL,
                        created_ms INTEGER NOT NULL, expires_ms INTEGER NOT NULL, revoked INTEGER NOT NULL DEFAULT 0)""",
                )
                st.executeUpdate(
                    """CREATE TABLE devices(
                        device_id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE,
                        created_ms INTEGER NOT NULL, last_seen_ms INTEGER, revoked INTEGER NOT NULL DEFAULT 0)""",
                )
                st.executeUpdate("CREATE TABLE pair_codes(code_hash TEXT PRIMARY KEY, expires_ms INTEGER NOT NULL, used INTEGER NOT NULL DEFAULT 0)")
                st.executeUpdate(
                    """CREATE TABLE records(
                        type TEXT NOT NULL, id TEXT NOT NULL, json TEXT NOT NULL, updated_at_ms INTEGER NOT NULL,
                        deleted INTEGER NOT NULL DEFAULT 0, origin TEXT NOT NULL, seq INTEGER NOT NULL,
                        PRIMARY KEY(type, id))""",
                )
                st.executeUpdate("CREATE INDEX records_seq ON records(seq)")
                st.executeUpdate("CREATE INDEX records_type_updated ON records(type, updated_at_ms)")
                st.executeUpdate(
                    """CREATE TABLE llm_usage(
                        id INTEGER PRIMARY KEY AUTOINCREMENT, ts_ms INTEGER NOT NULL, day TEXT NOT NULL, device_id TEXT,
                        model TEXT NOT NULL, input_tokens INTEGER NOT NULL, output_tokens INTEGER NOT NULL,
                        cost_usd REAL NOT NULL, status TEXT NOT NULL)""",
                )
                st.executeUpdate("CREATE INDEX llm_usage_day ON llm_usage(day)")
                st.executeUpdate("CREATE TABLE login_states(state TEXT PRIMARY KEY, kind TEXT NOT NULL, verifier TEXT NOT NULL, expires_ms INTEGER NOT NULL)")
                st.executeUpdate("CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                st.executeUpdate("PRAGMA user_version = 1")
            }
        }
        if (version < 2) {
            // Find Notes: source switches, robots.txt cache, listing/file/result caches and the blob index.
            createStatement().use { st ->
                st.executeUpdate("CREATE TABLE notes_sources(source TEXT PRIMARY KEY, enabled INTEGER NOT NULL, weight INTEGER NOT NULL, last_ok_ms INTEGER, last_error TEXT)")
                st.executeUpdate("CREATE TABLE notes_robots(origin TEXT PRIMARY KEY, status INTEGER NOT NULL, body TEXT NOT NULL, fetched_ms INTEGER NOT NULL)")
                st.executeUpdate("CREATE TABLE notes_listings(source TEXT NOT NULL, query_key TEXT NOT NULL, json TEXT NOT NULL, fetched_ms INTEGER NOT NULL, PRIMARY KEY(source, query_key))")
                st.executeUpdate("CREATE TABLE notes_files(url TEXT PRIMARY KEY, file_hash TEXT NOT NULL, final_url TEXT NOT NULL, fetched_ms INTEGER NOT NULL)")
                st.executeUpdate("CREATE TABLE notes_blobs(hash TEXT PRIMARY KEY, size INTEGER NOT NULL, stored_ms INTEGER NOT NULL, pinned INTEGER NOT NULL DEFAULT 0)")
                st.executeUpdate("CREATE TABLE notes_results(id TEXT PRIMARY KEY, json TEXT NOT NULL, candidate_json TEXT NOT NULL, file_hash TEXT NOT NULL, created_ms INTEGER NOT NULL)")
                st.executeUpdate("CREATE TABLE notes_pages(url TEXT PRIMARY KEY, body TEXT NOT NULL, fetched_ms INTEGER NOT NULL)")
                st.executeUpdate("PRAGMA user_version = 2")
            }
        }
    }

    override fun close() = synchronized(lock) { conn.close() }
}

fun Connection.update(sql: String, vararg args: Any?): Int = prepareStatement(sql).use { it.bind(args); it.executeUpdate() }

fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

fun <T> Connection.queryOne(sql: String, vararg args: Any?, map: (ResultSet) -> T): T? = query(sql, *args, map = map).firstOrNull()

private fun PreparedStatement.bind(args: Array<out Any?>) {
    args.forEachIndexed { i, a ->
        when (a) {
            null -> setObject(i + 1, null)
            is Boolean -> setInt(i + 1, if (a) 1 else 0)
            is Int -> setInt(i + 1, a)
            is Long -> setLong(i + 1, a)
            is Double -> setDouble(i + 1, a)
            is String -> setString(i + 1, a)
            else -> setString(i + 1, a.toString())
        }
    }
}

fun ResultSet.longOrNull(col: String): Long? = getLong(col).let { if (wasNull()) null else it }

fun Connection.kvGet(key: String): String? = queryOne("SELECT value FROM kv WHERE key=?", key) { it.getString(1) }
fun Connection.kvPut(key: String, value: String?) {
    if (value == null) update("DELETE FROM kv WHERE key=?", key)
    else update("INSERT INTO kv(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", key, value)
}

/** Token and hashing helpers. Secrets are stored only as SHA-256 hashes. */
object Secrets {
    private val random = SecureRandom()
    private val b64url = Base64.getUrlEncoder().withoutPadding()

    fun token(bytes: Int = 32): String = ByteArray(bytes).also(random::nextBytes).let(b64url::encodeToString)

    fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun sha256B64Url(s: String): String = b64url.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.US_ASCII)))

    fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /** Pair code: 8 characters from an unambiguous alphabet, shown as XXXX-XXXX. */
    fun pairCode(): String {
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val raw = (1..8).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        return raw.substring(0, 4) + "-" + raw.substring(4)
    }

    fun normalizePairCode(code: String) = code.uppercase().filter { it.isLetterOrDigit() }
}
