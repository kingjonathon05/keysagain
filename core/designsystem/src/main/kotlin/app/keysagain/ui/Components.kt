package app.keysagain.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Standard screen frame: top bar with back, and the lowest-C "Back" key wired automatically.
 * [subtitle] shows a second, smaller line under the title. [keyBackEnabled] turns the Back key off while practice
 * owns every key.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    subtitle: String? = null,
    keyBackEnabled: Boolean = true,
    content: @Composable (PaddingValues) -> Unit,
) {
    OnKeyNav { if (it == KeyNav.Back && keyBackEnabled) onBack?.invoke() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) {
                            Text(
                                subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        content = content,
    )
}

/** Caps a column at a comfortable reading width, so tablets and landscape phones don't stretch text edge to edge. */
fun Modifier.readableWidth(): Modifier = this.widthIn(max = Spacing.readableWidth)

/**
 * The usual body of a screen: a scrolling column with the standard gutter and gap between sections, centred at a
 * readable width on wide windows. [padding] is the Scaffold's content padding.
 */
@Composable
fun ScreenColumn(
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.readableWidth().fillMaxWidth()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.section),
            content = content,
        )
    }
}

/** A titled card that groups related controls. Settings-like screens use this so their cards all look the same. */
@Composable
fun SectionCard(
    title: String?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = containerColor), border = border) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

enum class NoticeTone { Info, Warning, Error, Success }

/**
 * A short message inside a screen ("search needs your backend", "camera access is off", "saved").
 * One look for every module, coloured by [tone].
 */
@Composable
fun Notice(
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    tone: NoticeTone = NoticeTone.Info,
    icon: ImageVector? = defaultNoticeIcon(tone),
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        NoticeTone.Info -> scheme.primaryContainer to scheme.onPrimaryContainer
        NoticeTone.Warning -> scheme.secondaryContainer to scheme.onSecondaryContainer
        NoticeTone.Error -> scheme.errorContainer to scheme.onErrorContainer
        NoticeTone.Success -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg)) {
        Row(Modifier.padding(Spacing.m)) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(Spacing.m))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodyMedium)
                if (actions != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically, content = actions)
                }
            }
        }
    }
}

private fun defaultNoticeIcon(tone: NoticeTone): ImageVector = when (tone) {
    NoticeTone.Info -> Icons.Filled.Info
    NoticeTone.Warning -> Icons.Filled.WarningAmber
    NoticeTone.Error -> Icons.Filled.ErrorOutline
    NoticeTone.Success -> Icons.Filled.CheckCircle
}

/** Shown where a list or screen has nothing in it yet: what's missing and how to fill it. Centred, optional icon. */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.readableWidth(),
        )
        if (action != null) Box(Modifier.padding(top = Spacing.s)) { action() }
    }
}

/** Centred spinner with a short line of text, for screens waiting on data. */
@Composable
fun LoadingState(text: String = "Loading…", modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(Spacing.l),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
    ) {
        CircularProgressIndicator()
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Turns an exception into a sentence a person can act on, instead of a class name or a stack trace. */
fun friendlyError(t: Throwable?, fallback: String = "Something went wrong. Please try again."): String {
    val msg = t?.message?.trim().orEmpty()
    return when {
        t is java.net.UnknownHostException || t is java.net.ConnectException -> "Couldn't reach the server. Check your connection and try again."
        t is java.net.SocketTimeoutException -> "The server took too long to answer. Please try again."
        msg.isEmpty() || msg.length > 160 || msg.contains("Exception") || msg.contains("\tat ") -> fallback
        else -> msg
    }
}

/** Placeholder used by step-zero stubs. Workstreams replace every use of this. */
@Composable
fun NotBuiltYet(name: String, padding: PaddingValues = PaddingValues()) {
    Column(Modifier.fillMaxSize().padding(padding).padding(Spacing.l), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, style = MaterialTheme.typography.headlineSmall)
        Text("Coming soon", style = MaterialTheme.typography.bodyMedium)
    }
}
