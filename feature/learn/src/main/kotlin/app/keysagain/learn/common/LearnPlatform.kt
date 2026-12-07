package app.keysagain.learn.common

import android.content.Context
import app.keysagain.model.midi.SmfFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Clock used by every learning screen. Live note timing is System.nanoTime()-based, like NoteEvent. */
interface LearnClock {
    fun nanoTime(): Long
    fun epochMs(): Long
    /** Local calendar day. */
    fun epochDay(): Long
}

class SystemLearnClock @Inject constructor() : LearnClock {
    override fun nanoTime() = System.nanoTime()
    override fun epochMs() = System.currentTimeMillis()
    override fun epochDay() = LocalDate.now().toEpochDay()
}

/** Remembers that first-run onboarding (keyboard setup, then placement) has been offered, so it isn't forced again. */
interface OnboardingFlags {
    var offered: Boolean

    class InMemory(override var offered: Boolean = false) : OnboardingFlags
}

@Singleton
class PrefsOnboardingFlags @Inject constructor(@ApplicationContext context: Context) : OnboardingFlags {
    private val prefs = context.getSharedPreferences("learn_onboarding", Context.MODE_PRIVATE)
    override var offered: Boolean
        get() = prefs.getBoolean("offered", false)
        set(value) { prefs.edit().putBoolean("offered", value).apply() }
}

/** Persists recorded takes as Standard MIDI Files; the path goes into [app.keysagain.model.Recording]. */
interface RecordingWriter {
    suspend fun write(sessionId: String, smf: SmfFile): String
    suspend fun read(path: String): SmfFile?
}

@Singleton
class FileRecordingWriter @Inject constructor(@ApplicationContext private val context: Context) : RecordingWriter {
    private val dir get() = File(context.filesDir, "recordings").apply { mkdirs() }

    override suspend fun write(sessionId: String, smf: SmfFile): String = withContext(Dispatchers.IO) {
        val safe = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "$safe.mid")
        val tmp = File(dir, "$safe.mid.tmp")
        tmp.writeBytes(smf.toBytes())
        if (!tmp.renameTo(file)) { file.writeBytes(tmp.readBytes()); tmp.delete() }
        file.absolutePath
    }

    override suspend fun read(path: String): SmfFile? = withContext(Dispatchers.IO) {
        runCatching { SmfFile.parse(File(path).readBytes()) }.getOrNull()
    }
}
