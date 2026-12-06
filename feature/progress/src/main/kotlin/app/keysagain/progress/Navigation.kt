package app.keysagain.progress

import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.progress.ui.ProgressScreen
import app.keysagain.progress.ui.ProgressViewModel
import app.keysagain.progress.ui.RepertoireScreen
import app.keysagain.progress.ui.RepertoireViewModel
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

/** Registers PROGRESS and REPERTOIRE. */
fun NavGraphBuilder.progressGraph(nav: AppNavigator) {
    composable(Routes.PROGRESS) {
        val vm: ProgressViewModel = hiltViewModel()
        ProgressScreen(vm, onBack = nav::back, onOpenRepertoire = { nav.go(Routes.REPERTOIRE) })
    }
    composable(Routes.REPERTOIRE) {
        val vm: RepertoireViewModel = hiltViewModel()
        RepertoireScreen(vm, onBack = nav::back, onNavigate = nav::go)
    }
}
