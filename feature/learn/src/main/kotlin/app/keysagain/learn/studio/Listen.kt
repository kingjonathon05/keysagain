package app.keysagain.learn.studio

import app.keysagain.learn.common.Sound
import app.keysagain.learn.practice.TickClock
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One note the app plays while listening, with ties already merged into a single sounding note. */
data class ListenNote(val pitch: Int, val startTick: Long, val endTick: Long, val velocity: Int, val hand: Hand)

/** Pure planning for Listen mode: which notes sound and over which tick range. */
object ListenPlan {
    const val DEFAULT_VELOCITY = 80

    /** Tick range to play: the A–B loop when one is set, else the whole score. End is exclusive. */
    fun range(score: Score, loopA: Int?, loopB: Int?): Pair<Long, Long> {
        val a = loopA?.let { score.measures.getOrNull(it) }
        val b = loopB?.let { score.measures.getOrNull(it) }
        if (a != null && b != null) return a.startTick to (b.startTick + b.lengthTicks)
        val end = maxOf(
            score.measures.lastOrNull()?.let { it.startTick + it.lengthTicks } ?: 0L,
            score.notes.maxOfOrNull { it.endTick } ?: 0L,
        )
        return 0L to end
    }

    /** Notes for [hands] that start inside [startTick, endTick), tied continuations merged, ends clipped to the range. */
    fun notes(score: Score, hands: HandsSetting, startTick: Long, endTick: Long): List<ListenNote> {
        val wanted: (Hand) -> Boolean = when (hands) {
            HandsSetting.BOTH -> { _ -> true }
            HandsSetting.LEFT -> { h -> h == Hand.LEFT }
            HandsSetting.RIGHT -> { h -> h == Hand.RIGHT }
        }
        val out = ArrayList<ListenNote>()
        // Last emitted note index per (pitch, hand), so a tied continuation extends it.
        val open = HashMap<Pair<Int, Hand>, Int>()
        for (n in score.notes.sortedWith(compareBy({ it.startTick }, { it.pitch }))) {
            if (!wanted(n.hand)) continue
            val key = n.pitch to n.hand
            if (n.tiedFromPrevious) {
                val i = open[key]
                if (i != null && out[i].endTick >= n.startTick) {
                    out[i] = out[i].copy(endTick = minOf(maxOf(out[i].endTick, n.endTick), endTick))
                    continue
                }
                if (n.startTick < startTick) continue // continuation of a note before the range
            }
            if (n.startTick < startTick || n.startTick >= endTick) continue
            out += ListenNote(n.pitch, n.startTick, minOf(n.endTick, endTick), n.velocity ?: DEFAULT_VELOCITY, n.hand)
            open[key] = out.lastIndex
        }
        return out
    }
}

/**
 * Plays score notes through [Sound] in real time from any tick, at any speed, with pause/seek and an optional
 * loop of the range. Position is derived from the clock so the falling notes / sheet cursor stay in step.
 * Never touches scoring or recording.
 */
class ListenPlayer(
    private val scope: CoroutineScope,
    private val sound: Sound,
    private val nanoTime: () -> Long,
) {
    private var clock: TickClock? = null
    private var notes: List<ListenNote> = emptyList()
    var startTick = 0L; private set
    var endTick = 0L; private set
    private var loop = false
    var speed = 1.0; private set

    private var job: Job? = null
    private var anchorNanos = 0L
    private var anchorMs = 0.0
    private var pausedTick = 0L

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** Pitches sounding right now, lit on the keyboard strip. */
    private val _sounding = MutableStateFlow<Set<Int>>(emptySet())
    val sounding: StateFlow<Set<Int>> = _sounding.asStateFlow()

    /** Called (on the player's scope) when a non-looping play reaches the end. */
    var onFinished: () -> Unit = {}

    val isPlaying: Boolean get() = _playing.value

    fun configure(clock: TickClock, notes: List<ListenNote>, startTick: Long, endTick: Long, loop: Boolean, speed: Double) {
        val wasPlaying = isPlaying
        val pos = positionTick()
        halt()
        this.clock = clock
        this.notes = notes
        this.startTick = startTick
        this.endTick = maxOf(endTick, startTick + 1)
        this.loop = loop
        this.speed = speed.coerceAtLeast(0.05)
        pausedTick = if (pos >= this.startTick && pos < this.endTick) pos else this.startTick
        if (wasPlaying) launchFrom(pausedTick, 0.0)
    }

    fun setSpeed(speed: Double) {
        val s = speed.coerceAtLeast(0.05)
        if (s == this.speed) return
        if (isPlaying) {
            val pos = positionTick()
            halt()
            this.speed = s
            launchFrom(pos, 0.0)
        } else this.speed = s
    }

    /** Plays from the paused position (or the start), with [leadInMs] of real time before the first beat. */
    fun play(leadInMs: Double = 0.0) {
        if (clock == null || isPlaying) return
        launchFrom(pausedTick, leadInMs)
    }

    fun pause() {
        if (!isPlaying) return
        pausedTick = positionTick().coerceIn(startTick, endTick - 1)
        halt()
    }

    fun seek(tick: Long) {
        val t = tick.coerceIn(startTick, endTick - 1)
        if (isPlaying) { halt(); launchFrom(t, 0.0) } else pausedTick = t
    }

    /** Stops and rewinds to the start of the range. */
    fun stop() {
        halt()
        pausedTick = startTick
    }

    /** Current position in ticks (allocation-free; called every frame). */
    fun positionTick(): Long {
        val clk = clock ?: return 0L
        if (!_playing.value) return pausedTick
        val ms = anchorMs + (nanoTime() - anchorNanos) / 1e6 * speed
        return clk.msToTick(ms).coerceAtMost(endTick)
    }

    private fun halt() {
        job?.cancel(); job = null
        silence()
        _playing.value = false
    }

    private fun silence() {
        for (p in _sounding.value) sound.noteOff(p)
        _sounding.value = emptySet()
    }

    private fun launchFrom(tick: Long, leadInMs: Double) {
        val clk = clock ?: return
        anchorNanos = nanoTime()
        anchorMs = clk.tickToMs(tick) - leadInMs * speed
        _playing.value = true
        job = scope.launch {
            var from = tick
            try {
                while (true) {
                    playSegment(clk, from)
                    // Wait for the end of the range (the last bar may end in rests).
                    waitUntil(clk, endTick)
                    if (!loop) break
                    anchorNanos = timeOf(clk, endTick)
                    anchorMs = clk.tickToMs(startTick)
                    from = startTick
                }
                withContext(NonCancellable) {
                    silence()
                    pausedTick = startTick
                    _playing.value = false
                    job = null
                    onFinished()
                }
            } finally {
                withContext(NonCancellable) { silence() }
            }
        }
    }

    private fun timeOf(clk: TickClock, tick: Long): Long = anchorNanos + ((clk.tickToMs(tick) - anchorMs) / speed * 1e6).toLong()

    private suspend fun waitUntil(clk: TickClock, tick: Long) {
        val wait = (timeOf(clk, tick) - nanoTime()) / 1_000_000
        if (wait > 0) delay(wait)
    }

    private suspend fun playSegment(clk: TickClock, from: Long) {
        // Events: (tick, isOn, note). Notes already sounding at a resume point are re-struck from there.
        val evs = ArrayList<Triple<Long, Boolean, ListenNote>>(notes.size * 2)
        for (n in notes) {
            if (n.endTick <= from) continue
            if (n.startTick < from && n.endTick - from < MIN_PARTIAL_TICKS) continue // too little left to re-strike
            evs += Triple(maxOf(n.startTick, from), true, n)
            evs += Triple(n.endTick, false, n)
        }
        evs.sortWith(compareBy<Triple<Long, Boolean, ListenNote>>({ it.first }, { if (it.second) 1 else 0 }))
        for ((t, on, n) in evs) {
            // Release a hair early so a repeated pitch is heard as two notes.
            val at = timeOf(clk, t) - if (on) 0 else RELEASE_EARLY_NANOS
            val wait = (at - nanoTime()) / 1_000_000
            if (wait > 0) delay(wait)
            if (on) {
                sound.noteOn(n.pitch, n.velocity)
                _sounding.value = _sounding.value + n.pitch
            } else if (n.pitch in _sounding.value) {
                sound.noteOff(n.pitch)
                _sounding.value = _sounding.value - n.pitch
            }
        }
    }

    companion object {
        private const val RELEASE_EARLY_NANOS = 8_000_000L
        private const val MIN_PARTIAL_TICKS = 30L
    }
}
