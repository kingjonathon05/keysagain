package app.keysagain

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.keysagain.coach.coachGraph
import app.keysagain.importer.importerGraph
import app.keysagain.learn.learnGraph
import app.keysagain.midi.midiGraph
import app.keysagain.model.NoteInput
import app.keysagain.model.ProfileRepository
import app.keysagain.progress.progressGraph
import app.keysagain.remote.remoteGraph
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.KeysAgainTheme
import app.keysagain.ui.LocalKeyNav
import app.keysagain.ui.Routes
import app.keysagain.update.updateGraph
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var noteInput: NoteInput
    @Inject lateinit var profiles: ProfileRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val keyNav = KeyNavMapper(noteInput, profiles).intents(lifecycleScope)
        setContent {
            KeysAgainTheme {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNavigator(controller) }
                CompositionLocalProvider(LocalKeyNav provides keyNav) {
                    NavHost(controller, startDestination = Routes.HOME) {
                        learnGraph(nav)
                        midiGraph(nav)
                        coachGraph(nav)
                        importerGraph(nav)
                        progressGraph(nav)
                        updateGraph(nav)
                        remoteGraph(nav)
                        composable(Routes.SETTINGS) { SettingsScreen(nav) }
                    }
                }
            }
        }
    }

}
