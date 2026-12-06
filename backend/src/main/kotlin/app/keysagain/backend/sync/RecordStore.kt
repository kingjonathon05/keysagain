package app.keysagain.backend.sync

import app.keysagain.backend.Db
import app.keysagain.backend.query
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import app.keysagain.model.remote.Stamped
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** Record types kept in the `records` table. The id scheme per type is documented in docs/BACKEND_API.md. */
enum class RecordType(val key: String) {
    SESSION("session"), SKILL("skill"), REVIEW("review"), PLAN("plan"), SONG("song"), PROFILE("profile"), MESSAGE("message"),

    /** Find Notes: [app.keysagain.model.LibrarySong] by id, [app.keysagain.model.SongFile] by id, [app.keysagain.model.PickedSong] by Spotify track id. */
    LIBRARY_SONG("library_song"), SONG_FILE("song_file"), PICKED("picked"),
}

/** Who wrote a record: "device:<id>", "mcp:<client name>" or "spotify". Pulls skip a device's own writes. */
object Origins {
    fun device(id: String) = "device:$id"
    fun mcp(clientName: String) = "mcp:$clientName"
    const val SPOTIFY = "spotify"

    /** Server-side jobs (Find Notes find-all, match actions). */
    const val BACKEND = "backend"
}

data class StoredRecord<T>(val id: String, val stamped: Stamped<T>, val origin: String, val seq: Long)

/**
 * Last-write-wins document store. A write lands only when its [Stamped.updatedAtMs] is newer than the stored copy;
 * every landed write gets the next global `seq`, which is the pull cursor.
 */
class RecordStore(private val db: Db, private val json: Json) {

    /** Returns true if the write was newer and was stored. */
    fun <T> put(type: RecordType, id: String, value: Stamped<T>, ser: KSerializer<T>, origin: String): Boolean = db.tx {
        val existing = queryOne("SELECT updated_at_ms FROM records WHERE type=? AND id=?", type.key, id) { it.getLong(1) }
        if (existing != null && existing >= value.updatedAtMs) return@tx false
        val seq = queryOne("SELECT COALESCE(MAX(seq),0)+1 FROM records") { it.getLong(1) }!!
        update(
            """INSERT INTO records(type,id,json,updated_at_ms,deleted,origin,seq) VALUES(?,?,?,?,?,?,?)
               ON CONFLICT(type,id) DO UPDATE SET json=excluded.json, updated_at_ms=excluded.updated_at_ms,
               deleted=excluded.deleted, origin=excluded.origin, seq=excluded.seq""",
            type.key, id, json.encodeToString(ser, value.value), value.updatedAtMs, value.deleted, origin, seq,
        )
        true
    }

    /**
     * Server-side write that always lands: stamped now, or 1 ms after the stored copy if the clock hasn't moved on, so
     * the newest edit still wins. Returns the stamp used.
     */
    fun <T> upsert(type: RecordType, id: String, value: T, ser: KSerializer<T>, origin: String, now: Long, deleted: Boolean = false): Stamped<T> = db.tx {
        val existing = queryOne("SELECT updated_at_ms FROM records WHERE type=? AND id=?", type.key, id) { it.getLong(1) }
        val stamp = if (existing != null && existing >= now) existing + 1 else now
        val seq = queryOne("SELECT COALESCE(MAX(seq),0)+1 FROM records") { it.getLong(1) }!!
        update(
            """INSERT INTO records(type,id,json,updated_at_ms,deleted,origin,seq) VALUES(?,?,?,?,?,?,?)
               ON CONFLICT(type,id) DO UPDATE SET json=excluded.json, updated_at_ms=excluded.updated_at_ms,
               deleted=excluded.deleted, origin=excluded.origin, seq=excluded.seq""",
            type.key, id, json.encodeToString(ser, value), stamp, deleted, origin, seq,
        )
        Stamped(value, stamp, deleted)
    }

    /** Inserts only if no record with this id exists (used by imports that must not override phone edits). */
    fun <T> putIfAbsent(type: RecordType, id: String, value: Stamped<T>, ser: KSerializer<T>, origin: String): Boolean = db.tx {
        val exists = queryOne("SELECT 1 FROM records WHERE type=? AND id=?", type.key, id) { true } ?: false
        if (exists) return@tx false
        val seq = queryOne("SELECT COALESCE(MAX(seq),0)+1 FROM records") { it.getLong(1) }!!
        update(
            "INSERT INTO records(type,id,json,updated_at_ms,deleted,origin,seq) VALUES(?,?,?,?,?,?,?)",
            type.key, id, json.encodeToString(ser, value.value), value.updatedAtMs, value.deleted, origin, seq,
        )
        true
    }

    fun <T> get(type: RecordType, id: String, ser: KSerializer<T>): StoredRecord<T>? = db.tx {
        queryOne("SELECT * FROM records WHERE type=? AND id=?", type.key, id) { row(it, ser) }
    }

    fun <T> all(type: RecordType, ser: KSerializer<T>, includeDeleted: Boolean = false): List<StoredRecord<T>> = db.tx {
        query("SELECT * FROM records WHERE type=?${if (includeDeleted) "" else " AND deleted=0"} ORDER BY updated_at_ms", type.key) { row(it, ser) }
    }

    /** Records of [type] written after cursor [sinceSeq] by anyone except [excludeOrigin]. */
    fun <T> changedSince(type: RecordType, ser: KSerializer<T>, sinceSeq: Long, excludeOrigin: String?): List<StoredRecord<T>> = db.tx {
        query("SELECT * FROM records WHERE type=? AND seq>? AND origin<>? ORDER BY seq", type.key, sinceSeq, excludeOrigin ?: "") { row(it, ser) }
    }

    fun maxSeq(): Long = db.tx { queryOne("SELECT COALESCE(MAX(seq),0) FROM records") { it.getLong(1) }!! }

    fun count(type: RecordType): Int = db.tx { queryOne("SELECT COUNT(*) FROM records WHERE type=? AND deleted=0", type.key) { it.getInt(1) }!! }

    private fun <T> row(rs: java.sql.ResultSet, ser: KSerializer<T>) = StoredRecord(
        rs.getString("id"),
        Stamped(json.decodeFromString(ser, rs.getString("json")), rs.getLong("updated_at_ms"), rs.getInt("deleted") != 0),
        rs.getString("origin"),
        rs.getLong("seq"),
    )
}
