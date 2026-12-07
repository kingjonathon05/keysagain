package app.keysagain.update.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import app.keysagain.update.GitHubRepo
import app.keysagain.update.Release
import app.keysagain.update.ReleaseChannel
import app.keysagain.update.data.CheckProblem
import app.keysagain.update.data.UpdateState
import app.keysagain.update.install.InstallState
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.KeyNav
import app.keysagain.ui.NumericStyle
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Routes.UPDATES: current version, one-tap update, beta channel, and the rollback list. */
@Composable
fun UpdatesScreen(nav: AppNavigator, vm: UpdatesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val install by vm.install.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = LocalUriHandler.current

    LifecycleResumeEffect(vm) {
        vm.onResume()
        onPauseOrDispose { }
    }
    // Android's "Do you want to install this update?" must be started from the foreground.
    LaunchedEffect(install) {
        val s = install
        if (s is InstallState.AwaitingConfirmation) {
            context.launch(s.intent)
            vm.confirmationShown()
        }
    }

    val actions = UpdateActions(
        check = vm::checkNow,
        install = vm::installUpdate,
        cancel = vm::cancelInstall,
        dismissError = vm::dismissInstallError,
        openPermissionSettings = { context.launch(vm.permissionSettingsIntent()) },
        setBeta = vm::setBeta,
        select = vm::select,
        openPage = { url -> runCatching { uri.openUri(url) } },
        downloadOlder = vm::downloadForRollback,
        viewDownloads = { context.launch(vm.viewDownloadsIntent()) },
        openAppSettings = { context.launch(vm.appSettingsIntent()) },
        messageShown = vm::messageShown,
    )

    OnKeyNav { key ->
        when (key) {
            KeyNav.Confirm -> primaryAction(state, install, actions)
            KeyNav.Next -> vm.moveSelection(1)
            KeyNav.Previous -> vm.moveSelection(-1)
            else -> Unit
        }
    }

    AppScreen(
        title = "Updates",
        onBack = nav::back,
        actions = {
            if (state.checking) CircularProgressIndicator(Modifier.padding(end = Spacing.m).size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = vm::checkNow) { Icon(Icons.Filled.Refresh, contentDescription = "Check for updates") }
        },
    ) { pad ->
        val wide = currentWindowAdaptiveInfoV2().windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
        if (wide) {
            Row(Modifier.fillMaxSize().padding(pad), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    mainSections(state, install, message, actions)
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    rollbackSection(state, selected, actions)
                }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(pad),
                state = rememberLazyListState(),
                contentPadding = PaddingValues(Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                mainSections(state, install, message, actions)
                rollbackSection(state, selected, actions)
            }
        }
    }
}

private class UpdateActions(
    val check: () -> Unit,
    val install: () -> Unit,
    val cancel: () -> Unit,
    val dismissError: () -> Unit,
    val openPermissionSettings: () -> Unit,
    val setBeta: (Boolean) -> Unit,
    val select: (String) -> Unit,
    val openPage: (String) -> Unit,
    val downloadOlder: (Release) -> Unit,
    val viewDownloads: () -> Unit,
    val openAppSettings: () -> Unit,
    val messageShown: () -> Unit,
)

private fun primaryAction(state: UpdateState, install: InstallState, a: UpdateActions) {
    when (install) {
        is InstallState.NeedsPermission -> a.openPermissionSettings()
        is InstallState.Failed -> if (install.canRetry && state.update != null) a.install() else a.dismissError()
        InstallState.Idle -> if (state.update != null) a.install() else a.check()
        else -> Unit
    }
}

private fun Context.launch(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    } catch (_: SecurityException) {
    }
}

private fun LazyListScope.mainSections(state: UpdateState, install: InstallState, message: String?, a: UpdateActions) {
    if (message != null) item("message") {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = a.messageShown) { Text("OK") }
            }
        }
    }
    item("status") { StatusCard(state, a) }
    if (state.installed.isDebuggable) item("debug") {
        InfoCard(
            title = "This is a development build",
            body = "Releases can't be installed over a development build. " +
                "Uninstall this build and install the latest release once; after that, updates install from here.",
        )
    }
    val update = state.update
    if (update != null) item("update") { UpdateCard(update, install, a) }
    else if (state.current != null) item("current") {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(Spacing.m)) {
                Text("What's in this version", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.size(Spacing.s))
                ReleaseNotesView(state.current.notes)
            }
        }
    }
    item("channel") { ChannelCard(state.channel, a) }
}

@Composable
private fun StatusCard(state: UpdateState, a: UpdateActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text("Keys Again ${state.installed.versionName}", style = MaterialTheme.typography.titleLarge)
            Text("Build ${state.installed.versionCode}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val status = when {
                state.checking -> "Checking for updates…"
                // A development build can't install releases, so "update available" would be misleading there.
                state.update != null && state.installed.isDebuggable -> "Latest release: ${state.update.version}"
                state.update != null -> "Update available: ${state.update.version}"
                !state.loaded -> "Loading…"
                state.lastSuccessEpochMs == 0L -> "Not checked yet"
                else -> "You're up to date"
            }
            Text(status, style = MaterialTheme.typography.titleMedium)
            if (state.lastSuccessEpochMs > 0) {
                Text(
                    "Last checked " + (if (System.currentTimeMillis() - state.lastSuccessEpochMs < 60_000) "just now"
                    else DateUtils.getRelativeTimeSpanString(state.lastSuccessEpochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.problem?.let { p ->
                Text(problemText(p), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (state.update == null) {
                Spacer(Modifier.size(Spacing.xs))
                OutlinedButton(onClick = a.check, enabled = !state.checking) { Text("Check now") }
            }
        }
    }
}

private fun problemText(p: CheckProblem): String = when (p) {
    is CheckProblem.Offline -> "Couldn't check for updates. Check your connection; the list below may be out of date."
    is CheckProblem.RateLimited -> "Too many checks in the last hour. Try again after ${formatTime(p.untilEpochMs)}."
    is CheckProblem.Http -> if (p.code == 404) "No releases have been published yet."
        else "The update server had a problem (error ${p.code}). Try again later."
    CheckProblem.BadResponse -> "The update server sent something unexpected. Try again later."
}

@Composable
private fun UpdateCard(update: Release, install: InstallState, a: UpdateActions) {
    val context = LocalContext.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${update.title}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (update.isPreRelease) AssistChip(onClick = {}, label = { Text("Beta") })
            }
            Text(
                listOfNotNull(
                    update.publishedAtEpochMs?.let(::formatDate),
                    update.apk?.sizeBytes?.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            if (update.notes.isNotBlank()) ReleaseNotesView(update.notes)
            HorizontalDivider()
            InstallControls(update, install, a)
        }
    }
}

@Composable
private fun ColumnScope.InstallControls(update: Release, install: InstallState, a: UpdateActions) {
    when (install) {
        InstallState.Idle -> {
            Button(onClick = a.install, modifier = Modifier.fillMaxWidth()) { Text("Download and install") }
            Text(
                "The download is checked to make sure it really comes from Keys Again before Android installs it.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is InstallState.Downloading -> {
            val f = install.fraction
            if (f >= 0f) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (f >= 0f) "Downloading… ${(f * 100).toInt()}%" else "Downloading…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = a.cancel) { Text("Cancel") }
            }
        }
        is InstallState.Verifying -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Checking the signature…", style = MaterialTheme.typography.bodyMedium)
        }
        is InstallState.NeedsPermission -> {
            Text("One-time permission needed", style = MaterialTheme.typography.titleSmall)
            Text(
                "Android needs your OK before Keys Again can install its own updates. Turn on \"Allow from this source\", " +
                    "then come back here and the update continues.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = a.openPermissionSettings, modifier = Modifier.fillMaxWidth()) { Text("Open settings") }
        }
        is InstallState.Installing, is InstallState.AwaitingConfirmation -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Waiting for Android's installer. Keys Again restarts when it's done.", style = MaterialTheme.typography.bodyMedium)
        }
        is InstallState.Installed -> Text("Installed. Reopen Keys Again to use ${install.release.version}.", style = MaterialTheme.typography.bodyMedium)
        is InstallState.Failed -> {
            Text(install.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (install.canRetry) Button(onClick = a.install) { Text("Try again") }
                OutlinedButton(onClick = { a.openPage(update.pageUrl) }) { Text("Release page") }
                TextButton(onClick = a.dismissError) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun ChannelCard(channel: ReleaseChannel, a: UpdateActions) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Beta channel", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Get new features early. Beta versions may have rough edges.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.width(Spacing.m))
            Switch(checked = channel == ReleaseChannel.BETA, onCheckedChange = a.setBeta)
        }
    }
}

private fun LazyListScope.rollbackSection(state: UpdateState, selected: String?, a: UpdateActions) {
    item("rollback-header") {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text("Earlier versions", style = MaterialTheme.typography.titleLarge)
            InfoCard(
                title = "Rolling back",
                body = "Android won't install an older version over a newer one. To go back:\n" +
                    "1. Save the older APK to Downloads (below).\n" +
                    "2. Uninstall Keys Again. This deletes practice data stored only on this device (anything synced to your Keys Again server can be restored).\n" +
                    "3. Open the saved APK from Downloads and install it.\n" +
                    "Turning the beta channel off doesn't roll back by itself; it only changes which updates are offered.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    OutlinedButton(onClick = a.viewDownloads) { Text("Downloads") }
                    OutlinedButton(onClick = a.openAppSettings) { Text("Uninstall…") }
                }
            }
        }
    }
    if (state.rollback.isEmpty()) {
        item("rollback-empty") {
            Text(
                if (state.loaded && state.releases.isNotEmpty()) "No older releases on this channel." else "Older releases appear here after the first check.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        items(state.rollback, key = { "r-" + it.tag }) { release ->
            OlderReleaseRow(release, expanded = release.tag == selected, a)
        }
    }
    item("all-releases") {
        TextButton(onClick = { a.openPage(GitHubRepo.KEYS_AGAIN.releasesPage) }) { Text("All releases") }
    }
}

@Composable
private fun OlderReleaseRow(release: Release, expanded: Boolean, a: UpdateActions) {
    val colors = if (expanded) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant) else CardDefaults.cardColors()
    Card(Modifier.fillMaxWidth().clickable { a.select(release.tag) }, colors = colors) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(release.version.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    release.publishedAtEpochMs?.let { Text(formatDate(it), style = MaterialTheme.typography.bodySmall) }
                }
                if (release.isPreRelease) AssistChip(onClick = { a.select(release.tag) }, label = { Text("Beta") })
            }
            if (expanded) {
                if (release.notes.isNotBlank()) ReleaseNotesView(release.notes)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Button(onClick = { a.downloadOlder(release) }) { Text("Save APK") }
                    OutlinedButton(onClick = { a.openPage(release.pageUrl) }) { Text("Release page") }
                }
            }
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String, extra: (@Composable () -> Unit)? = null) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            extra?.invoke()
        }
    }
}

private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())

internal fun formatDate(epochMs: Long): String = dateFormat.format(Instant.ofEpochMilli(epochMs))
private fun formatTime(epochMs: Long): String = timeFormat.format(Instant.ofEpochMilli(epochMs))
