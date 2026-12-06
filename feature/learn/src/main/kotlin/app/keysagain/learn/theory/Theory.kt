package app.keysagain.learn.theory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LinearScale
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Stairs
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.learn.common.Clef
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.common.MiniStaff
import app.keysagain.learn.common.ModuleCard
import app.keysagain.learn.music.ChordIdentifier
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.Notes
import app.keysagain.learn.quiz.QuizHostViewModel
import app.keysagain.learn.quiz.Topic
import app.keysagain.learn.quiz.TopicInfo
import app.keysagain.learn.quiz.TopicQuizScreen
import app.keysagain.model.Mode
import app.keysagain.model.SessionMode
import app.keysagain.notation.PianoKeyboardView
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChordReading(
    val held: List<Int>,
    val symbol: String?,
    val quality: String?,
    val roman: String?,
    val exact: Boolean,
    val key: Key,
    val history: List<String>,
)

/** Live chord identifier logic (pure, for tests). */
object ChordReader {
    fun read(held: Set<Int>, key: Key, history: List<String>): ChordReading {
        val sorted = held.sorted()
        val r = ChordIdentifier.identify(sorted)
        val symbol = r?.chord?.symbol(key.preferFlats)
        return ChordReading(sorted, symbol, r?.chord?.quality?.displayName, r?.let { ChordIdentifier.romanNumeral(it.chord, key) }, r?.exact ?: false, key, history)
    }
}

@HiltViewModel
class TheoryViewModel @Inject constructor(s: LearnServices, savedState: SavedStateHandle) :
    QuizHostViewModel(s, SessionMode.THEORY, savedState.get<String>(LearnRoutes.ARG_LESSON)) {
    val initialTopic: String? = savedState.get<String>(LearnRoutes.ARG_TOPIC)
    private val key = MutableStateFlow(Key(0, Mode.MAJOR))
    private val history = MutableStateFlow<List<String>>(emptyList())

    val chord: StateFlow<ChordReading> = combine(s.input.heldNotes, key, history) { held, k, h -> ChordReader.read(held, k, h) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChordReader.read(emptySet(), Key(0, Mode.MAJOR), emptyList()))

    init {
        topicFor(initialTopic)?.let { selectTopic(it) }
        // Remember each new chord that is fully named, for the progression strip.
        viewModelScope.launch {
            chord.collect { c ->
                val sym = c.symbol ?: return@collect
                val entry = "$sym|${c.roman}"
                if (c.exact && history.value.lastOrNull() != entry) history.value = (history.value + entry).takeLast(12)
            }
        }
    }

    fun setKey(k: Key) { key.value = k }
    fun clearHistory() { history.value = emptyList() }

    companion object {
        fun topicFor(arg: String?): Topic? = when (arg?.lowercase()) {
            "notes" -> Topic.NOTE_NAMES
            "intervals" -> Topic.INTERVALS
            "keys", "keysignatures" -> Topic.KEY_SIGNATURES
            "circle" -> Topic.CIRCLE_OF_FIFTHS
            "chords" -> Topic.CHORDS
            "cadences" -> Topic.CADENCES
            "roman" -> Topic.ROMAN_NUMERALS
            "symbols" -> Topic.CHORD_SYMBOLS
            else -> null
        }
    }
}

private val theoryTopics = listOf(
    TopicInfo(Topic.NOTE_NAMES, "Find any note fast", "Every white key has a letter A–G; the black keys are sharps or flats of their neighbours. C sits just left of each pair of black keys, and middle C (C4) is the one nearest the centre of your keyboard.", Icons.Filled.Piano),
    TopicInfo(Topic.INTERVALS, "Seconds to octaves", "An interval is the distance between two notes, counted in semitones. Major 3rd = 4, perfect 5th = 7, octave = 12. Build each one up (or down) from the shown note.", Icons.Filled.Stairs),
    TopicInfo(Topic.KEY_SIGNATURES, "Sharps, flats and tonics", "Sharps arrive in the order F C G D A E B; flats in reverse. For a sharp key, the tonic is a semitone above the last sharp; for flats, it is the second-last flat.", Icons.Filled.Key),
    TopicInfo(Topic.CIRCLE_OF_FIFTHS, "Neighbouring keys", "Clockwise steps go up a fifth and add a sharp; anticlockwise go down a fifth and add a flat. Each major key shares its signature with the minor a minor 3rd below.", Icons.Filled.Hub),
    TopicInfo(Topic.CHORDS, "Triads, sevenths, inversions", "A major triad is root + 4 + 3 semitones; minor is root + 3 + 4. Sevenths add another third. Inversions put the 3rd or 5th in the bass.", Icons.Filled.Album),
    TopicInfo(Topic.CADENCES, "How phrases end", "Perfect: V–I. Plagal: IV–I (the 'amen'). Imperfect: ends on V. Interrupted: V–vi, a surprise.", Icons.Filled.LinearScale),
    TopicInfo(Topic.ROMAN_NUMERALS, "Chords by function", "Roman numerals name chords by scale degree: upper case for major, lower case for minor, ° for diminished. In C: I = C, ii = Dm, V7 = G7.", Icons.Filled.TextFields),
    TopicInfo(Topic.CHORD_SYMBOLS, "Read lead-sheet symbols", "Lead sheets write chords as symbols: Cm7, F#dim, Bbmaj7, G/B. Play each one in any voicing.", Icons.Filled.Tag),
)

@Composable
fun TheoryRoute(nav: AppNavigator, vm: TheoryViewModel = hiltViewModel()) {
    var identifier by rememberSaveable { mutableStateOf(vm.initialTopic == "identify") }
    TopicQuizScreen(
        title = "Theory", topics = theoryTopics, vm = vm, onBack = nav::back,
        extraTiles = { ModuleCard("Live chord identifier", "Play anything: see the chord and its function", Icons.Filled.Album, onClick = { identifier = true }) },
        extraContent = { ChordIdentifierPane(vm) },
        showExtra = identifier, onCloseExtra = { identifier = false },
    )
}

@Composable
private fun ChordIdentifierPane(vm: TheoryViewModel) {
    val reading by vm.chord.collectAsStateWithLifecycle()
    val fb = LocalFeedbackColors.current
    LaunchedEffect(Unit) { vm.clearHistory() }
    Column(Modifier.fillMaxSize().padding(Spacing.m), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Key", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            items(Key.ALL) { k -> FilterChip(selected = k == reading.key, onClick = { vm.setKey(k) }, label = { Text(k.shortName) }) }
        }
        Text(reading.symbol ?: if (reading.held.isEmpty()) "Play a chord" else "…", style = MaterialTheme.typography.displaySmall)
        Text(listOfNotNull(reading.quality, reading.roman?.let { "$it in ${reading.key.name}" }).joinToString(" · ").ifEmpty { " " },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (reading.held.isNotEmpty()) Text(reading.held.joinToString("  ") { Notes.name(it, reading.key.preferFlats) }, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.widthIn(max = 520.dp).fillMaxWidth().height(140.dp)) {
            MiniStaff(listOf(reading.held.filter { it >= 60 }), Clef.TREBLE, Modifier.weight(1f).height(140.dp), preferFlats = reading.key.preferFlats)
            MiniStaff(listOf(reading.held.filter { it < 60 }), Clef.BASS, Modifier.weight(1f).height(140.dp), preferFlats = reading.key.preferFlats)
        }
        if (reading.history.isNotEmpty()) {
            Text("Progression", style = MaterialTheme.typography.labelMedium)
            Text(reading.history.joinToString("  →  ") { it.replace("|", " ") }, style = MaterialTheme.typography.bodyLarge)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        PianoKeyboardView(36, 84, reading.held.associateWith { fb.keyHighlight }, Modifier.fillMaxWidth().height(100.dp), labels = true)
    }
}
