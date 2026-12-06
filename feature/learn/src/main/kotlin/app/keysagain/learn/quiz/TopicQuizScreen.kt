package app.keysagain.learn.quiz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.keysagain.learn.common.Adaptive
import app.keysagain.learn.common.LearnScreen
import app.keysagain.learn.common.ModuleCard
import app.keysagain.learn.common.SectionTitle
import app.keysagain.ui.KeyNav
import app.keysagain.ui.OnKeyNav
import app.keysagain.ui.Spacing

data class TopicInfo(val topic: Topic, val blurb: String, val lesson: String, val icon: ImageVector)

/**
 * Topic picker → short lesson → 10 questions on the keys → summary. Used by theory and ear training.
 * [extraTiles] adds non-quiz tools (e.g. the live chord identifier) to the picker.
 */
@Composable
fun TopicQuizScreen(
    title: String,
    topics: List<TopicInfo>,
    vm: QuizHostViewModel,
    onBack: () -> Unit,
    lowestNote: Int = 48,
    highestNote: Int = 84,
    extraTiles: (@Composable () -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null,
    showExtra: Boolean = false,
    onCloseExtra: () -> Unit = {},
) {
    val topic by vm.topic.collectAsStateWithLifecycle()
    val quiz by vm.quiz.collectAsStateWithLifecycle()
    val result by vm.lastResult.collectAsStateWithLifecycle()
    var focus by remember { mutableIntStateOf(0) }
    val info = topics.find { it.topic == topic }
    val inQuiz = quiz != null && quiz?.finished == false
    OnKeyNav { k ->
        when {
            showExtra -> if (k == KeyNav.Back) onCloseExtra()
            inQuiz -> when (k) {
                is KeyNav.Key -> vm.onKey(k.note)
                KeyNav.Confirm -> vm.next()
                KeyNav.Next -> vm.replay()
                KeyNav.Back -> vm.endQuiz()
                else -> Unit
            }
            topic != null -> when (k) { KeyNav.Confirm -> vm.startQuiz(); KeyNav.Back -> vm.selectTopic(null); else -> Unit }
            else -> when (k) {
                KeyNav.Next -> focus = (focus + 1).mod(topics.size)
                KeyNav.Previous -> focus = (focus - 1).mod(topics.size)
                KeyNav.Confirm -> vm.selectTopic(topics[focus].topic)
                else -> Unit
            }
        }
    }
    LearnScreen(
        title = if (showExtra) title else info?.topic?.title ?: title,
        onBack = { when { showExtra -> onCloseExtra(); inQuiz -> vm.endQuiz(); topic != null -> vm.selectTopic(null); else -> onBack() } },
        keyBackEnabled = topic == null && !showExtra,
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                showExtra && extraContent != null -> extraContent()
                inQuiz -> QuestionPanel(quiz!!, vm::onKey, vm::replay, vm::next, lowestNote = lowestNote, highestNote = highestNote)
                topic != null && result != null -> QuizSummary(result!!, info?.topic?.title ?: "", onAgain = vm::startQuiz, onDone = { vm.selectTopic(null) })
                info != null -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.l),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    Text(info.topic.title, style = MaterialTheme.typography.headlineMedium)
                    Text(info.lesson, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = 620.dp))
                    Text("10 questions, answered on the keyboard. Highest C skips, the B below it replays.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = vm::startQuiz) { Text("Start") }
                }
                else -> Adaptive { layout ->
                    LazyVerticalGrid(
                        GridCells.Fixed(if (layout.twoPane) 3 else if (layout.landscape) 2 else 1),
                        Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.m),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        if (extraTiles != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) { extraTiles() }
                            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Lessons") }
                        }
                        items(topics.size) { i ->
                            val t = topics[i]
                            ModuleCard(t.topic.title, t.blurb, t.icon, onClick = { vm.selectTopic(t.topic) }, selected = i == focus)
                        }
                    }
                }
            }
        }
    }
}

