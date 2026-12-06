package app.keysagain.importer

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import app.keysagain.importer.findnotes.FindNotesScreen
import app.keysagain.importer.findnotes.SONGS_WISHLIST_ROUTE
import app.keysagain.importer.importing.ImportScreen
import app.keysagain.importer.posture.PostureScreen
import app.keysagain.importer.scan.ScanScreen
import app.keysagain.importer.simplify.SimplifyScreen
import app.keysagain.importer.songs.SongsScreen
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.Routes

/**
 * Registers this module's routes: IMPORT, SCAN, POSTURE, SONGS ("Find Notes": Search / Library / Spotify) and
 * SIMPLIFY ("simplify/{pieceId}"), plus the classic per-song wishlist at [SONGS_WISHLIST_ROUTE].
 */
fun NavGraphBuilder.importerGraph(nav: AppNavigator) {
    composable(Routes.IMPORT) { ImportScreen(nav) }
    composable(Routes.SCAN) { ScanScreen(nav) }
    composable(Routes.POSTURE) { PostureScreen(nav) }
    composable(Routes.SONGS) { FindNotesScreen(nav) }
    composable(SONGS_WISHLIST_ROUTE) { SongsScreen(nav) }
    composable("${Routes.SIMPLIFY}/{pieceId}", arguments = listOf(navArgument("pieceId") { type = NavType.StringType })) { SimplifyScreen(nav) }
}
