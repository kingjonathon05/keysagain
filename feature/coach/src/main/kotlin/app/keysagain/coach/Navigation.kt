package app.keysagain.coach

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.coachGraph(nav: AppNavigator) {
    composable(Routes.COACH) { AppScreen("COACH", onBack = nav::back) { NotBuiltYet("COACH", it) } }
}
