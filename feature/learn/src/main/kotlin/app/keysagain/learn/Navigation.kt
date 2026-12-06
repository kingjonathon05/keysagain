package app.keysagain.learn

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.learnGraph(nav: AppNavigator) {
    composable(Routes.HOME) { AppScreen("Keys Again", onBack = null) { NotBuiltYet("HOME", it) } }
    composable(Routes.PLACEMENT) { AppScreen("PLACEMENT", onBack = nav::back) { NotBuiltYet("PLACEMENT", it) } }
    composable(Routes.PATH) { AppScreen("PATH", onBack = nav::back) { NotBuiltYet("PATH", it) } }
    composable(Routes.STUDIO) { AppScreen("STUDIO", onBack = nav::back) { NotBuiltYet("STUDIO", it) } }
    composable(Routes.LIBRARY) { AppScreen("LIBRARY", onBack = nav::back) { NotBuiltYet("LIBRARY", it) } }
    composable(Routes.GYM) { AppScreen("GYM", onBack = nav::back) { NotBuiltYet("GYM", it) } }
    composable(Routes.THEORY) { AppScreen("THEORY", onBack = nav::back) { NotBuiltYet("THEORY", it) } }
    composable(Routes.EAR) { AppScreen("EAR", onBack = nav::back) { NotBuiltYet("EAR", it) } }
    composable(Routes.SIGHT_READING) { AppScreen("SIGHT_READING", onBack = nav::back) { NotBuiltYet("SIGHT_READING", it) } }
    composable(Routes.IMPROV) { AppScreen("IMPROV", onBack = nav::back) { NotBuiltYet("IMPROV", it) } }
    composable(Routes.GAMES) { AppScreen("GAMES", onBack = nav::back) { NotBuiltYet("GAMES", it) } }
}
