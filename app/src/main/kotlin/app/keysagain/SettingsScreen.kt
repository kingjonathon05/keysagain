package app.keysagain

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes

private data class SettingsEntry(val label: String, val detail: String, val route: String)

private val entries = listOf(
    SettingsEntry("Keyboard and connection", "USB, Bluetooth, microphone, keyboard profiles", Routes.CONNECT),
    SettingsEntry("Calibration", "Key range, latency and touch for this keyboard", Routes.CALIBRATE),
    SettingsEntry("Daily goal and reminders", "Minutes per day, reminder time, stats", Routes.PROGRESS),
    SettingsEntry("Repertoire reviews", "Pieces due for spaced-repetition review", Routes.REPERTOIRE),
    SettingsEntry("Placement test", "Find your level again and reset your stage", Routes.PLACEMENT),
    SettingsEntry("Hand posture camera", "Check hand shape with the front camera", Routes.POSTURE),
    SettingsEntry("Spotify, Claude and Hermes", "Backend pairing, sync, wishlist, MCP setup", Routes.CONNECTIONS),
    SettingsEntry("Coach", "Daily plan, chat and weekly reports", Routes.COACH),
    SettingsEntry("Updates", "Check for new versions, beta channel, rollback", Routes.UPDATES),
)

@Composable
fun SettingsScreen(nav: AppNavigator) {
    var selected by remember { mutableIntStateOf(-1) }
    OnKeyNav { k ->
        when (k) {
            KeyNav.Next -> selected = (selected + 1).mod(entries.size)
            KeyNav.Previous -> selected = (selected - 1).mod(entries.size)
            KeyNav.Confirm -> entries.getOrNull(selected)?.let { nav.go(it.route) }
            else -> Unit
        }
    }
    AppScreen("Settings", onBack = nav::back) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            entries.forEachIndexed { i, e ->
                ListItem(
                    headlineContent = { Text(e.label) },
                    supportingContent = { Text(e.detail) },
                    colors = if (i == selected) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
                    modifier = Modifier.clickable { nav.go(e.route) },
                )
            }
            ListItem(headlineContent = { Text("Version") }, supportingContent = { Text(BuildConfig.VERSION_NAME) })
        }
    }
}
