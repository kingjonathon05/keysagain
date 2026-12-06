package app.keysagain.learn

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.home.HomeRoute
import app.keysagain.learn.studio.StudioRoute
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

private fun optional(vararg names: String) = names.map { navArgument(it) { type = NavType.StringType; nullable = true; defaultValue = null } }

/** Registers :feature:learn's routes. */
fun NavGraphBuilder.learnGraph(nav: AppNavigator) {
    composable(Routes.HOME) { HomeRoute(nav) }
    composable(LearnRoutes.STUDIO_PATTERN, arguments = optional(LearnRoutes.ARG_PIECE, LearnRoutes.ARG_EXERCISE, LearnRoutes.ARG_MODE, LearnRoutes.ARG_LESSON)) { StudioRoute(nav) }
    composable(Routes.PLACEMENT) { app.keysagain.learn.placement.PlacementRoute(nav) }
    composable(Routes.PATH) { app.keysagain.learn.path.PathRoute(nav) }
    composable(Routes.LIBRARY) { app.keysagain.learn.library.LibraryRoute(nav) }
    composable(LearnRoutes.GYM_PATTERN, arguments = optional(LearnRoutes.ARG_CATEGORY, LearnRoutes.ARG_LESSON)) { app.keysagain.learn.gym.GymRoute(nav) }
    composable(LearnRoutes.THEORY_PATTERN, arguments = optional(LearnRoutes.ARG_TOPIC, LearnRoutes.ARG_LESSON)) { app.keysagain.learn.theory.TheoryRoute(nav) }
    composable(LearnRoutes.EAR_PATTERN, arguments = optional(LearnRoutes.ARG_TOPIC, LearnRoutes.ARG_LESSON)) { app.keysagain.learn.ear.EarRoute(nav) }
    composable(LearnRoutes.SIGHT_PATTERN, arguments = optional(LearnRoutes.ARG_LEVEL, LearnRoutes.ARG_LESSON)) { app.keysagain.learn.sight.SightReadingRoute(nav) }
    composable(Routes.IMPROV) { app.keysagain.learn.improv.ImprovRoute(nav) }
    composable(LearnRoutes.GAMES_PATTERN, arguments = optional(LearnRoutes.ARG_TOPIC)) { app.keysagain.learn.games.GamesRoute(nav) }
}
