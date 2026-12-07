package app.keysagain.update.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.ui.Spacing

/**
 * "Update available" banner for the home screen. Renders nothing unless a newer release exists on the user's
 * channel and they haven't dismissed it. The check itself runs on app launch and daily (WorkManager), so this
 * composable never hits the network.
 *
 * Integration (home screen, :feature:learn): add `implementation(project(":core:update"))`, then
 * ```
 * UpdateBanner(onOpen = { nav.go(Routes.UPDATES) }, modifier = Modifier.padding(horizontal = 16.dp))
 * ```
 * The release notes, download and install all happen on Routes.UPDATES.
 */
@Composable
fun UpdateBanner(onOpen: () -> Unit, modifier: Modifier = Modifier, vm: UpdateBannerViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val update = state.update
    AnimatedVisibility(visible = state.showBanner && update != null, modifier = modifier) {
        if (update == null) return@AnimatedVisibility
        Card(
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.m, bottom = Spacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Icon(Icons.Filled.SystemUpdate, contentDescription = null)
                    Column(Modifier.weight(1f)) {
                        Text("Update available", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Keys Again ${update.version}" + if (update.isPreRelease) " (beta)" else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                // Actions on their own row so the title never gets squeezed into a narrow column.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = vm::dismiss) { Text("Later") }
                    TextButton(onClick = onOpen) { Text("See what's new") }
                }
            }
        }
    }
}
