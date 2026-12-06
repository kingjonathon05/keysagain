package app.keysagain.data.progress

/** Everything the achievement rules look at, gathered after each saved session. */
data class AchievementStats(
    val totalSessions: Int,
    val totalMinutes: Long,
    val currentStreak: Int,
    val longestStreak: Int,
    val level: Int,
    val piecesLearned: Int,
    val reviewSessions: Int,
    val placementDone: Boolean,
    /** Best accuracy (0..1) of the session just saved, over at least 20 notes; null otherwise. */
    val lastSessionCleanAccuracy: Double? = null,
    /** Local hour (0..23) the last session started. */
    val lastSessionHour: Int? = null,
    val lastSessionMinutes: Long = 0,
    val distinctModes: Int = 0,
)

data class AchievementDef(val type: String, val title: String, val description: String, val earned: (AchievementStats) -> Boolean)

/** Achievement catalogue. [AchievementDef.type] is what's stored in Achievement.type. */
object AchievementCatalog {
    val all: List<AchievementDef> = listOf(
        AchievementDef("first_session", "First notes", "Finish your first session") { it.totalSessions >= 1 },
        AchievementDef("placement_done", "Know where you stand", "Complete the placement test") { it.placementDone },
        AchievementDef("streak_3", "Warming up", "Practise 3 days in a row") { it.longestStreak >= 3 },
        AchievementDef("streak_7", "A full week", "Practise 7 days in a row") { it.longestStreak >= 7 },
        AchievementDef("streak_30", "Habit formed", "Practise 30 days in a row") { it.longestStreak >= 30 },
        AchievementDef("streak_100", "Unstoppable", "Practise 100 days in a row") { it.longestStreak >= 100 },
        AchievementDef("minutes_60", "First hour", "Practise for 60 minutes in total") { it.totalMinutes >= 60 },
        AchievementDef("minutes_600", "Ten hours", "Practise for 10 hours in total") { it.totalMinutes >= 600 },
        AchievementDef("minutes_3000", "Fifty hours", "Practise for 50 hours in total") { it.totalMinutes >= 3000 },
        AchievementDef("long_session", "Lost in the music", "Practise for 45 minutes in one session") { it.lastSessionMinutes >= 45 },
        AchievementDef("clean_take", "Clean take", "Play 98% of the notes right in a take of 20+ notes") { (it.lastSessionCleanAccuracy ?: 0.0) >= 0.98 },
        AchievementDef("piece_learned_1", "Back in the repertoire", "Learn your first piece") { it.piecesLearned >= 1 },
        AchievementDef("pieces_learned_5", "A small programme", "Learn 5 pieces") { it.piecesLearned >= 5 },
        AchievementDef("pieces_learned_10", "Recital ready", "Learn 10 pieces") { it.piecesLearned >= 10 },
        AchievementDef("reviews_25", "Never forget", "Complete 25 review sessions") { it.reviewSessions >= 25 },
        AchievementDef("level_5", "Rebuilding", "Reach level 5") { it.level >= 5 },
        AchievementDef("level_10", "Reclaiming", "Reach level 10") { it.level >= 10 },
        AchievementDef("level_20", "Beyond", "Reach level 20") { it.level >= 20 },
        AchievementDef("early_bird", "Early bird", "Start a session before 7am") { (it.lastSessionHour ?: 12) < 7 },
        AchievementDef("night_owl", "Night owl", "Start a session after 10pm") { (it.lastSessionHour ?: 12) >= 22 },
        AchievementDef("all_rounder", "All-rounder", "Practise in 6 different modes") { it.distinctModes >= 6 },
    )

    private val byType = all.associateBy { it.type }

    fun def(type: String): AchievementDef? = byType[type]

    /** Achievement types newly earned given [stats], excluding [alreadyEarned]. Catalogue order. */
    fun newlyEarned(stats: AchievementStats, alreadyEarned: Set<String>): List<String> =
        all.filter { it.type !in alreadyEarned && it.earned(stats) }.map { it.type }
}
