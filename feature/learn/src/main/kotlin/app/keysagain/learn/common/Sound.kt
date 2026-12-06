package app.keysagain.learn.common

import app.keysagain.model.MetronomeSettings
import app.keysagain.model.NoteOutput
import app.keysagain.model.Synth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One note of a prompt, demo or accompaniment, relative to the sequence start. */
data class PromptNote(val pitch: Int, val startMs: Long, val durMs: Long, val velocity: Int = 84, val channel: Int = 0)

/**
 * Routes the app's own sound. Prefers the keyboard's speakers via MIDI out ([NoteOutput]) when the
 * connection can send, otherwise the on-device [Synth]. Either may be missing; calls then no-op.
 */
class Sound(private val output: NoteOutput, private val synth: Synth?, private val nanoTime: () -> Long = System::nanoTime) {
    /** True when some audible path exists (keyboard MIDI out or on-device synth). */
    val canPlay: Boolean get() = output.isAvailable.value || synth != null
    val hasSynthMetronome: Boolean get() = synth != null
    private fun viaOutput() = output.isAvailable.value || synth == null

    fun noteOn(note: Int, velocity: Int, channel: Int = 0) {
        if (note !in 0..127) return
        if (viaOutput()) output.noteOn(note, velocity.coerceIn(1, 127), channel) else synth?.noteOn(note, velocity.coerceIn(1, 127), channel)
    }

    fun noteOff(note: Int, channel: Int = 0) {
        if (note !in 0..127) return
        if (viaOutput()) output.noteOff(note, channel) else synth?.noteOff(note, channel)
    }

    fun program(program: Int, channel: Int) {
        if (viaOutput()) output.programChange(program, channel) else synth?.setProgram(program, channel)
    }

    fun allNotesOff() {
        output.allNotesOff()
        synth?.allNotesOff()
    }

    /** Starts/stops the synth metronome. Returns false when no synth exists (callers then use [click]). */
    fun metronome(settings: MetronomeSettings?): Boolean {
        val s = synth ?: return false
        s.metronome(settings)
        return true
    }

    /** A single metronome click through MIDI out (GM percussion channel) — the fallback when there is no synth. */
    fun click(accent: Boolean, volume: Float = 0.8f) {
        if (!output.isAvailable.value) return
        val vel = ((if (accent) 120 else 85) * volume).toInt().coerceIn(1, 127)
        val note = if (accent) 76 else 77 // hi / low wood block
        output.noteOn(note, vel, PERCUSSION_CHANNEL)
        output.noteOff(note, PERCUSSION_CHANNEL)
    }

    /** Plays [notes] in real time; cancellation silences anything still sounding. */
    suspend fun play(notes: List<PromptNote>, speed: Double = 1.0) {
        if (notes.isEmpty()) return
        data class Ev(val atMs: Double, val on: Boolean, val n: PromptNote)
        val evs = ArrayList<Ev>(notes.size * 2)
        for (n in notes) { evs += Ev(n.startMs / speed, true, n); evs += Ev((n.startMs + n.durMs) / speed, false, n) }
        evs.sortWith(compareBy<Ev>({ it.atMs }, { if (it.on) 1 else 0 }))
        val sounding = HashSet<Pair<Int, Int>>()
        val t0 = nanoTime()
        try {
            for (e in evs) {
                val wait = (e.atMs - (nanoTime() - t0) / 1e6).toLong()
                if (wait > 0) delay(wait)
                if (e.on) { noteOn(e.n.pitch, e.n.velocity, e.n.channel); sounding += e.n.pitch to e.n.channel }
                else { noteOff(e.n.pitch, e.n.channel); sounding -= e.n.pitch to e.n.channel }
            }
        } finally {
            withContext(NonCancellable) { for ((p, c) in sounding) noteOff(p, c) }
        }
    }

    /** Launches [play] in [scope]. */
    fun launchPlay(scope: CoroutineScope, notes: List<PromptNote>, speed: Double = 1.0): Job = scope.launch { play(notes, speed) }

    /**
     * Software metronome used when there is no synth: clicks through MIDI out on each beat until cancelled.
     * [startNanos] is the time of beat 0 (may be in the future for a count-in).
     */
    fun launchClicks(scope: CoroutineScope, startNanos: Long, beatNanos: Long, beatsPerBar: Int, accents: List<Boolean>, volume: Float): Job = scope.launch {
        var beat = 0L
        while (isActive) {
            val at = startNanos + beat * beatNanos
            val wait = (at - nanoTime()) / 1_000_000
            if (wait > 0) delay(wait)
            val inBar = (beat % beatsPerBar).toInt()
            click(isAccent(accents, inBar), volume)
            beat++
        }
    }

    companion object {
        const val PERCUSSION_CHANNEL = 9

        /** A one-element accent list means "accent the downbeat"; longer lists give a per-beat pattern. */
        fun isAccent(accents: List<Boolean>, beatInBar: Int): Boolean =
            if (accents.size <= 1) beatInBar == 0 && accents.firstOrNull() != false else accents[beatInBar % accents.size]
    }
}
