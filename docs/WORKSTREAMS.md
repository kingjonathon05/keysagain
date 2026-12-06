# Workstreams

The product plan is [PLAN.md](PLAN.md). Step zero is done: the multi-module project, frozen contracts,
fake keyboard, design system, nav shell and fake DI bindings. Ten workstreams build in parallel on
their own branches (`ws/<n>-<name>`), then merge into `main`.

## Frozen contracts (do not change signatures)

| Contract | File |
| --- | --- |
| NoteEvent stream, NoteInput, NoteOutput, Synth | `core/model/.../model/NoteEvent.kt` |
| Score model, TempoMap | `core/model/.../model/Score.kt` |
| Session, ScoredNote, ScoringEngine, FingeringGenerator, profiles, content types | `core/model/.../model/Session.kt` |
| Repositories and services (SessionRepository, ProfileRepository, ReviewRepository, PieceLibrary, Curriculum, ExerciseGenerator, SongRepository, CoachService, CoachStore, CoachLlm) | `core/model/.../model/Repositories.kt` |
| MIDI file read/write | `core/model/.../model/midi/Smf.kt` |
| Notation composables and parsers | `core/notation/.../notation/Notation.kt` |
| Navigation routes and owners | `core/designsystem/.../ui/Routes.kt` |
| Keyboard-as-controller (KeyNav) | `core/designsystem/.../ui/KeyboardNav.kt` |

If a contract is genuinely missing something, **add** (new optional parameter with a default, new
interface, new file) — never rename or remove. Note every addition in your final report.

## Rules for every workstream

- Work only in the modules you own (table below). You may **add new files** to `:core:designsystem`
  and `:core:testing` (prefix them with your workstream's area to avoid clashes); do not edit existing files there.
- Don't edit `gradle/libs.versions.toml`, `settings.gradle.kts` or the root `build.gradle.kts`. Put new dependencies
  in your own module's `build.gradle.kts` as literal coordinates (`implementation("group:artifact:1.2.3")`).
  Use only Google Maven / Maven Central artifacts.
- DI: Hilt. Provide your real bindings in a `@Module @InstallIn(SingletonComponent::class)` inside your module,
  and **delete** the matching `app/src/main/kotlin/app/keysagain/di/fakes/Fake<Name>Binding.kt` in the same commit.
- Android permissions and services go in your own module's `src/main/AndroidManifest.xml` (merged into the app).
- Each route you own must show a real, working screen. Replace your `NotBuiltYet` stubs.
- Phone portrait, phone landscape and tablet (two-pane) layouts — use window size classes.
- Keyboard as controller: every screen you build handles `OnKeyNav` (Back/Confirm/Next/Previous; answer screens use `KeyNav.Key`).
- Offline first: nothing core may require the network. Online features degrade gracefully.
- Never commit secrets. Placeholder config only.
- Tests: JUnit for logic, using `FakeKeyboard`, `PerformanceFactory`, `TestScores` and the fakes in `:core:testing`.
- Build: `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`, then
  `./gradlew :your:module:testDebugUnitTest :app:assembleDebug` (JVM modules: `:module:test`). Both must pass before you finish.
- Third-party code you port (e.g. kshoji USB-MIDI-Driver, Apache 2.0) keeps its licence header; add it to `docs/THIRD_PARTY.md` under your workstream's heading.
- Large binary assets (models, SoundFonts) only from the project's official source, with licence noted. If a download isn't possible, write the code path, a fallback, and a `scripts/fetch_*.sh` that fetches it, and say so in the report.

## Ownership

| # | Workstream | Owns (modules / paths) | Real bindings it provides |
| --- | --- | --- | --- |
| 1 | Input and audio core | `:core:midi`, `:core:audio` (C++ / Oboe via prefab, CMake) | NoteInput, NoteOutput, Synth |
| 2 | Notation and rendering | `:core:notation` | (composables + ScoreImport/ScoreExport) |
| 3 | Scoring engine | `:core:scoring`, `core/testing/src/main/resources/performances/` | ScoringEngine, FingeringGenerator |
| 4 | Content and curriculum | `:core:content` | Curriculum, ExerciseGenerator, PieceLibrary (built-ins, delegating user pieces to :core:data's store) |
| 5 | Learning modules UI | `:feature:learn` | — |
| 6 | AI coach | `:feature:coach` | CoachService |
| 7 | Vision and import | `:feature:importer` | — |
| 8 | Progress and platform | `:core:data`, `:feature:progress`, `:wear` | SessionRepository, ProfileRepository, ReviewRepository, SongRepository, CoachStore, UserPieceStore |
| 9 | Backend and connections | `:backend` (Ktor JVM), `:core:remote` | CoachLlm |
| 10 | Releases and updates | `:core:update`, `.github/`, `scripts/`, `docs/RELEASING.md` | — |

`:app` (shell, settings, wiring) is owned by integration; workstreams only delete their fake-binding files there.

## Cross-workstream seams

- **PieceLibrary** (ws4 owns the binding): built-in pieces from assets; user pieces (imports, arrangements)
  go through `UserPieceStore` (contract in `Repositories.kt`), which ws8 implements in `:core:data`.
- **Practice studio** (ws5) composes: NoteInput → ScoringEngine.start(...) → ScoringRun; renders via
  `FallingNotesView`/`SheetMusicView` (ws2); plays accompaniment via NoteOutput/Synth (ws1); saves via SessionRepository (ws8).
- **Coach** (ws6) uses CoachLlm (ws9) and CoachStore (ws8), and falls back to a deterministic local rules planner.
- **Backend API** (ws9 defines, documents in `docs/BACKEND_API.md`): `/api/llm/complete` (Claude proxy),
  `/api/sync/*` (phone pushes sessions, skill snapshots, review items, plans; pulls plans set via MCP),
  `/api/spotify/*` (OAuth + liked songs/playlists), `/mcp` (MCP over streamable HTTP, OAuth-protected).
- **Spotify wishlist UI**: `Routes.SONGS` is in `:feature:importer` (ws7). It reads SongRepository and sends
  the user to `Routes.CONNECTIONS` (ws9) to sign in; ws9's sync writes liked songs and playlists into SongRepository.
- **Recordings** (ws5 records takes as `SmfFile.fromNoteEvents`; ws8 stores them via SessionRepository.save(recording)).
- **Hand posture** (ws7) is a standalone route; it doesn't block practice.
- **In-app updates** (ws10) need the GitHub owner/repo: `kingjonathon05/keysagain`.
