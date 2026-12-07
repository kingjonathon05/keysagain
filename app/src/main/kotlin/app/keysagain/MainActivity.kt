package app.keysagain

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.keysagain.coach.coachGraph
import app.keysagain.data.progress.ProgressEngine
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
import app.keysagain.update.work.UpdateNotifier
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var noteInput: NoteInput
    @Inject lateinit var profiles: ProfileRepository
    @Inject lateinit var progress: ProgressEngine

    /** A route asked for by a notification (e.g. the update notification opens Routes.UPDATES). */
    private val pendingRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) pendingRoute.value = routeFrom(intent)
        // Widget and watch tile show fresh streak/minutes from launch, not only after the next saved session.
        progress.notifyListeners()
        val keyNav = KeyNavMapper(noteInput, profiles).intents(lifecycleScope)
        setContent {
            KeysAgainTheme {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNavigator(controller) }
                val route = pendingRoute.value
                LaunchedEffect(route) {
                    if (route != null) {
                        nav.goNow(route)
                        pendingRoute.value = null
                    }
                }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        routeFrom(intent)?.let { pendingRoute.value = it }
    }

    private fun routeFrom(intent: Intent?): String? {
        if (intent == null) return null
        // Debug builds only: `adb shell am start -n app.keysagain/.MainActivity --es keysagain.route <route>` opens any screen.
        if (BuildConfig.DEBUG) intent.getStringExtra("keysagain.route")?.let { return it }
        if (intent.data?.scheme == "keysagain" && intent.data?.host == "connections") return Routes.CONNECTIONS
        // Find Notes "find all" finished notification.
        if (intent.getStringExtra("keysagain.open")?.startsWith("find-notes") == true) return Routes.SONGS
        return intent.getStringExtra(UpdateNotifier.EXTRA_OPEN_ROUTE)?.takeIf { it == Routes.UPDATES }
    }
}
