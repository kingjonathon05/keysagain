package app.keysagain

import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteInput
import app.keysagain.model.ProfileRepository
import app.keysagain.ui.KeyNav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn

/** Lowest C = Back, highest C = Confirm, C# above lowest C = Previous, B below highest C = Next, else Key(note). */
class KeyNavMapper(private val input: NoteInput, private val profiles: ProfileRepository) {
    fun intents(scope: CoroutineScope): SharedFlow<KeyNav> {
        val active = combine(profiles.profile, profiles.keyboardProfiles) { p, list ->
            list.find { it.id == p.activeKeyboardProfileId } ?: list.firstOrNull()
        }.stateIn(scope, SharingStarted.Eagerly, null)
        return input.events.filterIsInstance<NoteEvent.NoteOn>()
            .map { map(it, active.value) }
            .shareIn(scope, SharingStarted.Eagerly)
    }

    companion object {
        fun map(on: NoteEvent.NoteOn, profile: KeyboardProfile?): KeyNav {
            val low = profile?.lowestNote ?: 36
            val high = profile?.highestNote ?: 96
            val lowC = low + (12 - low % 12) % 12
            val highC = high - high % 12
            return when (on.note) {
                lowC -> KeyNav.Back
                highC -> KeyNav.Confirm
                lowC + 1 -> KeyNav.Previous
                highC - 1 -> KeyNav.Next
                else -> KeyNav.Key(on.note, on.velocity)
            }
        }
    }
}
