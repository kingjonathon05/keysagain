package app.keysagain.importer

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.importerGraph(nav: AppNavigator) {
    composable(Routes.IMPORT) { AppScreen("IMPORT", onBack = nav::back) { NotBuiltYet("IMPORT", it) } }
    composable(Routes.SCAN) { AppScreen("SCAN", onBack = nav::back) { NotBuiltYet("SCAN", it) } }
    composable(Routes.POSTURE) { AppScreen("POSTURE", onBack = nav::back) { NotBuiltYet("POSTURE", it) } }
    composable(Routes.SONGS) { AppScreen("SONGS", onBack = nav::back) { NotBuiltYet("SONGS", it) } }
    composable(Routes.SIMPLIFY) { AppScreen("SIMPLIFY", onBack = nav::back) { NotBuiltYet("SIMPLIFY", it) } }
}
