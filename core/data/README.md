# :core:data

Room + DataStore storage for Keys Again, and the progress rules that run when a session is saved.

## Bindings (Hilt, `di/DataModule.kt`)

| Contract | Implementation |
| --- | --- |
| `SessionRepository` | `RoomSessionRepository` (saving runs `ProgressEngine.record`) |
| `ProfileRepository` | `DataProfileRepository` (UserProfile as JSON in DataStore; keyboards, skills, achievements in Room) |
| `ReviewRepository` | `RoomReviewRepository` (SM-2) |
| `SongRepository` | `RoomSongRepository` (re-sync never resets local status/links) |
| `CoachStore` | `RoomCoachStore` |
| `UserPieceStore` | `RoomUserPieceStore` (score JSON in its own table so piece lists never load it) |
| `FindNotesRepository` | `RoomFindNotesRepository` (library songs, song files, picked Spotify songs with the SpotifyMatch as JSON, search history; `FindNotesSettings` as JSON in DataStore) |

Extra, non-contract API other modules may use: `ProgressRepository` (summary, day totals, recordings,
achievement catalogue status), `ProgressEngine.rebuild()/notifyListeners()`, `ProgressSettingsStore`
(reminder time), `RecordingFiles` (`writeMidi(sessionId, smf)` for the studio), `ProgressListener`
(contribute with `@Binds @IntoSet` to hear about progress changes), `TimeSource`.

## Find Notes

- Tables `library_songs`, `song_files`, `picked_songs`, `notes_search_history` (schema 2, AutoMigration 1 -> 2,
  tested by `FindNotesMigrationTest` with `MigrationTestHelper`; the schemas folder is a test-assets source).
- File bytes: `NotesFileStore` at `filesDir/notes/<sha-256>.mid` (content-addressed, verified on download).
- `SongFileConverter` (interface here, implemented by :feature:importer's `MidiSongFileConverter`) turns a SongFile +
  bytes into a practice piece with the deterministic id `notes-<fileId>`; :core:remote's sync uses it for pulled files.
- `RoomFindNotesRepository.observeAllFiles()` is an extra, non-contract flow for library lists.

## Schema and migrations

- Database `keysagain.db`, version in `KeysAgainDatabase.VERSION`. Schemas are exported to `core/data/schemas/`
  by the Room Gradle plugin and **committed**.
- Every version bump must ship either an `@AutoMigration(from, to)` on `@Database` or a manual `Migration` in
  `KeysAgainDatabase.MIGRATIONS`, plus a `MigrationTestHelper` test. Upgrades never drop user data;
  `fallbackToDestructiveMigrationOnDowngrade` only covers installing an older dev build over a newer one.
- Enums are stored by name and nested objects as JSON (`DataJson`, lenient: unknown keys ignored), so additive
  model changes need no migration.
- After changing XP/streak/radar rules, call `ProgressEngine.rebuild()` (exposed on the Progress screen as
  "Recalculate stats from history").

## Rules

- **Streak**: a day counts once 5 minutes are practised (local calendar day fixed at save time). The streak survives
  until the end of the next day.
- **XP**: see `XpRules` KDoc (10 XP/min, accuracy, clean-take, review, placement, daily-goal and streak bonuses).
  Level L to L+1 costs 250 + 150 x (L - 1) XP.
- **Repertoire**: a PRACTICE_FLOW/REVIEW/LESSON/PLACEMENT take of a piece scoring 85+, hands together, tempo 90%+
  creates a PIECE review item. REVIEW sessions (or any take once due) grade it with SM-2 from the score, discounted
  for slow tempo or one hand; at most once per day.
- **Skill radar**: `SkillRadarCalculator` maps modes to axes with exponential smoothing; one snapshot per practice day.
- **Achievements**: `AchievementCatalog` (21 types, awarded once).

## Recordings

Files live in `filesDir/recordings/<sessionId>.mid`. `SessionRepository.save(..., recording)` accepts a Recording
pointing anywhere readable (e.g. cacheDir) and moves it there.

## Wear OS

`WearProgressPublisher` puts a DataItem at `/keysagain/progress` after every change (`WearContract`). The `:wear`
module mirrors the keys. Without Play services or a watch the call fails quietly.
