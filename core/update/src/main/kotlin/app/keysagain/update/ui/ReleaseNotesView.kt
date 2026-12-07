package app.keysagain.update.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.keysagain.update.ReleaseNotes
import app.keysagain.ui.Spacing

/** Renders GitHub release-note Markdown (see [ReleaseNotes]). */
@Composable
fun ReleaseNotesView(markdown: String, modifier: Modifier = Modifier, maxBlocks: Int = Int.MAX_VALUE) {
    val blocks = remember(markdown) { ReleaseNotes.parse(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        blocks.take(maxBlocks).forEach { block ->
            when (block) {
                is ReleaseNotes.Block.Heading -> Text(
                    annotated(block.spans),
                    style = if (block.level <= 2) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = Spacing.xs),
                )
                is ReleaseNotes.Block.Bullet -> Row(Modifier.padding(start = (block.depth * 12).dp)) {
                    Text("•  ", style = MaterialTheme.typography.bodyMedium)
                    Text(annotated(block.spans), style = MaterialTheme.typography.bodyMedium)
                }
                is ReleaseNotes.Block.Paragraph -> Text(annotated(block.spans), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (blocks.size > maxBlocks) Text("…", style = MaterialTheme.typography.bodyMedium)
    }
}

/** Commit hashes the release workflow appends to each line, e.g. " (2b6023d)": noise for a reader. */
private val TRAILING_COMMIT = Regex("""\s*\((?:[0-9a-f]{7,40})\)\s*$""")

private fun annotated(spans: List<ReleaseNotes.Span>): AnnotatedString = buildAnnotatedString {
    val cleaned = spans.toMutableList()
    if (cleaned.isNotEmpty()) {
        val last = cleaned.last()
        cleaned[cleaned.lastIndex] = last.copy(text = last.text.replace(TRAILING_COMMIT, ""))
    }
    for (s in cleaned) {
        when {
            s.code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(s.text) }
            s.bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(s.text) }
            else -> append(s.text)
        }
    }
}
