package app.keysagain.importer.importing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.keysagain.importer.audio.AudioDecoder
import app.keysagain.importer.audio.BasicPitchTranscriber
import app.keysagain.importer.audio.MelodyPitchTracker
import app.keysagain.importer.audio.NoteTranscriber
import app.keysagain.importer.audio.SongFromAudio
import app.keysagain.importer.leadsheet.ChordChartParser
import app.keysagain.importer.leadsheet.LeadSheetBuilder
import app.keysagain.importer.leadsheet.LeadSheetOptions
import app.keysagain.importer.scan.OmrPage
import app.keysagain.importer.scan.OmrResult
import app.keysagain.importer.scan.OmrService
import app.keysagain.importer.scan.PageProcessor
import app.keysagain.importer.simplify.Simplifier
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Hand
import app.keysagain.model.Piece
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** A parsed import waiting for the user to confirm. */
data class ImportDraft(
    val score: Score,
    val source: ScoreSource,
    val suggestedTitle: String,
    val notes: List<String> = emptyList(),
    /** Local copy of the original file, if any (stored as Piece.fileUri). */
    val localFile: File? = null,
)

class ImportException(message: String, val offerMusicXml: Boolean = false, cause: Throwable? = null) : Exception(message, cause)

/** Picks Basic Pitch when its model is installed, else the built-in melody tracker. */
@Singleton
class TranscriberProvider @Inject constructor(@ApplicationContext private val context: Context) {
    private val basicPitch by lazy { BasicPitchTranscriber(context) }
    private val fallback by lazy { MelodyPitchTracker() }
    fun best(): NoteTranscriber = if (basicPitch.isAvailable) basicPitch else fallback
    val basicPitchInstalled: Boolean get() = basicPitch.isAvailable
}

/**
 * Everything the importer screens do with files: detect, parse (via ScoreImport), recognise scans/PDFs (OMR),
 * transcribe audio, build lead sheets, make arrangements, and save pieces to the [PieceLibrary].
 */
@Singleton
class ImportService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: PieceLibrary,
    private val omr: OmrService,
    private val transcribers: TranscriberProvider,
    private val simplifier: Simplifier,
) {
    data class FileInfo(val name: String, val mime: String?, val size: Long)

    fun describe(uri: Uri): FileInfo {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        return FileInfo(name, context.contentResolver.getType(uri), size)
    }

    suspend fun detect(uri: Uri): ImportKind = withContext(Dispatchers.IO) {
        val info = describe(uri)
        val head = context.contentResolver.openInputStream(uri)?.use { s -> ByteArray(4096).let { b -> val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
            ?: throw ImportException("Couldn't open that file")
        ImportKinds.detect(info.name, info.mime, head)
    }

    /** Reads a MusicXML / MXL / MIDI / PDF / image / audio file into a draft score. */
    suspend fun importFile(uri: Uri, progress: (String, Float) -> Unit = { _, _ -> }): ImportDraft {
        val info = describe(uri)
        val title = info.name.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Imported piece" }
        return when (val kind = detect(uri)) {
            ImportKind.MUSICXML, ImportKind.MXL, ImportKind.MIDI -> withContext(Dispatchers.IO) {
                progress("Reading ${kind.label}", 0.2f)
                if (info.size > MAX_SCORE_BYTES) throw ImportException("That file is too large (over 20 MB)")
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw ImportException("Couldn't open that file")
                val id = newId()
                val score = parse(kind, bytes, id, title)
                val ext = when (kind) { ImportKind.MIDI -> "mid"; ImportKind.MXL -> "mxl"; else -> "musicxml" }
                val local = store(bytes, id, ext)
                ImportDraft(score, score.source.takeIf { it != ScoreSource.GENERATED } ?: kind.toSource(), score.title.ifBlank { title }, localFile = local)
            }
            ImportKind.PDF -> {
                progress("Rendering PDF pages", 0.05f)
                val pages = PageProcessor.renderPdf(context, uri) { progress("Rendering PDF pages", 0.05f + 0.25f * it) }
                if (pages.isEmpty()) throw ImportException("That PDF has no pages")
                progress("Recognising the music (this can take a minute)", 0.35f)
                recognise(pages.mapIndexed { i, b -> OmrPage(b, "image/jpeg", "page-${i + 1}.jpg") }, title)
            }
            ImportKind.IMAGE -> {
                progress("Straightening the page", 0.1f)
                val page = PageProcessor.analyse(PageProcessor.decode(context, uri))
                val bytes = PageProcessor.render(page)
                progress("Recognising the music (this can take a minute)", 0.35f)
                recognise(listOf(OmrPage(bytes, "image/jpeg", "page-1.jpg")), title)
            }
            ImportKind.AUDIO -> songFromAudio(uri, title, progress)
            ImportKind.UNKNOWN -> throw ImportException("That isn't a MusicXML, MIDI, PDF or audio file")
        }
    }

    /** Sends page images to the backend OMR and parses the MusicXML it returns. */
    suspend fun recognise(pages: List<OmrPage>, title: String): ImportDraft {
        return when (val r = omr.recognise(pages)) {
            is OmrResult.Success -> withContext(Dispatchers.Default) {
                val id = newId()
                val kind = if (r.compressed) ImportKind.MXL else ImportKind.MUSICXML
                val score = parse(kind, r.bytes, id, title)
                val local = store(r.bytes, id, if (r.compressed) "mxl" else "musicxml")
                ImportDraft(score.copy(source = ScoreSource.OMR), ScoreSource.OMR, score.title.ifBlank { title },
                    notes = listOf("Recognised from ${pages.size} page${if (pages.size == 1) "" else "s"}. Check it against the printed music."),
                    localFile = local)
            }
            OmrResult.NotConfigured -> throw ImportException(
                "Sheet-music scanning runs on your Keys Again backend, which isn't set up. Add it in Connections, or import a MusicXML file instead.",
                offerMusicXml = true,
            )
            is OmrResult.Offline -> throw ImportException("${r.message} You can import a MusicXML file instead.", offerMusicXml = true)
            is OmrResult.Failed -> throw ImportException(r.message, offerMusicXml = true)
        }
    }

    suspend fun songFromAudio(uri: Uri, title: String, progress: (String, Float) -> Unit): ImportDraft {
        progress("Decoding audio", 0f)
        val audio = try {
            AudioDecoder.decodeMono(context, uri) { progress("Decoding audio", 0.15f * it) }
        } catch (e: Exception) { throw ImportException(e.message ?: "Couldn't decode that audio", cause = e) }
        val transcriber = transcribers.best()
        val result = withContext(Dispatchers.Default) {
            SongFromAudio(transcriber).build(audio, newId(), title) { stage, p -> progress(stage, 0.15f + 0.85f * p) }
        }
        val notes = buildList {
            add("Transcribed with ${result.engine} at about ${result.bpm.roundToInt()} BPM; ${result.chordChanges} chord changes, ${result.melodyNotes} melody notes.")
            if (!transcribers.basicPitchInstalled) add("Melody only: install the Basic Pitch model for full polyphonic transcription.")
            add("Automatic transcription is a starting point — fix wrong notes as you learn it.")
        }
        return ImportDraft(result.score, ScoreSource.AUDIO_TRANSCRIPTION, title, notes)
    }

    fun leadSheet(chartText: String, title: String?, options: LeadSheetOptions): ImportDraft {
        val chart = try { ChordChartParser.parse(chartText) } catch (e: IllegalArgumentException) { throw ImportException(e.message ?: "Couldn't read that chord chart", cause = e) }
        val score = LeadSheetBuilder.fromChart(chart, newId(), title?.takeIf { it.isNotBlank() }, options)
        return ImportDraft(score, ScoreSource.LEAD_SHEET, score.title, chart.warnings)
    }

    /** Saves a draft as a new FULL piece. */
    suspend fun save(draft: ImportDraft, title: String = draft.suggestedTitle, tags: List<String> = emptyList()): Piece {
        val score = draft.score.copy(title = title)
        val piece = Piece(
            id = score.id,
            title = title,
            composer = score.composer,
            difficulty = Difficulty.estimate(score),
            arrangementLevel = ArrangementLevel.FULL,
            source = draft.source,
            fileUri = draft.localFile?.let { Uri.fromFile(it).toString() },
            tags = tags,
        )
        return library.add(piece, score)
    }

    /** Builds and saves an arrangement of [parent] at [level]. */
    suspend fun saveArrangement(parent: Piece, parentScore: Score, level: ArrangementLevel, arranged: Score = simplifier.simplify(parentScore, level)): Piece {
        val id = "${parent.id}-${level.name.lowercase()}-${UUID.randomUUID().toString().take(6)}"
        val title = "${parent.title} (${level.name.lowercase().replaceFirstChar { it.uppercase() }})"
        val score = arranged.copy(id = id, title = title)
        val piece = parent.copy(
            id = id,
            title = title,
            arrangementLevel = level,
            parentPieceId = parent.id,
            difficulty = Difficulty.estimate(score),
            fileUri = null,
            tags = (parent.tags + "arrangement").distinct(),
        )
        return library.add(piece, score)
    }

    fun simplify(score: Score, level: ArrangementLevel): Score = simplifier.simplify(score, level)

    private fun parse(kind: ImportKind, bytes: ByteArray, id: String, title: String): Score = try {
        ScoreParsing.parse(kind, bytes, id, title)
    } catch (e: ScoreParseException) {
        throw ImportException(e.message ?: "Couldn't read that file", cause = e)
    }

    private fun store(bytes: ByteArray, id: String, ext: String): File? = runCatching {
        File(context.filesDir, "imports").apply { mkdirs() }.resolve("$id.$ext").apply { writeBytes(bytes) }
    }.getOrNull()

    private fun ImportKind.toSource() = when (this) { ImportKind.MIDI -> ScoreSource.MIDI; else -> ScoreSource.MUSICXML }

    companion object {
        private const val MAX_SCORE_BYTES = 20L * 1024 * 1024
        fun newId(): String = "import-" + UUID.randomUUID().toString()
    }
}

/** Rough 1..10 difficulty from note density, chord size, range and hand activity. */
object Difficulty {
    fun estimate(score: Score): Int {
        if (score.notes.isEmpty()) return 1
        val map = score.tempoMap
        val seconds = (map.tickToMs(score.endTick) / 1000.0).coerceAtLeast(1.0)
        val onsets = score.notes.groupBy { it.startTick }
        val nps = onsets.size / seconds
        val avgChord = score.notes.size.toDouble() / onsets.size
        val range = score.notes.maxOf { it.pitch } - score.notes.minOf { it.pitch }
        val bothHands = score.notes.any { it.hand == Hand.LEFT } && score.notes.any { it.hand == Hand.RIGHT }
        val d = 1.0 + nps * 1.3 + (avgChord - 1) * 1.6 + range / 18.0 + if (bothHands) 1.0 else 0.0
        return d.roundToInt().coerceIn(1, 10)
    }
}
