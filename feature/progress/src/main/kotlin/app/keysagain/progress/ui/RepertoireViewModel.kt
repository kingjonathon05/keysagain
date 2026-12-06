package app.keysagain.progress.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.data.db.ReviewItemEntity
import app.keysagain.data.db.toModel
import app.keysagain.data.progress.ProgressRepository
import app.keysagain.data.progress.Sm2
import app.keysagain.data.repo.RoomReviewRepository
import app.keysagain.model.ReviewItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A review item with its last grade and memory estimate, for display. */
data class RepertoireRow(
    val item: ReviewItem,
    val lastGrade: Int?,
    val lastReviewedEpochDay: Long?,
    val retention: Double,
    val isDue: Boolean,
)

data class RepertoireState(
    val today: Long,
    val due: List<RepertoireRow>,
    val upcoming: List<RepertoireRow>,
) {
    val all: List<RepertoireRow> get() = due + upcoming
}

@HiltViewModel
class RepertoireViewModel @Inject constructor(
    private val reviews: RoomReviewRepository,
    private val progress: ProgressRepository,
) : ViewModel() {
    private val day = MutableStateFlow(progress.today())
    val selectedId = MutableStateFlow<String?>(null)

    val state: StateFlow<RepertoireState?> = combine(reviews.observeAllDetailed(), day) { rows, today -> build(rows, today) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun refreshDay() { day.value = progress.today() }

    fun grade(id: String, grade: Int) {
        viewModelScope.launch { reviews.grade(id, grade, day.value) }
    }

    fun remove(id: String) {
        viewModelScope.launch { reviews.delete(id); if (selectedId.value == id) selectedId.value = null }
    }

    /** SM-2 preview: the due day each grade would give, for the rating buttons. */
    fun preview(item: ReviewItem): List<Long> = (0..5).map { Sm2.review(item, it, day.value).dueEpochDay }

    companion object {
        fun build(rows: List<ReviewItemEntity>, today: Long): RepertoireState {
            val mapped = rows.map { e ->
                val m = e.toModel()
                RepertoireRow(m, e.lastGrade, e.lastReviewedEpochDay, Sm2.retention(m, today), m.dueEpochDay <= today)
            }
            val (due, upcoming) = mapped.partition { it.isDue }
            return RepertoireState(today, due.sortedBy { it.item.dueEpochDay }, upcoming.sortedBy { it.item.dueEpochDay })
        }
    }
}
