package app.keysagain.update

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes
import app.keysagain.update.ui.UpdatesScreen

/** Registers this module's routes: Routes.UPDATES. The home banner is [app.keysagain.update.ui.UpdateBanner]. */
fun NavGraphBuilder.updateGraph(nav: AppNavigator) {
    composable(Routes.UPDATES) { UpdatesScreen(nav) }
}
