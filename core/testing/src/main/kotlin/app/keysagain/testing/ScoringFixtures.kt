package app.keysagain.testing

import app.keysagain.model.DynamicMark
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Measure
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringEngine
import app.keysagain.model.ScoringOptions
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.model.Verdict
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.math.roundToLong
import kotlin.random.Random

/*
 * Workstream 3 (scoring) test fixtures: recorded performances of the TestScores pieces in
 * src/main/resources/performances/, and a golden-results harness that replays each one through a
 * ScoringEngine and compares the SessionSummary with a stored JSON file. The integration build reuses
 * [ScoringGoldens.verifyAll] with the real engine.
 */

/** Extra test scores used by the scoring fixtures. */
object ScoringTestScores {
    /**
     * I–vi–IV–V–I–IV–V7–I in C, half-note chords: right-hand triads (V7 as a four-note chord) over left-hand roots,
     * mf for two bars then p, at 90 bpm.
     */
    val chordProgression: Score
        get() {
            val tpq = 480
            val half = 2L * tpq
            val rh = listOf(
                listOf(60, 64, 67), listOf(60, 64, 69), listOf(60, 65, 69), listOf(59, 62, 67),
                listOf(60, 64, 67), listOf(60, 65, 69), listOf(59, 62, 65, 67), listOf(60, 64, 67),
            )
            val lh = listOf(48, 45, 41, 43, 48, 41, 43, 36)
            var id = 0
            val notes = ArrayList<ScoreNote>()
            for (i in rh.indices) {
                val start = i * half
                val measure = i / 2
                notes += ScoreNote(id++, lh[i], start, half, Hand.LEFT, measureIndex = measure)
                for (p in rh[i]) notes += ScoreNote(id++, p, start, half, Hand.RIGHT, measureIndex = measure)
            }
            val measures = (0 until 4).map { Measure(it, it + 1, it * 4L * tpq, 4L * tpq, TimeSignature(4, 4)) }
            return Score(
                id = "chord-progression",
                title = "Chord progression in C",
                ticksPerQuarter = tpq,
                notes = notes.sortedWith(compareBy({ it.startTick }, { it.pitch })),
                measures = measures,
                tempos = listOf(TempoChange(0, 90.0)),
                dynamics = listOf(DynamicMark(0, "mf"), DynamicMark(8L * tpq, "p")),
            )
        }

    fun byId(id: String): Score = when (id) {
        "c-major-scale" -> TestScores.cMajorScale
        "ode-to-joy" -> TestScores.odeToJoy
        "chord-progression" -> chordProgression
        else -> error("Unknown test score $id")
    }
}

/** How a synthetic performance deviates from the score. */
enum class PerformanceStyle {
    PERFECT, RUSHED, DRAGGING, WRONG_NOTES, MISSED_NOTES, ROLLED_CHORDS, ORNAMENTS,
    /** Hesitant, out-of-time playing with a wrong key before every fourth note, then the right one (wait mode). */
    HESITANT_WITH_CORRECTIONS,
    /** Three passes of the A–B loop. */
    LOOP_THREE_PASSES,
    /** Keys released early but the sustain pedal holds every note. */
    PEDALLED_STACCATO,
}

/** A recorded performance plus how to score it. [file] lives in resources/performances/. */
data class ScoringFixture(
    val name: String,
    val scoreId: String,
    val style: PerformanceStyle,
    val options: ScoringOptions = ScoringOptions(),
    /** Run length for replay; null = until the score (or last event) ends plus a second. */
    val durationMs: Double? = null,
    val seed: Long = 7,
) {
    val file: String get() = "$name.mid"
    val goldenFile: String get() = "$name.golden.json"
    val score: Score get() = ScoringTestScores.byId(scoreId)
}

object ScoringFixtures {
    private val pieces = listOf("c-major-scale", "ode-to-joy", "chord-progression")
    private val basic = listOf(
        PerformanceStyle.PERFECT, PerformanceStyle.RUSHED, PerformanceStyle.DRAGGING,
        PerformanceStyle.WRONG_NOTES, PerformanceStyle.MISSED_NOTES,
    )

    val all: List<ScoringFixture> = pieces.flatMap { piece ->
        basic.map { style -> ScoringFixture("$piece-${style.name.lowercase().replace('_', '-')}", piece, style) }
    } + listOf(
        ScoringFixture("chord-progression-rolled-chords", "chord-progression", PerformanceStyle.ROLLED_CHORDS),
        ScoringFixture("ode-to-joy-ornaments", "ode-to-joy", PerformanceStyle.ORNAMENTS),
        ScoringFixture("ode-to-joy-right-hand", "ode-to-joy", PerformanceStyle.PERFECT, ScoringOptions(hands = HandsSetting.RIGHT)),
        ScoringFixture("ode-to-joy-wait-mode", "ode-to-joy", PerformanceStyle.HESITANT_WITH_CORRECTIONS, ScoringOptions(mode = SessionMode.PRACTICE_WAIT)),
        ScoringFixture(
            "c-major-scale-loop", "c-major-scale", PerformanceStyle.LOOP_THREE_PASSES,
            ScoringOptions(loopStartTick = 0, loopEndTick = 1920),
            durationMs = 3 * 2400.0 - 1, // stop just before a fourth pass is due
        ),
        ScoringFixture("c-major-scale-pedalled", "c-major-scale", PerformanceStyle.PEDALLED_STACCATO),
        ScoringFixture("chord-progression-slow-tempo", "chord-progression", PerformanceStyle.PERFECT, ScoringOptions(tempoPercent = 70)),
    )

    fun byName(name: String): ScoringFixture = all.first { it.name == name }

    fun load(fixture: ScoringFixture): SmfFile = FakeKeyboard.loadPerformance(fixture.file)
}

/**
 * Generates the synthetic recordings. Deterministic for a fixture's seed; run by the scoring module's
 * fixture test when `KEYSAGAIN_UPDATE_FIXTURES=1` so the .mid files in resources can be regenerated.
 */
object PerformanceGenerator {
    const val FILE_TPQ = 960

    fun generate(fixture: ScoringFixture): SmfFile {
        val score = fixture.score
        val rnd = Random(fixture.seed)
        val map = score.tempoMap
        val speed = fixture.options.tempoPercent / 100.0
        val out = ArrayList<NoteEvent>()

        fun on(p: Int, v: Int, ms: Double) { out += NoteEvent.NoteOn(p, v.coerceIn(1, 127), (ms * 1e6).roundToLong()) }
        fun off(p: Int, ms: Double) { out += NoteEvent.NoteOff(p, (ms * 1e6).roundToLong()) }
        fun velocityFor(n: ScoreNote): Int {
            val dyn = score.dynamics.lastOrNull { it.tick <= n.startTick }?.mark
            val base = n.velocity ?: when (dyn) { "pp" -> 33; "p" -> 49; "mp" -> 64; "mf" -> 80; "f" -> 96; "ff" -> 112; else -> 80 }
            return base + rnd.nextInt(-6, 7)
        }

        val notes = score.notes.sortedWith(compareBy({ it.startTick }, { it.pitch }))
        val passes = if (fixture.style == PerformanceStyle.LOOP_THREE_PASSES) 3 else 1
        val loopStart = fixture.options.loopStartTick ?: 0L
        val loopEnd = fixture.options.loopEndTick
        val passLenMs = if (loopEnd != null) (map.tickToMs(loopEnd) - map.tickToMs(loopStart)) / speed else 0.0
        var waitClockMs = 0.0
        var lastWaitTick = -1L

        for (pass in 0 until passes) {
            notes.forEachIndexed { i, n ->
                if (loopEnd != null && (n.startTick < loopStart || n.startTick >= loopEnd)) return@forEachIndexed
                val k = i + 1
                val writtenMs = (map.tickToMs(n.startTick) - map.tickToMs(loopStart)) / speed + pass * passLenMs
                val durMs = (map.tickToMs(n.endTick) - map.tickToMs(n.startTick)) / speed
                val jitter = { amount: Double -> (rnd.nextDouble() * 2 - 1) * amount }
                val v = velocityFor(n)
                when (fixture.style) {
                    PerformanceStyle.PERFECT, PerformanceStyle.LOOP_THREE_PASSES -> {
                        on(n.pitch, v, writtenMs); off(n.pitch, writtenMs + durMs * 0.95)
                    }
                    PerformanceStyle.RUSHED -> {
                        // Pushes ahead progressively (4 % fast), levelling off at about 170 ms early.
                        val t = writtenMs - minOf(150.0, writtenMs * 0.04) - 20 + jitter(15.0)
                        on(n.pitch, v + 8, t); off(n.pitch, t + durMs * 0.8)
                    }
                    PerformanceStyle.DRAGGING -> {
                        // Falls behind progressively (3.5 % slow), levelling off at about 175 ms late.
                        val t = writtenMs + minOf(150.0, writtenMs * 0.035) + 25 + jitter(15.0)
                        on(n.pitch, v - 8, t); off(n.pitch, t + durMs * 0.9)
                    }
                    PerformanceStyle.WRONG_NOTES -> {
                        val p = if (k % 4 == 0) n.pitch + 1 else n.pitch
                        val t = writtenMs + jitter(10.0)
                        on(p, v, t); off(p, t + durMs * 0.95)
                    }
                    PerformanceStyle.MISSED_NOTES -> {
                        if (k % 5 != 0) {
                            val t = writtenMs + jitter(10.0)
                            on(n.pitch, v, t); off(n.pitch, t + durMs * 0.95)
                        }
                    }
                    PerformanceStyle.ROLLED_CHORDS -> {
                        // Spread each chord upwards by 18 ms per note.
                        val chordIndex = notes.count { it.startTick == n.startTick && it.pitch < n.pitch }
                        val t = writtenMs + chordIndex * 18.0
                        on(n.pitch, v, t); off(n.pitch, writtenMs + durMs * 0.92)
                    }
                    PerformanceStyle.ORNAMENTS -> {
                        if (n.hand == Hand.RIGHT && k % 3 == 0) {
                            // Grace note a tone above, just before the beat.
                            on(n.pitch + 2, v - 10, writtenMs - 70); off(n.pitch + 2, writtenMs - 15)
                        }
                        on(n.pitch, v, writtenMs + jitter(8.0)); off(n.pitch, writtenMs + durMs * 0.95)
                    }
                    PerformanceStyle.HESITANT_WITH_CORRECTIONS -> {
                        if (n.startTick != lastWaitTick) {
                            waitClockMs += 600 + rnd.nextDouble() * 900
                            lastWaitTick = n.startTick
                        }
                        if (k % 4 == 0) {
                            on(n.pitch - 1, v, waitClockMs); off(n.pitch - 1, waitClockMs + 150)
                            waitClockMs += 250
                        }
                        on(n.pitch, v, waitClockMs + rnd.nextDouble() * 20); off(n.pitch, waitClockMs + 400)
                    }
                    PerformanceStyle.PEDALLED_STACCATO -> {
                        if (i == 0) out += NoteEvent.Control(NoteEvent.CC_SUSTAIN, 0, 0)
                        // Pedal down with each note, key released after a third, pedal changed just before the next note.
                        out += NoteEvent.Control(NoteEvent.CC_SUSTAIN, 127, ((writtenMs + 30) * 1e6).roundToLong())
                        on(n.pitch, v, writtenMs); off(n.pitch, writtenMs + durMs * 0.3)
                        out += NoteEvent.Control(NoteEvent.CC_SUSTAIN, 0, ((writtenMs + durMs * 0.97) * 1e6).roundToLong())
                    }
                }
            }
        }
        return toSmf(out, score.tempos.firstOrNull()?.bpm ?: 120.0)
    }

    /** Writes events (nanos from 0 = score start) as a format-0 file at [bpm], keeping absolute timing. */
    fun toSmf(events: List<NoteEvent>, bpm: Double): SmfFile {
        val ticksPerMs = FILE_TPQ * bpm / 60_000.0
        // Tick 0 is the score's start. An event before it (a rushed first note) is clamped to 0: a few ms at most here.
        val smfEvents = events.sortedWith(compareBy<NoteEvent> { it.timeNanos }.thenBy { if (it is NoteEvent.NoteOff) 0 else 1 }).map { e ->
            val tick = (e.timeNanos / 1e6 * ticksPerMs).roundToLong().coerceAtLeast(0)
            when (e) {
                is NoteEvent.NoteOn -> SmfEvent(tick, 0, 0x90, e.note, e.velocity)
                is NoteEvent.NoteOff -> SmfEvent(tick, 0, 0x80, e.note, 0)
                is NoteEvent.Control -> SmfEvent(tick, 0, 0xB0, e.controller, e.value)
                is NoteEvent.PitchBend -> (e.value + 8192).let { SmfEvent(tick, 0, 0xE0, it and 0x7F, (it shr 7) and 0x7F) }
            }
        }
        val us = (60_000_000 / bpm).toInt()
        val tempo = SmfMeta(0, 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        return SmfFile(0, FILE_TPQ, smfEvents, listOf(tempo))
    }
}

/** Result of replaying a recording through an engine. */
data class ReplayResult(val summary: SessionSummary, val results: List<ScoredNote>)

object PerformanceReplay {
    /** Replays start at this clock value, so negative-offset arithmetic never goes below zero. */
    const val START_NANOS = 1_000_000_000L

    /**
     * Deterministically replays [smf] through [engine]: every event is preceded by `tick()` calls at a
     * [frameMs] cadence (as the UI would), then the run is finished [tailMs] after the later of the last event
     * and the end of the score (or after [durationMs] when given).
     */
    fun replay(
        engine: ScoringEngine,
        score: Score,
        smf: SmfFile,
        options: ScoringOptions,
        durationMs: Double? = null,
        frameMs: Double = 8.0,
        tailMs: Double = 1000.0,
        sessionId: String = "replay",
    ): ReplayResult = runBlocking {
        val run = engine.start(score, options, sessionId, START_NANOS)
        val results = ArrayList<ScoredNote>()
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { run.results.toList(results) }
        val events = smf.toNoteEvents(START_NANOS)
        val frameNs = (frameMs * 1e6).toLong()
        var clock = START_NANOS
        for (e in events) {
            while (clock + frameNs <= e.timeNanos) {
                clock += frameNs
                run.tick(clock)
            }
            run.onEvent(e)
        }
        val speed = options.tempoPercent / 100.0
        val end = if (durationMs != null) {
            START_NANOS + (durationMs * 1e6).toLong()
        } else {
            val scoreEnd = START_NANOS + (score.tempoMap.tickToMs(score.endTick) / speed * 1e6).toLong()
            maxOf(scoreEnd, events.lastOrNull()?.timeNanos ?: START_NANOS) + (tailMs * 1e6).toLong()
        }
        while (clock + frameNs <= end) {
            clock += frameNs
            run.tick(clock)
        }
        val summary = run.finish(end)
        job.cancel()
        ReplayResult(summary, results)
    }

    fun replay(engine: ScoringEngine, fixture: ScoringFixture, smf: SmfFile = ScoringFixtures.load(fixture)): ReplayResult =
        replay(engine, fixture.score, smf, fixture.options, fixture.durationMs, sessionId = fixture.name)
}

/** What a golden file stores: the summary plus a count of each verdict among the final results. */
data class GoldenRecord(val fixture: String, val summary: SessionSummary, val verdictCounts: Map<String, Int>, val results: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("fixture", fixture)
        put("summary", ScoringGoldens.json.encodeToJsonElement(SessionSummary.serializer(), summary))
        put("verdictCounts", buildJsonObject { verdictCounts.toSortedMap().forEach { (k, v) -> put(k, v) } })
        put("results", results)
    }

    companion object {
        fun fromJson(o: JsonObject) = GoldenRecord(
            fixture = o.getValue("fixture").jsonPrimitive.content,
            summary = ScoringGoldens.json.decodeFromJsonElement(SessionSummary.serializer(), o.getValue("summary")),
            verdictCounts = o.getValue("verdictCounts").jsonObject.mapValues { it.value.jsonPrimitive.int },
            results = o.getValue("results").jsonPrimitive.int,
        )

        fun from(fixture: ScoringFixture, replay: ReplayResult): GoldenRecord {
            val counts = sortedMapOf<String, Int>()
            for (r in replay.results) {
                if (r.verdicts.isEmpty()) counts.merge("PERFECT", 1, Int::plus)
                for (v in r.verdicts) counts.merge(v.name, 1, Int::plus)
            }
            return GoldenRecord(fixture.name, replay.summary.rounded(), counts, replay.results.size)
        }

        private fun r3(x: Double) = Math.round(x * 1000.0) / 1000.0

        fun SessionSummary.rounded() = copy(
            meanTimingErrorMs = r3(meanTimingErrorMs),
            timingStdDevMs = r3(timingStdDevMs),
            accuracy = r3(accuracy),
            timingScore = r3(timingScore),
            dynamicsScore = r3(dynamicsScore),
        )
    }
}

object ScoringGoldens {
    val json = Json { prettyPrint = true; encodeDefaults = true }

    fun load(fixture: ScoringFixture): GoldenRecord? =
        FakeKeyboard::class.java.getResourceAsStream("/performances/${fixture.goldenFile}")?.use {
            GoldenRecord.fromJson(json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject)
        }

    fun encode(record: GoldenRecord): String = json.encodeToString(JsonObject.serializer(), record.toJson())

    /** Replays [fixture] and describes any difference from its golden file (null = matches). */
    fun check(engine: ScoringEngine, fixture: ScoringFixture): String? {
        val golden = load(fixture) ?: return "${fixture.name}: no golden file ${fixture.goldenFile}"
        val actual = GoldenRecord.from(fixture, PerformanceReplay.replay(engine, fixture))
        if (actual == golden) return null
        return buildString {
            append(fixture.name).append(": result differs from golden\n")
            append("  expected: ").append(encode(golden).replace("\n", "\n  ")).append('\n')
            append("  actual:   ").append(encode(actual).replace("\n", "\n  "))
        }
    }

    /** Checks every fixture; returns the mismatches (empty = all good). */
    fun verifyAll(engine: ScoringEngine): List<String> = ScoringFixtures.all.mapNotNull { check(engine, it) }

    /** Regenerates recordings and goldens into [resourcesDir] (`core/testing/src/main/resources/performances`). */
    fun writeAll(engine: ScoringEngine, resourcesDir: File, regenerateRecordings: Boolean) {
        resourcesDir.mkdirs()
        for (f in ScoringFixtures.all) {
            val smf = if (regenerateRecordings) PerformanceGenerator.generate(f).also { File(resourcesDir, f.file).writeBytes(it.toBytes()) } else SmfFile.parse(File(resourcesDir, f.file).readBytes())
            val record = GoldenRecord.from(f, PerformanceReplay.replay(engine, f, smf))
            File(resourcesDir, f.goldenFile).writeText(encode(record) + "\n")
        }
    }

    /** Count of results with [verdict]. */
    fun count(results: List<ScoredNote>, verdict: Verdict) = results.count { verdict in it.verdicts }
}
