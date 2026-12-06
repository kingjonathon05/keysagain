package app.keysagain.coach

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.keysagain.coach.ui.CoachRoute
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

/** Registers this module's routes: the coach (today's plan, chat, reports and session explanations). */
fun NavGraphBuilder.coachGraph(nav: AppNavigator) {
    composable(Routes.COACH) { CoachRoute(nav) }
}
