package app.keysagain.midi

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.midiGraph(nav: AppNavigator) {
    composable(Routes.CONNECT) { AppScreen("CONNECT", onBack = nav::back) { NotBuiltYet("CONNECT", it) } }
    composable(Routes.CALIBRATE) { AppScreen("CALIBRATE", onBack = nav::back) { NotBuiltYet("CALIBRATE", it) } }
}
