package app.keysagain.remote.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.remote.settings.RemoteState
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateOf
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Notice
import app.keysagain.ui.KeyNav
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing

/** One action the keyboard can reach: Next/Previous move between them, Confirm runs the highlighted one. */
private data class KeyAction(val id: String, val run: () -> Unit)

/**
 * Routes.CONNECTIONS: pair with the backend, connect Spotify, and set up the Claude app and Hermes.
 * One column on phones; two panes from 600dp (landscape phones, tablets).
 */
@Composable
fun ConnectionsScreen(vm: ConnectionsViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val remote = state.remote
    val ui = state.ui
    LifecycleResumeEffect(remote.isPaired) {
        if (remote.isPaired) vm.refresh()
        onPauseOrDispose { }
    }

    val mcpUrl = (ui.status?.mcpUrl ?: remote.backendUrl?.let { "$it/mcp" }) ?: "https://<your backend>/mcp"
    val openSpotify: () -> Unit = { vm.spotifyLoginUrl { url -> openInBrowser(context, url) } }
    val actions = buildList {
        if (!remote.isPaired) add(KeyAction("pair", vm::pair))
        else {
            add(KeyAction("sync") { vm.syncNow() })
            if (ui.status?.spotifyConfigured == true) {
                if (ui.spotify?.connected == true) add(KeyAction("import") { vm.spotifyImport() }) else add(KeyAction("spotify", openSpotify))
            }
        }
        add(KeyAction("copy-mcp") { copy(context, "MCP server URL", mcpUrl) })
        add(KeyAction("copy-hermes") { copy(context, "Hermes config", hermesSnippet(mcpUrl)) })
    }
    var focus by remember { mutableIntStateOf(0) }
    val focused = actions.getOrNull(focus.coerceIn(0, (actions.size - 1).coerceAtLeast(0)))?.id
    OnKeyNav { k ->
        when (k) {
            KeyNav.Next -> focus = (focus + 1) % actions.size.coerceAtLeast(1)
            KeyNav.Previous -> focus = (focus - 1 + actions.size) % actions.size.coerceAtLeast(1)
            KeyNav.Confirm -> actions.getOrNull(focus)?.run?.invoke()
            else -> Unit
        }
    }

    AppScreen("Connections", onBack = onBack) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val twoPane = maxWidth >= 600.dp
            val left: @Composable ColumnScope.() -> Unit = {
                StatusBanner(ui, vm::dismissMessage)
                BackendCard(remote, ui, focused, vm)
                if (remote.isPaired) SpotifyCard(ui, focused, openSpotify, vm)
            }
            val right: @Composable ColumnScope.() -> Unit = {
                if (remote.isPaired) {
                    ClaudeAppCard(mcpUrl, focused == "copy-mcp", context)
                    HermesCard(mcpUrl, focused == "copy-hermes", context)
                } else {
                    // The Claude/Hermes steps need the server's address; until then they'd only show placeholders.
                    Notice(
                        title = "Claude app and Hermes",
                        body = "Once this phone is paired, you can also connect the Claude app and the Hermes agent here, so you can ask about your practice from any device.",
                        modifier = Modifier.widthIn(max = 720.dp),
                    )
                }
            }
            if (twoPane) {
                Row(Modifier.fillMaxSize().padding(horizontal = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = { Spacer(Modifier.height(Spacing.s)); left() })
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m), content = { Spacer(Modifier.height(Spacing.s)); right() })
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    Spacer(Modifier.height(Spacing.s)); left(); right(); Spacer(Modifier.height(Spacing.l))
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(ui: ConnectionsUi, onDismiss: () -> Unit) {
    val text = ui.error ?: ui.message ?: return
    val isError = ui.error != null
    val fb = LocalFeedbackColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isError) fb.wrong.copy(alpha = 0.12f) else fb.correct.copy(alpha = 0.12f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle, null, tint = if (isError) fb.wrong else fb.correct)
            Text(text, Modifier.weight(1f).padding(horizontal = Spacing.s), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun SectionCard(title: String, focused: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth().widthIn(max = 720.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun BackendCard(remote: RemoteState, ui: ConnectionsUi, focused: String?, vm: ConnectionsViewModel) {
    SectionCard("Keys Again server", focused = focused == "pair" || focused == "sync") {
        if (!remote.isPaired) {
            Text(
                "Pair this phone with your Keys Again server to turn on the AI coach, sync and Spotify. " +
                    "On the server's admin page, press New pair code and enter it below.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                ui.urlInput, vm::onUrlChange, Modifier.fillMaxWidth(), label = { Text("Server address") },
                placeholder = { Text("https://keys.example.com") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                ui.codeInput, vm::onCodeChange, Modifier.fillMaxWidth(), label = { Text("Pair code") },
                placeholder = { Text("XXXX-XXXX") }, singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { vm.pair() }),
            )
            Button(onClick = vm::pair, enabled = !ui.pairing) {
                if (ui.pairing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Pair")
            }
        } else {
            Text(remote.backendUrl.orEmpty(), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            val st = ui.status
            StatusLine("AI coach", st?.llmConfigured == true, when {
                st == null -> "checking…"
                !st.llmConfigured -> "not set up on the server, so the built-in coach is used"
                else -> "${st.llmModel} · ${"%,d".format(st.llmTokensToday)} of ${"%,d".format(st.llmTokenCapPerDay)} tokens today"
            })
            StatusLine("Sync", remote.lastSyncError == null && remote.lastSyncMs != null, when {
                remote.lastSyncError != null -> "didn't finish. Try Sync now."
                remote.lastSyncMs != null -> "last synced " + DateUtils.getRelativeTimeSpanString(remote.lastSyncMs).toString().lowercase()
                else -> "not synced yet"
            })
            st?.let { StatusLine("Sheet music scanning", it.omrAvailable, if (it.omrAvailable) "available" else "not available on the server") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Button(onClick = { vm.syncNow() }, enabled = !ui.syncing) {
                    if (ui.syncing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Sync now")
                }
                var confirmUnpair by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { confirmUnpair = true }) { Text("Unpair") }
                if (confirmUnpair) {
                    AlertDialog(
                        onDismissRequest = { confirmUnpair = false },
                        title = { Text("Unpair this phone?") },
                        text = { Text("The AI coach, sync and Spotify stop until you pair again. Practice on this phone is kept.") },
                        confirmButton = { TextButton(onClick = { confirmUnpair = false; vm.unpair() }) { Text("Unpair") } },
                        dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, ok: Boolean, detail: String) {
    val fb = LocalFeedbackColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline, null, Modifier.size(18.dp), tint = if (ok) fb.correct else fb.missed)
        Text("$label: ", Modifier.padding(start = Spacing.s), style = MaterialTheme.typography.labelLarge)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SpotifyCard(ui: ConnectionsUi, focused: String?, openSpotify: () -> Unit, vm: ConnectionsViewModel) {
    SectionCard("Spotify", focused = focused == "spotify" || focused == "import") {
        val st = ui.status
        val sp = ui.spotify
        when {
            st != null && !st.spotifyConfigured -> Text(
                "Spotify isn't set up on your Keys Again server yet. Add your Spotify app details in the server's settings to turn it on.",
                style = MaterialTheme.typography.bodyMedium,
            )
            sp?.connected == true -> {
                StatusLine("Connected", true, sp.displayName ?: "Spotify account")
                Text(
                    buildString {
                        append("${sp.importedSongs} liked and playlist songs")
                        sp.lastImportMs?.let { append(" · imported " + DateUtils.getRelativeTimeSpanString(it).toString().lowercase()) }
                        if (sp.importing) append(" · importing now…")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                sp.lastError?.let { Text(it, color = LocalFeedbackColors.current.wrong, style = MaterialTheme.typography.bodySmall) }
                Text("They appear in Songs as your \"want to learn\" wishlist.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Button(onClick = { vm.spotifyImport() }, enabled = !sp.importing && !ui.spotifyWaiting) { Text("Import again") }
                    OutlinedButton(onClick = { vm.spotifyDisconnect() }) { Text("Disconnect") }
                }
            }
            else -> {
                Text(
                    "Sign in with Spotify to pull your liked songs and playlists into your wishlist. Sign-in opens in the browser; come back here when it says connected.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = openSpotify, enabled = !ui.spotifyWaiting && st != null) { Text("Connect Spotify") }
                    if (ui.spotifyWaiting) {
                        CircularProgressIndicator(Modifier.padding(start = Spacing.m).size(18.dp), strokeWidth = 2.dp)
                        Text("Waiting for Spotify…", Modifier.padding(start = Spacing.s), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClaudeAppCard(mcpUrl: String, focused: Boolean, context: Context) {
    SectionCard("Claude app (your subscription)", focused) {
        Text("Ask Claude \"how did practice go this week?\" or \"plan my week around this song\" from any device.", style = MaterialTheme.typography.bodyMedium)
        Steps(
            "In the Claude app or claude.ai, open Settings › Connectors.",
            "Choose Add custom connector. Name it Keys Again.",
            "Paste the server URL below and add it. Leave the OAuth client fields empty.",
            "Press Connect. A Keys Again sign-in page opens: enter your server password and allow access.",
            "In a chat, turn on the Keys Again connector from the tools menu.",
        )
        CopyRow(mcpUrl, "Server URL", context)
    }
}

@Composable
private fun HermesCard(mcpUrl: String, focused: Boolean, context: Context) {
    SectionCard("Hermes agent", focused) {
        Text("Hermes can send practice reminders and weekly reports, and log practice you tell it about.", style = MaterialTheme.typography.bodyMedium)
        Steps(
            "On the machine running Hermes, open ~/.hermes/config.yaml.",
            "Add the server below under mcp_servers (or run hermes's MCP add command with the same URL).",
            "Restart Hermes. On first use it opens a browser for the Keys Again sign-in; enter your owner password.",
            "Ask Hermes: \"remind me to practise at 7pm and send me a weekly report on Sundays\".",
        )
        CopyRow(hermesSnippet(mcpUrl), "Hermes config", context, multiline = true)
    }
}

@Composable
private fun Steps(vararg steps: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        steps.forEachIndexed { i, s ->
            Row {
                Text("${i + 1}.", Modifier.widthIn(min = 24.dp), style = MaterialTheme.typography.bodyMedium)
                Text(s, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun CopyRow(text: String, label: String, context: Context, multiline: Boolean = false) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = Spacing.m), verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically) {
            Text(
                text, Modifier.weight(1f).padding(vertical = Spacing.s),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
            IconButton(onClick = { copy(context, label, text) }) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy $label") }
        }
    }
}

internal fun hermesSnippet(mcpUrl: String) = """mcp_servers:
  keys-again:
    url: "$mcpUrl"
    # Hermes signs in with OAuth on first use."""

private fun copy(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Custom Tab when a browser supports it, otherwise any browser. */
private fun openInBrowser(context: Context, url: String) {
    val uri = Uri.parse(url)
    try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        }
    }
}
