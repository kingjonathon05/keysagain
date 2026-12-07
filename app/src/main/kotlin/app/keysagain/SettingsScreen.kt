package app.keysagain

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import app.keysagain.ui.readableWidth

private data class SettingsEntry(val label: String, val detail: String, val icon: ImageVector, val route: String)
private data class SettingsGroup(val title: String, val entries: List<SettingsEntry>)

private val groups = listOf(
    SettingsGroup(
        "Your keyboard",
        listOf(
            SettingsEntry("Keyboard and connection", "USB, Bluetooth or the microphone", Icons.Filled.Piano, Routes.CONNECT),
            SettingsEntry("Set up your keyboard", "Key range, timing and touch", Icons.Filled.Tune, Routes.CALIBRATE),
            SettingsEntry("Hand posture camera", "Check your hand shape with the camera", Icons.Filled.Camera, Routes.POSTURE),
        ),
    ),
    SettingsGroup(
        "Practice",
        listOf(
            SettingsEntry("Daily goal and reminders", "Minutes per day, reminder time and stats", Icons.Filled.Flag, Routes.PROGRESS),
            SettingsEntry("Repertoire reviews", "Pieces that are due for a refresh", Icons.Filled.EventRepeat, Routes.REPERTOIRE),
            SettingsEntry("Placement test", "Find your level again", Icons.Filled.School, Routes.PLACEMENT),
            SettingsEntry("Coach", "Daily plan, chat and weekly reports", Icons.Filled.SmartToy, Routes.COACH),
        ),
    ),
    SettingsGroup(
        "App",
        listOf(
            SettingsEntry("Connections", "Your Keys Again server, Spotify and Claude", Icons.Filled.Cloud, Routes.CONNECTIONS),
            SettingsEntry("Updates", "New versions and the beta channel", Icons.Filled.SystemUpdate, Routes.UPDATES),
        ),
    ),
)
private val entries = groups.flatMap { it.entries }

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
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.readableWidth().fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Spacing.l)) {
                groups.forEachIndexed { gi, group ->
                    if (gi > 0) HorizontalDivider(Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s))
                    Text(
                        group.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = Spacing.m, end = Spacing.m, top = Spacing.m, bottom = Spacing.xs),
                    )
                    group.entries.forEach { e ->
                        val i = entries.indexOf(e)
                        ListItem(
                            headlineContent = { Text(e.label) },
                            supportingContent = { Text(e.detail) },
                            leadingContent = { Icon(e.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            colors = ListItemDefaults.colors(
                                containerColor = if (i == selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            ),
                            modifier = Modifier.clickable { nav.go(e.route) },
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s))
                ListItem(
                    headlineContent = { Text("Version") },
                    supportingContent = { Text(BuildConfig.VERSION_NAME) },
                    leadingContent = { Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}
