package app.keysagain.data.files

import android.content.Context
import app.keysagain.model.Recording
import app.keysagain.model.midi.SmfFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Recording files live in app-private storage: `filesDir/recordings/<sessionId>.mid` (+ optional audio).
 * The studio can either write a take with [writeMidi], or hand SessionRepository.save a Recording pointing
 * at any readable file (e.g. in cacheDir); [adopt] then moves it into the recordings folder.
 */
@Singleton
class RecordingFiles @Inject constructor(@ApplicationContext context: Context) {
    val dir: File = File(context.filesDir, "recordings")

    fun midiFileFor(sessionId: String): File = File(dir, "${safe(sessionId)}.mid")

    suspend fun writeMidi(sessionId: String, smf: SmfFile): Recording = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val f = midiFileFor(sessionId)
        val tmp = File(dir, "${f.name}.tmp")
        tmp.writeBytes(smf.toBytes())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        Recording(sessionId, f.absolutePath)
    }

    /** Ensures the recording's files are inside [dir]; returns the Recording with final paths. */
    suspend fun adopt(recording: Recording): Recording = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val midi = move(File(recording.midiPath), midiFileFor(recording.sessionId))
        val audio = recording.audioPath?.let { path ->
            val src = File(path)
            move(src, File(dir, "${safe(recording.sessionId)}.${src.extension.ifBlank { "m4a" }}"))
        }
        Recording(recording.sessionId, midi.absolutePath, audio?.absolutePath)
    }

    suspend fun readMidi(recording: Recording): SmfFile? = withContext(Dispatchers.IO) {
        val f = File(recording.midiPath)
        if (!f.isFile) null else runCatching { SmfFile.parse(f.readBytes()) }.getOrNull()
    }

    private fun move(src: File, dst: File): File {
        if (!src.exists()) return src                              // keep the path; playback degrades gracefully
        if (src.canonicalPath == dst.canonicalPath) return dst
        if (!src.renameTo(dst)) { src.copyTo(dst, overwrite = true); src.delete() }
        return dst
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
