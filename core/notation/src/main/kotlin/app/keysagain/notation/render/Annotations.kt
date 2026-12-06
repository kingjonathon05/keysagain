package app.keysagain.notation.render

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * One ink stroke anchored to the music, not to the screen: each point is (measure index, fraction
 * across that measure, staff spaces below the system top). Strokes therefore follow their notes
 * when the layout reflows for another width or orientation.
 */
@Serializable
internal class InkStroke(
    val color: Int,
    /** Pen width in staff spaces. */
    val width: Float,
    val measure: IntArray,
    val fx: FloatArray,
    val y: FloatArray,
) {
    val size get() = measure.size
}

@Serializable
internal class InkFile(val version: Int = 1, val scoreId: String, val strokes: List<InkStroke>)

/** Reads and writes annotation strokes per score under the app's private files directory. */
internal class AnnotationStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "annotations")

    fun fileFor(scoreId: String): File = File(dir, safeName(scoreId) + ".json")

    fun load(scoreId: String): List<InkStroke> {
        val f = fileFor(scoreId)
        if (!f.isFile) return emptyList()
        return try {
            JSON.decodeFromString(InkFile.serializer(), f.readText()).strokes.filter { it.measure.size == it.fx.size && it.fx.size == it.y.size }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Atomic write (temp file + rename) so a crash never leaves a half-written file. */
    fun save(scoreId: String, strokes: List<InkStroke>) {
        val f = fileFor(scoreId)
        if (strokes.isEmpty()) { f.delete(); return }
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(JSON.encodeToString(InkFile.serializer(), InkFile(scoreId = scoreId, strokes = strokes)))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun clear(scoreId: String) { fileFor(scoreId).delete() }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        fun safeName(id: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}
