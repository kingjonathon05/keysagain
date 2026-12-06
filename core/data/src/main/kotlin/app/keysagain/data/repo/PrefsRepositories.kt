package app.keysagain.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.keysagain.data.DataPrefs
import app.keysagain.data.TimeSource
import app.keysagain.data.db.DataJson
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.db.toEntity
import app.keysagain.data.db.toModel
import app.keysagain.model.Achievement
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.ProfileRepository
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** UserProfile in DataStore (as JSON); keyboard profiles, skill history and achievements in Room. */
@Singleton
class DataProfileRepository @Inject constructor(
    @DataPrefs private val prefs: DataStore<Preferences>,
    private val db: KeysAgainDatabase,
    private val time: TimeSource,
) : ProfileRepository {

    override val profile: Flow<UserProfile> = prefs.data.map { decode(it) }.distinctUntilChanged()

    override suspend fun update(transform: (UserProfile) -> UserProfile) {
        prefs.edit { p -> p[PROFILE] = DataJson.encodeToString(UserProfile.serializer(), transform(decode(p))) }
    }

    override val keyboardProfiles: Flow<List<KeyboardProfile>> = db.keyboards().observeAll().map { l -> l.map { it.toModel() } }

    override suspend fun saveKeyboardProfile(profile: KeyboardProfile) = db.keyboards().upsert(profile.toEntity(time.nowMs()))

    override suspend fun deleteKeyboardProfile(id: String) {
        db.keyboards().delete(id)
        update { if (it.activeKeyboardProfileId == id) it.copy(activeKeyboardProfileId = null) else it }
    }

    override fun observeSkillHistory(): Flow<List<SkillSnapshot>> = db.skills().observeAll().map { l -> l.map { it.toModel() } }

    override suspend fun saveSkillSnapshot(snapshot: SkillSnapshot) = db.skills().upsert(snapshot.toEntity())

    override val achievements: Flow<List<Achievement>> = db.progress().observeAchievements().map { l -> l.map { it.toModel() } }

    /** Idempotent: an achievement type is earned once; the first date is kept. */
    override suspend fun award(achievement: Achievement) {
        db.progress().insertAchievement(app.keysagain.data.db.AchievementEntity(achievement.type, achievement.earnedEpochMs))
    }

    private fun decode(p: Preferences): UserProfile =
        p[PROFILE]?.let { runCatching { DataJson.decodeFromString(UserProfile.serializer(), it) }.getOrNull() } ?: UserProfile()

    companion object {
        val PROFILE = stringPreferencesKey("user_profile_json")
    }
}

/** Daily practice reminder settings, edited on the Progress screen. */
data class ReminderSettings(
    val enabled: Boolean = false,
    val hour: Int = 19,
    val minute: Int = 0,
    /** Don't remind on days the daily goal is already met. */
    val skipIfPracticed: Boolean = true,
)

@Singleton
class ProgressSettingsStore @Inject constructor(@DataPrefs private val prefs: DataStore<Preferences>) {
    val reminder: Flow<ReminderSettings> = prefs.data.map { p ->
        ReminderSettings(
            enabled = p[REMINDER_ENABLED] ?: false,
            hour = (p[REMINDER_HOUR] ?: 19).coerceIn(0, 23),
            minute = (p[REMINDER_MINUTE] ?: 0).coerceIn(0, 59),
            skipIfPracticed = p[REMINDER_SKIP] ?: true,
        )
    }.distinctUntilChanged()

    suspend fun setReminder(settings: ReminderSettings) {
        prefs.edit {
            it[REMINDER_ENABLED] = settings.enabled
            it[REMINDER_HOUR] = settings.hour.coerceIn(0, 23)
            it[REMINDER_MINUTE] = settings.minute.coerceIn(0, 59)
            it[REMINDER_SKIP] = settings.skipIfPracticed
        }
    }

    private companion object {
        val REMINDER_ENABLED = booleanPreferencesKey("reminder_enabled")
        val REMINDER_HOUR = intPreferencesKey("reminder_hour")
        val REMINDER_MINUTE = intPreferencesKey("reminder_minute")
        val REMINDER_SKIP = booleanPreferencesKey("reminder_skip_if_practiced")
    }
}
