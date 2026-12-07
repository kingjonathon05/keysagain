package app.keysagain.backend

import app.keysagain.backend.notes.NotesSearchEngine
import app.keysagain.backend.notes.NotesSearchRequest
import app.keysagain.backend.notes.NotesService
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.sync.RecordStore
import app.keysagain.model.NotesSource
import app.keysagain.songmatch.MatchScorer
import app.keysagain.songmatch.MidiAnalyzer
import app.keysagain.songmatch.QualityCheck
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Live diagnostic against the real sites (never part of the normal test run): `LIVE_NOTES=1 LIVE_NOTES_OUT=<file>
 * ./gradlew :backend:test --tests '*LiveSearchProbe*'`. Runs every test song in two modes (find-all style: title +
 * artist; search-box style: one free-text query) through the production engine with a fresh cache and polite fetcher,
 * and writes a TSV row per song/mode plus a verbose per-source log (`<out>.log`). LIVE_NOTES_DIAG=1 also lists every
 * candidate's listing score and quality-check result.
 */
class LiveSearchProbe {
    /** title, artist (as Spotify gives them), and what someone would type into the search box. */
    private val songs = listOf(
        Triple("Let It Be", "The Beatles", "let it be beatles"),
        Triple("Bohemian Rhapsody", "Queen", "bohemian rhapsody queen"),
        Triple("Someone Like You", "Adele", "someone like you adele"),
        Triple("Clocks", "Coldplay", "clocks coldplay"),
        Triple("Piano Man", "Billy Joel", "piano man billy joel"),
        Triple("River Flows in You", "Yiruma", "river flows in you"),
        Triple("Für Elise", "Ludwig van Beethoven", "fur elise beethoven"),
        Triple("Hallelujah", "Leonard Cohen", "hallelujah"),
        Triple("Shape of You", "Ed Sheeran", "ed sheeran shape of you"),
        Triple("Zelda's Lullaby", "Koji Kondo", "zeldas lullaby"),
        Triple("Imagine - Remastered 2010", "John Lennon", "imagine john lennon"),
        Triple("Viva la Vida", "Coldplay", "viva la vida"),
        Triple("All of Me", "John Legend", "all of me john legend"),
        Triple("Gymnopédie No. 1", "Erik Satie", "gymnopedie satie"),
        Triple("Don't Stop Believin'", "Journey", "don't stop believin'"),
    )

    @Test
    fun probe() = runBlocking {
        assumeTrue(System.getenv("LIVE_NOTES") == "1")
        val out = File(System.getenv("LIVE_NOTES_OUT") ?: "live-probe.tsv")
        val log = File(out.path + ".log")
        val only = System.getenv("LIVE_NOTES_ONLY")?.split(',')?.map { it.trim().lowercase() }
        val diag = System.getenv("LIVE_NOTES_DIAG") == "1"
        val dir = Files.createTempDirectory("ka-live")
        val db = Db(dir.resolve("live.db"))
        val http = HttpClient(CIO) {
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000; connectTimeoutMillis = 15_000; socketTimeoutMillis = 60_000 }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val notes = NotesService(db, RecordStore(db, McpJson), http, dir, System::currentTimeMillis, scope, 1500)
        val enabled = notes.engine.enabledSources()
        out.writeText("mode\tquery\tresults\tbest\tbestSource\tbestTitle\tperSource\terrors\tseconds\n")
        log.writeText("Enabled sources: $enabled\n")
        val songsToRun = songs.filter { (t, _, _) -> only == null || only.any { it in t.lowercase() } }
        for ((title, artist, free) in songsToRun) {
            for (mode in listOf("title+artist", "freetext")) {
                val req = if (mode == "title+artist") NotesSearchRequest(title, artist) else NotesSearchRequest(free)
                if (diag) diagnose(notes, req, enabled, log)
                val t0 = System.currentTimeMillis()
                val outcome = notes.engine.searchAll(req)
                val secs = (System.currentTimeMillis() - t0) / 1000
                val best = outcome.results.firstOrNull()
                val per = outcome.results.groupBy { it.source }.entries.joinToString(",") { (s, l) -> "${s.name}=${l.size}/${l.maxOf { it.matchScore }}" }
                val row = listOf(
                    mode, listOfNotNull(req.q, req.artist).joinToString(" | "), outcome.results.size.toString(), (best?.matchScore ?: 0).toString(),
                    best?.source?.name ?: "-", best?.let { "${it.title} / ${it.artist}" } ?: "-", per,
                    outcome.sourceErrors.entries.joinToString(";") { "${it.key}:${it.value}" }, secs.toString(),
                ).joinToString("\t")
                out.appendText(row + "\n")
                log.appendText("== $mode ${req.q} | ${req.artist}: ${outcome.results.size} results (${secs}s)\n")
                outcome.results.take(8).forEach { r -> log.appendText("   ${r.matchScore} ${r.source} '${r.title}' / ${r.artist} ${r.durationSec}s ${r.breakdown}\n") }
                outcome.sourceErrors.forEach { (s, e) -> log.appendText("   ERROR $s: $e\n") }
            }
        }
        http.close()
        db.close()
    }

    /** Per source: listing, listing scores, and why each top file was dropped. Uses the engine's caches. */
    private suspend fun diagnose(notes: NotesService, req: NotesSearchRequest, enabled: Set<NotesSource>, log: File) = kotlinx.coroutines.coroutineScope {
        val lines = notes.connectors.filter { it.source in enabled }.map { c ->
            async {
                val sb = StringBuilder()
                try {
                    val listing = c.search(NotesQuery(req.q, req.artist), notes.fetcher)
                    sb.append("  [${c.source}] listing ${listing.size}\n")
                    val scored = listing.map { it to MatchScorer.textScore(req.q, req.artist, NotesSearchEngine.candidateText(it), it.artist, it.fileName).total }
                        .sortedByDescending { it.second }
                    for ((cand, s) in scored.take(10)) {
                        val verdict = try {
                            val f = notes.engine.fileFor(cand)
                            when (val q = MidiAnalyzer.check(f.bytes, 36, 96)) {
                                is QualityCheck.Pass -> "PASS ${q.analysis.durationSec}s"
                                is QualityCheck.Fail -> "FAIL ${q.reason}"
                            }
                        } catch (e: Exception) {
                            "DL-ERR ${e.message}"
                        }
                        sb.append("     text=$s '${cand.title}' / ${cand.artist} -> $verdict\n")
                    }
                } catch (e: Exception) {
                    sb.append("  [${c.source}] SEARCH ERROR ${e.message}\n")
                }
                sb.toString()
            }
        }.awaitAll()
        log.appendText("-- diag ${req.q} | ${req.artist}\n" + lines.joinToString(""))
    }
}
