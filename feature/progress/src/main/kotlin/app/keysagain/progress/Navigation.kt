package app.keysagain.progress

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.progressGraph(nav: AppNavigator) {
    composable(Routes.PROGRESS) { AppScreen("PROGRESS", onBack = nav::back) { NotBuiltYet("PROGRESS", it) } }
    composable(Routes.REPERTOIRE) { AppScreen("REPERTOIRE", onBack = nav::back) { NotBuiltYet("REPERTOIRE", it) } }
}
