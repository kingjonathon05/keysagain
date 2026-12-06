package app.keysagain.learn.ear

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.common.LearnServices
import app.keysagain.learn.quiz.QuizHostViewModel
import app.keysagain.learn.quiz.Topic
import app.keysagain.learn.quiz.TopicInfo
import app.keysagain.learn.quiz.TopicQuizScreen
import app.keysagain.model.SessionMode
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Ear training: every prompt is played by the app (keyboard speakers or synth) and answered by playing. */
@HiltViewModel
class EarViewModel @Inject constructor(s: LearnServices, savedState: SavedStateHandle) :
    QuizHostViewModel(s, SessionMode.EAR, savedState.get<String>(LearnRoutes.ARG_LESSON), retries = 1) {
    val canHear: Boolean = s.sound.canPlay

    init { topicFor(savedState.get<String>(LearnRoutes.ARG_TOPIC))?.let { selectTopic(it) } }

    companion object {
        fun topicFor(arg: String?): Topic? = when (arg?.lowercase()) {
            "intervals" -> Topic.EAR_INTERVALS
            "chords" -> Topic.EAR_CHORDS
            "progressions" -> Topic.EAR_PROGRESSIONS
            "dictation" -> Topic.EAR_DICTATION
            "echo", "callresponse" -> Topic.EAR_CALL_RESPONSE
            else -> null
        }
    }
}

private val earTopics = listOf(
    TopicInfo(Topic.EAR_INTERVALS, "Hear two notes, find the top one", "You'll hear two notes. The lower one is named; find the upper one on the keys. Sing it first — it helps. Big intervals come later.", Icons.Filled.Hearing),
    TopicInfo(Topic.EAR_CHORDS, "Major, minor, diminished…", "A chord is played broken, then together. Play it back from the given root: listen for the bright major 3rd or the darker minor 3rd.", Icons.Filled.GraphicEq),
    TopicInfo(Topic.EAR_PROGRESSIONS, "Follow the bass line", "Four chords in a known key. Play the bass note of each in order — the root of I, IV, V or vi.", Icons.AutoMirrored.Filled.QueueMusic),
    TopicInfo(Topic.EAR_DICTATION, "Hear a melody, play it back", "A short tune starting on the named note. Play it back note for note; you get a second try.", Icons.Filled.MusicNote),
    TopicInfo(Topic.EAR_CALL_RESPONSE, "Echo notes and rhythm", "Hear it, play it back — this time the rhythm counts too (any steady tempo is fine).", Icons.Filled.Campaign),
)

@Composable
fun EarRoute(nav: AppNavigator, vm: EarViewModel = hiltViewModel()) {
    TopicQuizScreen(
        title = "Ear training", topics = earTopics, vm = vm, onBack = nav::back,
        extraTiles = if (vm.canHear) null else ({
            Card { Text("No sound output yet: connect a keyboard with MIDI out or turn on the app's synth so you can hear the prompts.", Modifier.padding(Spacing.m), style = MaterialTheme.typography.bodyMedium) }
        }),
    )
}
