package app.keysagain.remote.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.MessageDigest

/**
 * What the phone last agreed with the backend about each record: a content hash and the last-write-wins stamp.
 * The repositories have no `updatedAt` column, so the ledger is how sync spots local edits (hash changed) and
 * decides whether a pulled record is newer than what the phone has.
 */
@Serializable
data class LedgerEntry(val hash: String, val updatedAtMs: Long)

interface LedgerStore {
    suspend fun load(): Map<String, LedgerEntry>
    suspend fun save(entries: Map<String, LedgerEntry>)
    suspend fun clear()
}

/** Ledger as a small JSON file, replaced atomically on save. */
class FileLedgerStore(private val file: File, private val json: Json) : LedgerStore {
    private val ser = MapSerializer(String.serializer(), LedgerEntry.serializer())

    override suspend fun load(): Map<String, LedgerEntry> =
        if (!file.isFile) emptyMap() else runCatching { json.decodeFromString(ser, file.readText()) }.getOrDefault(emptyMap())

    override suspend fun save(entries: Map<String, LedgerEntry>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(ser, entries))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    override suspend fun clear() { file.delete() }
}

class InMemoryLedgerStore : LedgerStore {
    var entries: Map<String, LedgerEntry> = emptyMap()
    override suspend fun load() = entries
    override suspend fun save(entries: Map<String, LedgerEntry>) { this.entries = entries }
    override suspend fun clear() { entries = emptyMap() }
}

/** Stable content hash: JSON with object keys sorted, so map ordering differences don't look like edits. */
internal fun contentHash(element: JsonElement): String {
    val canonical = canonical(element).toString()
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
}

private fun canonical(e: JsonElement): JsonElement = when (e) {
    is JsonObject -> JsonObject(e.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
    is JsonArray -> JsonArray(e.map(::canonical))
    else -> e
}
