package app.keysagain.ui

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder

/**
 * FROZEN CONTRACT — navigation. String routes; each owner module exposes one
 * `NavGraphBuilder.xxxGraph(nav: AppNavigator)` that registers its routes. The app shell's NavHost calls them all.
 *
 * Owners: CONNECT/CALIBRATE -> :core:midi; HOME, PLACEMENT, PATH, STUDIO, LIBRARY, GYM, THEORY, EAR,
 * SIGHT_READING, IMPROV, GAMES -> :feature:learn; COACH -> :feature:coach; IMPORT, SCAN, POSTURE, SONGS,
 * SIMPLIFY -> :feature:importer; PROGRESS, REPERTOIRE -> :feature:progress; UPDATES -> :core:update;
 * CONNECTIONS (Spotify/Claude/Hermes/backend) -> :core:remote; SETTINGS -> :app.
 */
object Routes {
    const val HOME = "home"
    const val CONNECT = "connect"
    const val CALIBRATE = "calibrate"
    const val PLACEMENT = "placement"
    const val PATH = "path"
    /** studio?pieceId={pieceId}&exercise={exerciseJson}&mode={mode} */
    const val STUDIO = "studio"
    fun studio(pieceId: String? = null, exerciseJson: String? = null, mode: String? = null): String =
        buildString {
            append(STUDIO)
            val q = listOfNotNull(pieceId?.let { "pieceId=${enc(it)}" }, exerciseJson?.let { "exercise=${enc(it)}" }, mode?.let { "mode=$it" })
            if (q.isNotEmpty()) append("?").append(q.joinToString("&"))
        }
    const val LIBRARY = "library"
    const val GYM = "gym"
    const val THEORY = "theory"
    const val EAR = "ear"
    const val SIGHT_READING = "sightreading"
    const val IMPROV = "improv"
    const val GAMES = "games"
    const val COACH = "coach"
    const val IMPORT = "import"
    const val SCAN = "scan"
    const val POSTURE = "posture"
    const val SONGS = "songs"
    /** simplify/{pieceId} */
    const val SIMPLIFY = "simplify"
    fun simplify(pieceId: String) = "$SIMPLIFY/${enc(pieceId)}"
    const val PROGRESS = "progress"
    const val REPERTOIRE = "repertoire"
    const val UPDATES = "updates"
    const val CONNECTIONS = "connections"
    const val SETTINGS = "settings"

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}

/** Thin wrapper so feature modules don't depend on the app's NavController setup details. */
class AppNavigator(val controller: NavController) {
    fun go(route: String) = controller.navigate(route) { launchSingleTop = true }
    fun back() { if (!controller.popBackStack()) controller.navigate(Routes.HOME) }
    fun home() = controller.navigate(Routes.HOME) { popUpTo(Routes.HOME) { inclusive = true } }
}

typealias GraphRegistrar = NavGraphBuilder.(AppNavigator) -> Unit
