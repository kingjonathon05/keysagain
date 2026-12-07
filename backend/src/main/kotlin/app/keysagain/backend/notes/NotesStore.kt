package app.keysagain.backend.notes

import app.keysagain.backend.Db
import app.keysagain.backend.longOrNull
import app.keysagain.backend.query
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.remote.NotesSourceStatus
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Find Notes storage: per-source switches and weights, the 30-day listing / file / result caches (SQLite) and the
 * content-addressed file store `<data dir>/notes/blobs/<sha-256>.mid`. Library backups are the same blobs, pinned so
 * the cache purge never removes them. Files are only ever served back to the paired phone, never published.
 */
class NotesStore(private val db: Db, dataDir: Path, private val clock: () -> Long) : PageCache {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val blobDir: Path = dataDir.resolve("notes").resolve("blobs")

    init {
        Files.createDirectories(blobDir)
    }

    // ---------- Sources ----------

    data class SourceRow(val source: NotesSource, val enabled: Boolean, val weight: Int, val lastOkMs: Long?, val lastError: String?)

    fun sources(): List<SourceRow> {
        val rows = db.tx {
            query("SELECT * FROM notes_sources") {
                SourceRow(NotesSource.valueOf(it.getString("source")), it.getInt("enabled") != 0, it.getInt("weight"), it.longOrNull("last_ok_ms"), it.getString("last_error"))
            }
        }.associateBy { it.source }
        // BitMidi starts off: its robots.txt disallows /uploads/, where every file lives, so it can list but never download.
        return AUTOMATIC.map { rows[it] ?: SourceRow(it, it != NotesSource.BITMIDI, DEFAULT_WEIGHTS.getValue(it), null, null) }
    }

    fun source(s: NotesSource): SourceRow = sources().firstOrNull { it.source == s } ?: SourceRow(s, false, 0, null, null)

    fun setSource(s: NotesSource, enabled: Boolean, weight: Int?) {
        require(s in AUTOMATIC) { "${s.label} can't be switched on: it is link-out only" }
        val cur = source(s)
        db.tx {
            update(
                """INSERT INTO notes_sources(source,enabled,weight,last_ok_ms,last_error) VALUES(?,?,?,?,?)
                   ON CONFLICT(source) DO UPDATE SET enabled=excluded.enabled, weight=excluded.weight""",
                s.name, enabled, (weight ?: cur.weight).coerceIn(0, 10), cur.lastOkMs, cur.lastError,
            )
        }
    }

    fun markSource(s: NotesSource, error: String?) {
        val cur = source(s)
        db.tx {
            update(
                """INSERT INTO notes_sources(source,enabled,weight,last_ok_ms,last_error) VALUES(?,?,?,?,?)
                   ON CONFLICT(source) DO UPDATE SET last_ok_ms=excluded.last_ok_ms, last_error=excluded.last_error""",
                s.name, cur.enabled, cur.weight, if (error == null) clock() else cur.lastOkMs, error,
            )
        }
    }

    fun status(robotsAllowed: (NotesSource) -> Boolean): List<NotesSourceStatus> = sources().map {
        NotesSourceStatus(it.source, it.enabled, robotsAllowed(it.source), it.lastOkMs, it.lastError, it.weight)
    }

    // ---------- Listings ----------

    fun listing(source: NotesSource, key: String): List<NotesCandidate>? = db.tx {
        queryOne("SELECT json FROM notes_listings WHERE source=? AND query_key=? AND fetched_ms>=?", source.name, key, clock() - TTL_MS) { it.getString(1) }
    }?.let { json.decodeFromString(ListSerializer(NotesCandidate.serializer()), it) }

    fun putListing(source: NotesSource, key: String, items: List<NotesCandidate>) = db.tx {
        update(
            "INSERT INTO notes_listings(source,query_key,json,fetched_ms) VALUES(?,?,?,?) ON CONFLICT(source,query_key) DO UPDATE SET json=excluded.json, fetched_ms=excluded.fetched_ms",
            source.name, key, json.encodeToString(ListSerializer(NotesCandidate.serializer()), items), clock(),
        )
    }

    // ---------- Files ----------

    /** Cached download for a source URL (within 30 days and still on disk). */
    fun cachedFile(url: String): Downloaded? {
        val row = db.tx {
            queryOne("SELECT file_hash, final_url FROM notes_files WHERE url=? AND fetched_ms>=?", url, clock() - TTL_MS) { it.getString(1) to it.getString(2) }
        } ?: return null
        return blob(row.first)?.let { Downloaded(it, row.second) }
    }

    fun putFile(url: String, file: Downloaded): String {
        val hash = putBlob(file.bytes, pinned = false)
        db.tx {
            update(
                "INSERT INTO notes_files(url,file_hash,final_url,fetched_ms) VALUES(?,?,?,?) ON CONFLICT(url) DO UPDATE SET file_hash=excluded.file_hash, final_url=excluded.final_url, fetched_ms=excluded.fetched_ms",
                url, hash, file.url, clock(),
            )
        }
        return hash
    }

    fun blob(hash: String): ByteArray? {
        if (!HASH.matches(hash)) return null
        val p = blobDir.resolve("$hash.mid")
        return if (Files.isRegularFile(p)) Files.readAllBytes(p) else null
    }

    /** Stores bytes under their sha-256; [pinned] blobs (library backups) survive the cache purge. */
    fun putBlob(bytes: ByteArray, pinned: Boolean): String {
        val hash = sha256(bytes)
        val p = blobDir.resolve("$hash.mid")
        if (!Files.isRegularFile(p)) {
            val tmp = Files.createTempFile(blobDir, "up", ".tmp")
            Files.write(tmp, bytes)
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        db.tx {
            update(
                "INSERT INTO notes_blobs(hash,size,stored_ms,pinned) VALUES(?,?,?,?) ON CONFLICT(hash) DO UPDATE SET stored_ms=excluded.stored_ms, pinned=MAX(pinned, excluded.pinned)",
                hash, bytes.size, clock(), pinned,
            )
        }
        return hash
    }

    fun pin(hash: String): Boolean = db.tx { update("UPDATE notes_blobs SET pinned=1 WHERE hash=?", hash) } > 0

    fun isPinned(hash: String): Boolean = db.tx { queryOne("SELECT pinned FROM notes_blobs WHERE hash=?", hash) { it.getInt(1) != 0 } } ?: false

    // ---------- Results ----------

    fun putResult(r: NotesSearchResult, c: NotesCandidate) = db.tx {
        update(
            "INSERT INTO notes_results(id,json,candidate_json,file_hash,created_ms) VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET json=excluded.json, candidate_json=excluded.candidate_json, file_hash=excluded.file_hash, created_ms=excluded.created_ms",
            r.id, json.encodeToString(NotesSearchResult.serializer(), r), json.encodeToString(NotesCandidate.serializer(), c), r.fileHash, clock(),
        )
    }

    fun result(id: String): Pair<NotesSearchResult, NotesCandidate>? = db.tx {
        queryOne("SELECT json, candidate_json FROM notes_results WHERE id=?", id) {
            json.decodeFromString(NotesSearchResult.serializer(), it.getString(1)) to json.decodeFromString(NotesCandidate.serializer(), it.getString(2))
        }
    }

    // ---------- Catalogue pages (VGMusic) ----------

    override fun page(url: String, maxAgeMs: Long): String? = db.tx {
        queryOne("SELECT body FROM notes_pages WHERE url=? AND fetched_ms>=?", url, clock() - maxAgeMs) { it.getString(1) }
    }

    override fun putPage(url: String, body: String) {
        db.tx {
            update("INSERT INTO notes_pages(url,body,fetched_ms) VALUES(?,?,?) ON CONFLICT(url) DO UPDATE SET body=excluded.body, fetched_ms=excluded.fetched_ms", url, body, clock())
        }
    }

    // ---------- Housekeeping ----------

    /** Drops cache rows and unpinned files older than 30 days. Returns how many files were deleted. */
    fun purgeExpired(): Int {
        val cutoff = clock() - TTL_MS
        val stale = db.tx {
            update("DELETE FROM notes_listings WHERE fetched_ms<?", cutoff)
            update("DELETE FROM notes_files WHERE fetched_ms<?", cutoff)
            update("DELETE FROM notes_results WHERE created_ms<?", cutoff)
            update("DELETE FROM notes_pages WHERE fetched_ms<?", cutoff - TTL_MS)
            val hashes = query("SELECT hash FROM notes_blobs WHERE pinned=0 AND stored_ms<? AND hash NOT IN (SELECT file_hash FROM notes_files)", cutoff) { it.getString(1) }
            hashes.forEach { update("DELETE FROM notes_blobs WHERE hash=?", it) }
            hashes
        }
        stale.forEach { Files.deleteIfExists(blobDir.resolve("$it.mid")) }
        return stale.size
    }

    companion object {
        const val TTL_MS = 30L * 24 * 3_600_000
        val AUTOMATIC = NotesSource.entries.filter { it.automatic }
        val DEFAULT_WEIGHTS = mapOf(
            NotesSource.MUTOPIA to 10, NotesSource.BITMIDI to 9, NotesSource.FREEMIDI to 8, NotesSource.MIDIWORLD to 8, NotesSource.VGMUSIC to 7,
            NotesSource.MIDIS101 to 7,
        )
        private val HASH = Regex("[0-9a-f]{64}")

        fun sha256(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
