package app.keysagain.midi

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.midi.ui.CalibrateScreen
import app.keysagain.midi.ui.ConnectScreen
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

/** Registers this module's routes: the keyboard connection screen and the setup / calibration wizard. */
fun NavGraphBuilder.midiGraph(nav: AppNavigator) {
    composable(Routes.CONNECT) { ConnectScreen(nav) }
    composable(Routes.CALIBRATE) { CalibrateScreen(nav) }
}
