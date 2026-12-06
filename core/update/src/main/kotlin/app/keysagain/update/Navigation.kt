package app.keysagain.update

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.NotBuiltYet
import app.keysagain.ui.Routes

/** Registers this module's routes. Step-zero stub: replace each placeholder with the real screen. */
fun NavGraphBuilder.updateGraph(nav: AppNavigator) {
    composable(Routes.UPDATES) { AppScreen("UPDATES", onBack = nav::back) { NotBuiltYet("UPDATES", it) } }
}
