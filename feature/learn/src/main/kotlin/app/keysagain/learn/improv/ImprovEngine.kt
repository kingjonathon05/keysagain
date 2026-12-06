package app.keysagain.learn.improv

import app.keysagain.learn.common.PromptNote
import app.keysagain.learn.common.Sound
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.ScoreBuilder
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Plays a backing track on loop with sample-free absolute scheduling (each event is timed against the
 * loop start, so drift never accumulates), plus any looper layers.
 */
class LoopPlayer(private val scope: CoroutineScope, private val sound: Sound, private val nanoTime: () -> Long) {
    private var job: Job? = null
    @Volatile var loopStartNanos: Long = 0L; private set
    @Volatile var lengthMs: Long = 0L; private set
    @Volatile var playing: Boolean = false; private set

    /** Called at each loop boundary with the iteration's start time. */
    var onLoop: ((iteration: Long, startNanos: Long) -> Unit)? = null

    fun start(track: BackingTrack, layers: () -> List<PromptNote>, muteBacking: Boolean = false) {
        stop()
        BackingTracks.PROGRAMS.forEach { (ch, prog) -> sound.program(prog, ch) }
        lengthMs = track.lengthMs
        val first = nanoTime() + 150_000_000L
        loopStartNanos = first
        playing = true
        job = scope.launch {
            val sounding = HashSet<Pair<Int, Int>>()
            try {
                var iteration = 0L
                while (isActive) {
                    val start = first + iteration * lengthMs * 1_000_000L
                    loopStartNanos = start
                    onLoop?.invoke(iteration, start)
                    val notes = (if (muteBacking) emptyList() else track.notes) + layers()
                    val evs = ArrayList<Triple<Long, Boolean, PromptNote>>(notes.size * 2)
                    for (n in notes) {
                        if (n.startMs >= lengthMs) continue
                        evs += Triple(n.startMs, true, n)
                        evs += Triple(minOf(n.startMs + n.durMs, lengthMs - 5), false, n)
                    }
                    evs.sortWith(compareBy<Triple<Long, Boolean, PromptNote>>({ it.first }, { if (it.second) 1 else 0 }))
                    for ((at, on, n) in evs) {
                        val wait = (start + at * 1_000_000L - nanoTime()) / 1_000_000L
                        if (wait > 0) delay(wait)
                        if (on) { sound.noteOn(n.pitch, n.velocity, n.channel); sounding += n.pitch to n.channel }
                        else { sound.noteOff(n.pitch, n.channel); sounding -= n.pitch to n.channel }
                    }
                    val endWait = (start + lengthMs * 1_000_000L - nanoTime()) / 1_000_000L
                    if (endWait > 0) delay(endWait)
                    iteration++
                }
            } finally {
                withContext(NonCancellable) { sounding.forEach { (p, c) -> sound.noteOff(p, c) } }
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        playing = false
    }

    /** Milliseconds into the current loop iteration (0 when stopped). */
    fun positionMs(): Double = if (!playing) 0.0 else ((nanoTime() - loopStartNanos) / 1e6).coerceIn(0.0, lengthMs.toDouble())
}

/** Converts live performance into notation and loop layers. */
object Quantizer {
    /** Pairs NoteOn/NoteOff into (pitch, onNanos, offNanos, velocity). Unreleased notes end at [endNanos]. */
    fun pair(events: List<NoteEvent>, endNanos: Long): List<LongArray> {
        val open = HashMap<Int, NoteEvent.NoteOn>()
        val out = ArrayList<LongArray>()
        for (e in events.sortedBy { it.timeNanos }) when (e) {
            is NoteEvent.NoteOn -> { open.remove(e.note)?.let { out += longArrayOf(it.note.toLong(), it.timeNanos, e.timeNanos, it.velocity.toLong()) }; open[e.note] = e }
            is NoteEvent.NoteOff -> open.remove(e.note)?.let { out += longArrayOf(it.note.toLong(), it.timeNanos, e.timeNanos, it.velocity.toLong()) }
            else -> Unit
        }
        open.values.forEach { out += longArrayOf(it.note.toLong(), it.timeNanos, endNanos, it.velocity.toLong()) }
        return out.sortedBy { it[1] }
    }

    /** Loop layer: notes relative to [loopStartNanos], wrapped into [lengthMs]. */
    fun toLayer(events: List<NoteEvent>, loopStartNanos: Long, lengthMs: Long, channel: Int): List<PromptNote> =
        pair(events, loopStartNanos + lengthMs * 1_000_000L).mapNotNull { (p, on, off, v) ->
            val start = ((on - loopStartNanos) / 1_000_000L)
            if (start < -100 || start >= lengthMs) return@mapNotNull null
            PromptNote(p.toInt(), start.coerceAtLeast(0).mod(lengthMs), ((off - on) / 1_000_000L).coerceIn(30, lengthMs), v.toInt(), channel)
        }

    /**
     * Quantises a recorded phrase to a grid ([perQuarter] = 2 for eighths, 4 for sixteenths) at [bpm],
     * splitting hands at middle C. Times before [startNanos] are dropped.
     */
    fun toScore(events: List<NoteEvent>, startNanos: Long, bpm: Double, perQuarter: Int, id: String, title: String, key: Key = Key(0, Mode.MAJOR), endNanos: Long? = null): Score {
        val b = ScoreBuilder(id, title, bpm = bpm, key = key)
        val grid = b.q / perQuarter.coerceIn(1, 8)
        val ticksPerNano = b.q * bpm / 60.0 / 1e9
        val end = endNanos ?: (events.maxOfOrNull { it.timeNanos } ?: startNanos)
        for ((p, on, off, v) in pair(events, end)) {
            if (on < startNanos) continue
            val startTick = (((on - startNanos) * ticksPerNano) / grid).roundToLong() * grid
            val durTick = ((((off - on) * ticksPerNano) / grid).roundToLong() * grid).coerceAtLeast(grid)
            b.note(p.toInt(), startTick, durTick, if (p < 60) Hand.LEFT else Hand.RIGHT, velocity = v.toInt())
        }
        return b.build()
    }
}

/** Score -> Standard MIDI File, used when the notation module's exporter is unavailable. */
object ScoreMidi {
    fun toSmf(score: Score): SmfFile {
        val events = ArrayList<SmfEvent>()
        for (n in score.notes) {
            val ch = if (n.hand == Hand.LEFT) 1 else 0
            events += SmfEvent(n.startTick, 0, 0x90 or ch, n.pitch, n.velocity ?: 80)
            events += SmfEvent(n.endTick, 0, 0x80 or ch, n.pitch, 0)
        }
        events.sortWith(compareBy<SmfEvent>({ it.tick }, { if (it.isNoteOff) 0 else 1 }))
        val meta = ArrayList<SmfMeta>()
        for (t in score.tempos) {
            val us = (60_000_000 / t.bpm).toInt()
            meta += SmfMeta(t.tick, 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        }
        score.measures.firstOrNull()?.timeSignature?.let { ts ->
            val pow = Integer.numberOfTrailingZeros(ts.denominator)
            meta += SmfMeta(0, 0, 0x58, byteArrayOf(ts.numerator.toByte(), pow.toByte(), 24, 8))
        }
        meta += SmfMeta(0, 0, 0x03, score.title.toByteArray(Charsets.ISO_8859_1))
        return SmfFile(0, score.ticksPerQuarter, events, meta.sortedBy { it.tick })
    }
}

/** Builds a simple lead sheet (melody + chord symbols) over a backing track's chart. */
object LeadSheets {
    fun fromBacking(track: BackingTrack, seed: Long): Score {
        val rnd = kotlin.random.Random(seed)
        val b = ScoreBuilder("leadsheet-${track.style.name.lowercase()}-$seed", "${track.style.label} lead sheet in ${track.key.shortName}", bpm = track.bpm.toDouble(), key = track.key)
        var prev = 67
        for (slot in track.chart) {
            b.symbol(slot.bar * b.barTicks, slot.symbol)
            val tones = slot.chord.quality.intervals.map { (slot.chord.root + it).mod(12) }
            // Two or four melody notes per bar, chord tones near the previous note.
            val count = if (rnd.nextBoolean()) 2 else 4
            for (k in 0 until count) {
                val target = tones[rnd.nextInt(tones.size)]
                var p = prev + ((target - prev).mod(12)).let { if (it > 6) it - 12 else it }
                if (p < 62) p += 12
                if (p > 79) p -= 12
                prev = p
                val dur = b.barTicks / count
                b.note(p, slot.bar * b.barTicks + k * dur, dur, Hand.RIGHT)
            }
        }
        return b.build(track.bars)
    }
}
