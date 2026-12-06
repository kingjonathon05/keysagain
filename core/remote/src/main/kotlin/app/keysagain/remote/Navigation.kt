package app.keysagain.remote

import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.remote.ui.ConnectionsScreen
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

/** Registers this module's routes: CONNECTIONS (backend pairing, Spotify, Claude app and Hermes setup). */
fun NavGraphBuilder.remoteGraph(nav: AppNavigator) {
    composable(Routes.CONNECTIONS) { ConnectionsScreen(hiltViewModel(), onBack = nav::back) }
}
