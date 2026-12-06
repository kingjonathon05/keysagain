package app.keysagain.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * FROZEN CONTRACT — "the keyboard is the controller".
 * The app shell turns live notes into [KeyNav] intents using the active keyboard profile:
 * lowest C = Back, highest C = Confirm, everything else = Key(note). Screens collect
 * [LocalKeyNav] with [OnKeyNav]. Answer screens (theory, ear, flashcards) use Key(note).
 * Back/Confirm are only produced when no scoring run is active (practice owns every key then).
 */
sealed interface KeyNav {
    data object Back : KeyNav
    data object Confirm : KeyNav
    /** Next/previous item (the C# just above the lowest C / the B just below the highest C). */
    data object Next : KeyNav
    data object Previous : KeyNav
    data class Key(val note: Int, val velocity: Int) : KeyNav
}

val LocalKeyNav = staticCompositionLocalOf<Flow<KeyNav>> { emptyFlow() }

@Composable
fun OnKeyNav(handler: (KeyNav) -> Unit) {
    val flow = LocalKeyNav.current
    val h = rememberUpdatedState(handler)
    LaunchedEffect(flow) { flow.collect { h.value(it) } }
}
