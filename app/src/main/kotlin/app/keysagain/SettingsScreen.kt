package app.keysagain

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Routes

@Composable
fun SettingsScreen(nav: AppNavigator) {
    AppScreen("Settings", onBack = nav::back) { pad ->
        Column(Modifier.padding(pad)) {
            listOf(
                "Keyboard and connection" to Routes.CONNECT,
                "Calibration" to Routes.CALIBRATE,
                "Spotify, Claude and Hermes" to Routes.CONNECTIONS,
                "Updates" to Routes.UPDATES,
            ).forEach { (label, route) ->
                ListItem(headlineContent = { Text(label) }, modifier = Modifier.clickable { nav.go(route) })
            }
            ListItem(headlineContent = { Text("Version") }, supportingContent = { Text(BuildConfig.VERSION_NAME) })
        }
    }
}
