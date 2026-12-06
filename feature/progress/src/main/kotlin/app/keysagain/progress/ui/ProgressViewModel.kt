package app.keysagain.progress.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.data.progress.AchievementStatus
import app.keysagain.data.progress.DayTotal
import app.keysagain.data.progress.ProgressEngine
import app.keysagain.data.progress.ProgressMath
import app.keysagain.data.progress.ProgressRepository
import app.keysagain.data.progress.ProgressSummary
import app.keysagain.data.progress.TakeRecording
import app.keysagain.data.repo.ProgressSettingsStore
import app.keysagain.data.repo.ReminderSettings
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewRepository
import app.keysagain.model.SkillSnapshot
import app.keysagain.progress.playback.PlaybackState
import app.keysagain.progress.playback.RecordingPlayer
import app.keysagain.progress.reminder.ReminderScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A piece with recorded takes, titled for display. */
data class PieceTakes(val pieceId: String, val title: String, val takes: List<TakeRecording>)

enum class TrendRange(val label: String) { DAYS_30("30 days"), WEEKS_12("12 weeks") }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ProgressViewModel @Inject constructor(
    private val progress: ProgressRepository,
    private val profiles: ProfileRepository,
    private val reviews: ReviewRepository,
    private val settings: ProgressSettingsStore,
    private val pieces: PieceLibrary,
    private val engine: ProgressEngine,
    val player: RecordingPlayer,
    @ApplicationContext private val app: Context,
) : ViewModel() {
    private val day = MutableStateFlow(progress.today())
    val today: StateFlow<Long> = day

    private fun <T> stateOf(initial: T, f: kotlinx.coroutines.flow.Flow<T>) = f.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val summary: StateFlow<ProgressSummary?> = stateOf(null, day.flatMapLatest { progress.observeSummary() })

    /** Enough history for the 26-week heatmap and the 12-week chart. */
    val dayTotals: StateFlow<List<DayTotal>> = stateOf(emptyList(), day.flatMapLatest { d ->
        progress.observeDayTotals(ProgressMath.weekStart(d) - (HEATMAP_WEEKS - 1) * 7L, d)
    })

    val skillHistory: StateFlow<List<SkillSnapshot>> = stateOf(emptyList(), profiles.observeSkillHistory())
    val achievements: StateFlow<List<AchievementStatus>> = stateOf(emptyList(), progress.observeAchievements())
    val dueCount: StateFlow<Int> = stateOf(0, day.flatMapLatest { reviews.observeDue(it) }.map { it.size })
    val reminder: StateFlow<ReminderSettings> = stateOf(ReminderSettings(), settings.reminder)
    val goalMinutes: StateFlow<Int> = stateOf(15, profiles.profile.map { it.dailyMinutes })

    private val titleCache = HashMap<String, String>()
    val recordings: StateFlow<List<PieceTakes>> = stateOf(emptyList(), progress.observePieceRecordings().mapLatest { list ->
        list.map { pr ->
            val title = titleCache.getOrPut(pr.pieceId) { runCatching { pieces.piece(pr.pieceId)?.title }.getOrNull() ?: pr.pieceId }
            PieceTakes(pr.pieceId, title, pr.takes)
        }
    })

    val playback: StateFlow<PlaybackState> = player.state
    val trendRange = MutableStateFlow(TrendRange.DAYS_30)

    /** Call on resume so "today" rolls over after midnight. */
    fun refreshDay() { day.value = progress.today() }

    fun setReminder(s: ReminderSettings) {
        viewModelScope.launch {
            settings.setReminder(s)
            ReminderScheduler.apply(app, s)
        }
    }

    fun setGoal(minutes: Int) {
        viewModelScope.launch {
            profiles.update { it.copy(dailyMinutes = minutes.coerceIn(5, 120)) }
            engine.notifyListeners()
        }
    }

    fun play(take: TakeRecording) = player.play(viewModelScope, take.recording)
    fun stopPlayback() = player.stop()

    val rebuilding = MutableStateFlow(false)
    fun rebuild() {
        if (rebuilding.value) return
        rebuilding.value = true
        viewModelScope.launch { try { engine.rebuild() } finally { rebuilding.value = false } }
    }

    override fun onCleared() { player.stop() }

    companion object { const val HEATMAP_WEEKS = 26 }
}
