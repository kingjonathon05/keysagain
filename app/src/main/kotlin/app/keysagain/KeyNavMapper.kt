package app.keysagain

import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteInput
import app.keysagain.model.ProfileRepository
import app.keysagain.ui.KeyNav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Lowest C = Back, highest C = Confirm, C# above lowest C = Previous, B below highest C = Next, else Key(note).
 *
 * The four navigation keys only act on a deliberate press: held for [HOLD_MS] on their own, with no other key
 * held and no other key played in the [QUIET_MS] before. Playing music (a bass C in a piece, the last chord of a
 * take, warming up on a menu) never navigates; such presses come through as Key(note) instead.
 */
class KeyNavMapper(private val input: NoteInput, private val profiles: ProfileRepository) {
    fun intents(scope: CoroutineScope): SharedFlow<KeyNav> {
        val active = combine(profiles.profile, profiles.keyboardProfiles) { p, list ->
            list.find { it.id == p.activeKeyboardProfileId } ?: list.firstOrNull()
        }.stateIn(scope, SharingStarted.Eagerly, null)
        return navIntents(input.events) { active.value }.shareIn(scope, SharingStarted.Eagerly)
    }

    private class Pending(val note: Int, val velocity: Int, val job: Job)

    companion object {
        const val HOLD_MS = 450L
        const val QUIET_MS = 1_000L

        /** The navigation meaning of [note] on [profile]'s keyboard, or null for an ordinary key. */
        fun navFor(note: Int, profile: KeyboardProfile?): KeyNav? {
            val low = profile?.lowestNote ?: 36
            val high = profile?.highestNote ?: 96
            val lowC = low + (12 - low % 12) % 12
            val highC = high - high % 12
            return when (note) {
                lowC -> KeyNav.Back
                highC -> KeyNav.Confirm
                lowC + 1 -> KeyNav.Previous
                highC - 1 -> KeyNav.Next
                else -> null
            }
        }

        fun navIntents(events: Flow<NoteEvent>, profile: () -> KeyboardProfile?): Flow<KeyNav> = channelFlow {
            val held = mutableSetOf<Int>()
            var lastOtherOnNanos: Long? = null
            var pending: Pending? = null

            /** A pending hold turns back into an ordinary note when interrupted. */
            fun dropPending() {
                val p = pending ?: return
                pending = null
                p.job.cancel()
                trySend(KeyNav.Key(p.note, p.velocity))
            }

            events.collect { e ->
                when (e) {
                    is NoteEvent.NoteOn -> {
                        dropPending()
                        val nav = navFor(e.note, profile())
                        val last = lastOtherOnNanos
                        val quiet = last == null || e.timeNanos - last >= QUIET_MS * 1_000_000
                        if (nav != null && held.isEmpty() && quiet) {
                            val note = e.note
                            val job = launch {
                                delay(HOLD_MS)
                                if (pending?.note == note) {
                                    pending = null
                                    send(nav)
                                }
                            }
                            pending = Pending(note, e.velocity, job)
                        } else {
                            lastOtherOnNanos = e.timeNanos
                            send(KeyNav.Key(e.note, e.velocity))
                        }
                        held += e.note
                    }
                    is NoteEvent.NoteOff -> {
                        held -= e.note
                        // Released before the hold time: a played note, not a command.
                        if (pending?.note == e.note) {
                            lastOtherOnNanos = e.timeNanos
                            dropPending()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}
