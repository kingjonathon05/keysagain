package app.keysagain.scoring

import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringOptions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

const val T0 = 1_000_000_000L

fun ms(v: Double): Long = T0 + (v * 1e6).toLong()
fun ms(v: Int): Long = ms(v.toDouble())

/** Collects a hot flow synchronously (Unconfined) into a list until [Collector.stop]. */
class Collector<T>(flow: Flow<T>) {
    val items = ArrayList<T>()
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private val job: Job = GlobalScope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { flow.collect { items += it } }
    fun stop() = job.cancel()
}

/** A started run with collectors attached. */
class Harness(score: Score, options: ScoringOptions = ScoringOptions(), engine: DefaultScoringEngine = DefaultScoringEngine()) {
    val run: PracticeScoringRun = engine.start(score, options, "test", T0)
    val results = Collector(run.results)
    val feedback = Collector(run.feedback)
    val passes = Collector(run.passResults)

    fun on(note: Int, atMs: Double, velocity: Int = 80) = run.onEvent(NoteEvent.NoteOn(note, velocity, ms(atMs)))
    fun off(note: Int, atMs: Double) = run.onEvent(NoteEvent.NoteOff(note, ms(atMs)))
    fun pedal(down: Boolean, atMs: Double) = run.onEvent(NoteEvent.Control(NoteEvent.CC_SUSTAIN, if (down) 127 else 0, ms(atMs)))
    fun tick(atMs: Double) = run.tick(ms(atMs))
    fun play(events: List<NoteEvent>, frameMs: Double = 8.0) {
        var clock = T0
        val frame = (frameMs * 1e6).toLong()
        for (e in events) {
            while (clock + frame <= e.timeNanos) { clock += frame; run.tick(clock) }
            run.onEvent(e)
        }
    }
    fun finish(atMs: Double) = run.finish(ms(atMs))

    fun byId(id: Int): List<ScoredNote> = results.items.filter { it.expectedNoteId == id }
}
