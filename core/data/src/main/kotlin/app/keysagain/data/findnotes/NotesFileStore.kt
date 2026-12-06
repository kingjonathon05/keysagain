package app.keysagain.data.findnotes

import app.keysagain.model.LibrarySong
import app.keysagain.model.SongFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Bytes of Find Notes files, in app-private storage at `filesDir/notes/<fileHash>.mid`. Files are content-addressed
 * (sha-256 hex), so identical files saved for two songs share one copy.
 */
class NotesFileStore(val dir: File) {
    fun fileFor(hash: String): File = File(dir, "${safe(hash)}.mid")

    fun exists(hash: String): Boolean = fileFor(hash).isFile

    suspend fun read(hash: String): ByteArray? = withContext(Dispatchers.IO) { fileFor(hash).takeIf { it.isFile }?.readBytes() }

    /** Reads the bytes of [file]: its local path first, then the store by hash. */
    suspend fun read(file: SongFile): ByteArray? = withContext(Dispatchers.IO) {
        file.localPath?.let(::File)?.takeIf { it.isFile }?.readBytes() ?: fileFor(file.fileHash).takeIf { it.isFile }?.readBytes()
    }

    /**
     * Writes [bytes] and returns the absolute path. When [expectedHash] is given the bytes must hash to it
     * (downloads are verified); otherwise the hash is computed. Returns the hash and path.
     */
    suspend fun write(bytes: ByteArray, expectedHash: String? = null): Pair<String, String> = withContext(Dispatchers.IO) {
        val hash = sha256(bytes)
        if (expectedHash != null && !expectedHash.equals(hash, ignoreCase = true)) {
            throw HashMismatchException("Downloaded file doesn't match its checksum (expected $expectedHash, got $hash)")
        }
        dir.mkdirs()
        val f = fileFor(hash)
        if (!f.isFile || f.length() != bytes.size.toLong()) {
            val tmp = File(dir, "${f.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
        hash to f.absolutePath
    }

    suspend fun delete(hash: String) = withContext(Dispatchers.IO) { fileFor(hash).delete(); Unit }

    private fun safe(hash: String) = hash.replace(Regex("[^A-Za-z0-9]"), "_")

    companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

class HashMismatchException(message: String) : java.io.IOException(message)

/**
 * Turns a saved [SongFile] into a practice Piece (owner of the implementation: :feature:importer, which has the
 * MIDI analysis and notation parsers). Returns the file with [SongFile.pieceId] set; re-running with changed edits
 * (piano tracks, transpose, tempo, trim, arrangement) replaces the piece's notes.
 */
interface SongFileConverter {
    suspend fun convert(song: LibrarySong, file: SongFile, bytes: ByteArray): SongFile

    companion object {
        /** Deterministic piece id, the same on every device, so synced files map to the same piece. */
        fun pieceIdFor(file: SongFile) = "notes-${file.id}"

        /** The parts of a SongFile that change the converted notes. */
        fun conversionKey(file: SongFile): String =
            listOf(file.fileHash, file.pianoTracks.joinToString(","), file.transposeSemitones, file.tempoPercent, file.trimStartMs, file.trimEndMs, file.arrangementLevel)
                .joinToString("|")
    }
}
