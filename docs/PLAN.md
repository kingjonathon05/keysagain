# Piano Relearning App — Product Plan

Dec 6, 2026 · @Jonathon King

## Vision

**Keys Again** (working title) is an Android app that gets a lapsed intermediate player back to their old level by listening to their real keyboard and coaching every note. It treats skill as dormant, not gone: week one finds what is left, then the app rebuilds the rest around it.

Design principles:

- **The keyboard is the controller.** Every screen can be driven from the keys (lowest C = back, highest C = confirm, any key = answer).
- **Instant feedback.** Every note is judged on pitch, timing, length and loudness as it is played.
- **Real music early.** Songs from day one, not weeks of drills first.
- **Short sessions that stack.** A 15-minute default session, longer when you want it.
- **Never forget again.** Learned pieces and skills come back on a spaced-repetition schedule before they fade.
- **Offline first.** AI and cloud features add to the app; nothing core depends on them.

## Keyboard connection

Your Yamaha DGX-305 has USB-MIDI on a USB-B port, so it plugs straight into the phone or tablet with a USB-B to USB-C cable; Bluetooth MIDI and the microphone stay as fallbacks. Latency figures are approximate targets, to be measured on device.

**DGX-305 support, both paths built in:** some older Yamaha keyboards need Yamaha's own computer driver and aren't recognised by Android's built-in MIDI support. Since it can't be tested yet, the app ships both: it tries Android's MIDI API first, and if a Yamaha USB device is attached but not listed there, it switches automatically to a built-in USB driver that talks to the keyboard directly through Android's USB host API. That driver is based on the open-source [kshoji USB-MIDI-Driver](https://github.com/kshoji/USB-MIDI-Driver) (Apache 2.0), which supports several non-standard Yamaha devices. A connection screen shows which path is active, and the microphone remains the last resort.

| Method | How it connects | Latency (approx.) | Notes |
| --- | --- | --- | --- |
| USB-MIDI | USB-OTG cable, Android MIDI API | 5–10 ms | Most accurate: exact notes, velocity, pedal |
| Bluetooth LE MIDI | Built-in BLE or a plug-in adapter | 10–25 ms | Wireless; slight jitter on busy passages |
| Microphone | On-device polyphonic pitch detection | 40–100 ms | Any keyboard or acoustic piano; chords and fast runs less reliable |

Two-way MIDI:

- **MIDI in:** notes, velocity, sustain pedal (CC64), soft pedal, pitch bend.
- **MIDI out:** the app plays accompaniment and demo passages through the keyboard's own speakers, switches its voice, and lights keys on keyboards that support it.

First-run setup:

1. Auto-detect the keyboard and connection.
2. Key range: press the lowest and highest keys (61, 76 or 88 keys).
3. Latency calibration: tap along to clicks; the offset is saved per keyboard.
4. Velocity calibration: play softest and loudest to map that keyboard's touch curve.
5. Save it as a keyboard profile, so a second keyboard or the mic gets its own settings.

## Target devices

The app runs on phones and tablets, with the Samsung Galaxy S26 Ultra as the reference device every build is tested on.

| Galaxy S26 Ultra | What it means for the app |
| --- | --- |
| Android 16, One UI 8.5 | Target Android 16; minimum Android 10 so older tablets still work |
| USB-C 3.2 with OTG | USB-MIDI works with a plain USB-B to USB-C cable, no adapter or hub |
| 6.9-inch 1440 × 3120 display, 120 Hz | Falling notes run at 120 fps; one line of sheet music fits in portrait, two in landscape |
| Snapdragon 8 Elite Gen 5 | Mic transcription and hand tracking run on-device, no cloud needed |
| S Pen | Write fingering and notes directly on sheet music |
| Samsung DeX | Run the app on a TV or monitor beside the keyboard |

Samsung-specific work:

- Exempt the app from One UI battery optimisation during practice, so MIDI and audio never get paused.
- Measure real MIDI-to-sound latency on the S26 Ultra and tune the audio buffer for it.
- Adaptive layouts for phone portrait, phone landscape and tablet (two-pane: sheet music plus feedback).

Sources: [GSMArena S26 Ultra specs](https://m.gsmarena.com/samsung_galaxy_s26_ultra-14320.php), [GSMArena review](https://m.gsmarena.com/samsung_galaxy_s26_ultra-review-2939.php)

## Feature set

Sixteen modules ship together, all fed by the same live note stream from the keyboard.

### 1. Placement and rediscovery

- **Adaptive placement test** (about 15 min): reading in both clefs, scales, chords, rhythm and ear, getting harder until you miss.
- **Muscle-memory probe:** play anything you still remember; the app transcribes it and names the piece, scale or pattern.
- **Skill radar:** eight axes — treble reading, bass reading, rhythm, technique, harmony, ear, hand independence, repertoire.

### 2. Relearn Path

- A guided curriculum from placement to intermediate and beyond (next section), with a daily plan built for you.

### 3. Practice studio

- **Two views, one tap apart:** falling-notes (game style) and scrolling sheet music with a live cursor.
- **Wait mode** pauses until the right note; **flow mode** keeps going and scores you.
- A–B looping, tempo 40–150%, hands separate or together, auto-speed-up when you play a loop cleanly.
- **Per-note feedback:** wrong note, early or late (in ms), held too short, too loud or soft.
- Auto-generated fingering shown over the notes.
- Metronome with subdivisions, swing, accent patterns and count-in.
- Every take recorded; playback shows an error heatmap over the score.

### 4. Sheet music library

- Import MusicXML, MIDI and PDF.
- **Camera scan:** photograph a printed page; optical music recognition turns it into playable notation.
- Built-in graded library plus public-domain classics.
- **Arrangement simplifier:** a difficulty slider that thins chords, drops octaves or splits hands to match your level.

### 5. Technique gym

- Scales and arpeggios in all 24 keys: parallel, contrary motion, thirds and sixths.
- Five-finger and Hanon-style exercises.
- **Evenness analysis:** graphs of timing and loudness variation across each run, by finger.
- Chord drills: inversions, progressions in every key, voice-leading checks.

### 6. Theory

- Interactive lessons answered on the keys: intervals, key signatures, circle of fifths, chord building, cadences, Roman numerals.
- **Live chord identifier:** play anything and see the chord name and its function in the key.

### 7. Ear training

- Intervals, chord qualities, progressions and melodic dictation, all answered by playing.
- "Hear it, play it back" call-and-response drills.

### 8. Sight-reading trainer

- Endless generated exercises at your level, never repeated.
- Note-reading speed drills: flashcards answered on the keyboard, with a notes-per-minute score.

### 9. Creativity and improvisation

- Backing tracks in several styles (ballad, blues, jazz, pop) with chord symbols to improvise over.
- Lead-sheet mode: melody plus chord symbols, you supply the left hand.
- **Song from audio:** import a recording; the app extracts melody and chords into a lead sheet.
- Looper and simple composer; export MIDI or MusicXML.

### 10. AI coach

- Reads your session data and writes the next day's practice plan.
- Explains mistakes in plain words ("your left hand rushes on beat 3 in bars 9–12").
- Answers questions in chat, with optional voice.
- Weekly progress report.

### 11. Hand posture camera

- Front camera on a stand tracks your hands and flags flat fingers, collapsed wrists and tense thumbs.

### 12. Games

- Note-reading arcade, rhythm game, chord race and a daily challenge.
- **Duet mode:** the app plays the other hand or a second part so you can rehearse one at a time.

### 13. Progress and motivation

- Streaks, XP and levels; practice-calendar heatmap; minutes and accuracy trends.
- Skill radar over time.
- **Repertoire maintenance:** learned pieces resurface on a spaced-repetition schedule before you forget them.
- Before-and-after recordings to hear your progress.
- Home-screen widget, Wear OS streak tile and practice reminders.
- Tablet layout and casting to a TV for big falling notes.

### 14. Your songs (Spotify)

Spotify supplies the list of songs you love; the notes come from files you bring, because Spotify's API gives no audio, key or tempo data to new apps.

- **Spotify sign-in:** pulls your liked songs and playlists into a "want to learn" wishlist (a personal Development Mode app; needs your Spotify Premium account).
- **Get the notes, three ways:**
  1. Import a MIDI or MusicXML arrangement you've downloaded (e.g. from MuseScore).
  2. Import an audio file you own; on-device transcription turns it into notes and chords.
  3. Chords only: enter or paste the chord chart and the app builds a lead sheet.
- **Arrange to your level:** the simplifier makes an easy, medium and full version of each song, and the Relearn Path unlocks the harder ones as you improve.
- **Song-first practice:** the coach picks technique drills from what your next song needs ("this chorus uses a G-to-Em move, let's drill it").

### 15. Connections: MCP, Claude and Hermes

The app's backend runs an **MCP server**, so your Claude subscription (through the Claude app) and your Hermes agent can both read and drive your practice.

- **In-app coach:** Claude API, pay per use, called through your backend.
- **Claude app (your subscription):** add the MCP server as a custom connector; ask Claude "how did practice go this week?" or "plan my next week around this song" from any device.
- **Hermes agent:** add the same MCP server in Hermes's config; it can message you practice reminders, send weekly reports on Telegram or Discord, and log practice by chat.
- **MCP tools exposed:** get practice summary, get session details, get skill radar, get and set the daily plan, add a song to the wishlist, list repertoire due for review.
- Signed in with OAuth, so only you and your agents can use it.

### 16. In-app updates (GitHub)

New versions are published as GitHub Releases and the app updates itself, so there's no Play Store and no cable.

- **Automatic builds:** pushing a version tag makes GitHub Actions build, sign and publish the APK as a release, with release notes taken from the commits.
- **Update check:** on launch and daily, the app compares its version with the latest release and shows "Update available" with the changes.
- **One-tap install:** the app downloads the APK, checks it is signed with your key, and hands it to Android's installer. Android asks once for permission to install apps from this source.
- **Public repo:** the app reads GitHub Releases directly, with no token. All keys and secrets live on the Mac Studio and are never committed to the repo.
- **Rollback:** older releases stay listed in settings, in case an update breaks something.
- **Beta channel (optional):** pre-releases can go to the tablet first.

## The Relearn Path

Four stages, each ending in a gate test; placement can skip you straight past any stage you still have. Levels map loosely to AMEB grades, and week counts assume about 15–20 minutes a day.

1. **Reawaken (weeks 1–2):** posture and hand shape, finding middle C again, treble and bass reading refresh, C/G/F major scales, simple hands-together pieces.
2. **Rebuild (weeks 3–8, about AMEB Grade 2–3):** all major and harmonic minor scales, primary chords and inversions, basic pedalling, Alberti bass, steady hands independence.
3. **Reclaim (weeks 9–16, about Grade 4–5):** arpeggios, dynamics and phrasing, syncopation, longer repertoire pieces, sight-reading at Grade 3.
4. **Beyond (ongoing, Grade 6+):** pick style tracks — classical repertoire, pop chord playing, jazz voicings, improvisation.

Daily session (15 min default), generated by the coach:

| Block | Minutes | What |
| --- | --- | --- |
| Warm-up | 2 | Five-finger patterns or a scale |
| Technique | 3 | Today's scale, arpeggio or chord drill |
| Reading | 3 | Fresh sight-reading exercise |
| Piece | 5 | Current repertoire, looping weak bars |
| Review | 2 | A spaced-repetition item: an old piece, chord or interval |

## Architecture

&#91;embedded content: app architecture · input to coach\]

USB, Bluetooth and the mic all feed one NoteEvent stream; the scoring engine compares it with the score, and the coach turns stored sessions into the next day's plan.

## Tech stack

The app is Kotlin, with a small native layer for low-latency audio; a backend on your Mac Studio, published through a Cloudflare Tunnel, hosts the Claude proxy, the MCP server and the Spotify sign-in.

| Layer | Choice | Why |
| --- | --- | --- |
| UI | Kotlin, Jetpack Compose, Material 3 | Native performance for 120 fps falling notes on the S26 Ultra |
| Architecture | MVVM, multi-module, Hilt, Coroutines/Flow | Lets workstreams build in parallel |
| MIDI | Android MIDI API, plus a USB host driver fallback | Covers class-compliant and older Yamaha USB-MIDI |
| Audio engine | Oboe (C++) with a SoundFont piano synth | Google's low-latency audio library for metronome, demos, backing tracks |
| Mic note detection | Spotify Basic Pitch model on TensorFlow Lite | On-device polyphonic transcription, also used for song imports |
| Notation rendering | Verovio (MusicXML to SVG) | Engraving-quality sheet music |
| Sheet music scanning | Audiveris (OMR) on the backend | Mature open-source optical music recognition |
| Hand tracking | MediaPipe Hands | On-device hand landmarks for posture checks |
| Local data | Room (SQLite) + DataStore | Offline first |
| Backend | Kotlin (Ktor) server on your Mac Studio | Claude proxy, MCP server, Spotify OAuth, sync, OMR |
| Public access | Cloudflare Tunnel | Gives the backend a public HTTPS address with no open router ports |
| MCP server | Official MCP Kotlin SDK, HTTP transport, OAuth | Used by the Claude app and Hermes |
| Spotify | Spotify Web API, Development Mode | Your liked songs and playlists |
| AI coach | Claude API via the backend | Keeps the API key off the phone |
| Charts | Vico | Compose-native progress charts |
| Releases | GitHub Actions + GitHub Releases | Builds and signs each version; the app updates itself from it |
| Testing | JUnit, Compose UI tests, a fake MIDI device | Replays recorded performances in tests |

### C++ or Rust for the native layer

Only the audio engine needs native code; everything else is Kotlin. Both languages compile to fast machine code with no pauses, which audio needs.

- **C++ (proposed):** Oboe and Verovio are both written in it and Google documents Oboe for C++, so there is no translation layer. The catch is that memory bugs (crashes) are easier to write.
- **Rust:** the compiler rules out most memory bugs, and there are community Oboe bindings. The catch is an extra layer between Rust and the C++ libraries, and less Android documentation.

Decision: C++, because the native layer is small and its libraries are already C++.

## Data model

Every note you play is stored as a NoteEvent; everything else (scores, skill radar, coach plans) is derived from those events.

| Entity | Key fields |
| --- | --- |
| UserProfile | goals, daily minutes, current stage, skill radar scores |
| KeyboardProfile | name, connection type, key range, latency offset (ms), velocity curve |
| Lesson | stage, unit, type, content reference, is-gate flag |
| Piece | title, composer, source file (MusicXML/MIDI), AMEB grade, difficulty, arrangement level |
| Song | Spotify track id, title, artist, wishlist status, linked Piece |
| Exercise | generator type, parameters, random seed (so it can be replayed) |
| Session | start time, duration, mode, lesson or piece, overall score |
| NoteEvent | session, expected note, played note, timing error (ms), velocity, duration, hand, finger |
| SkillSnapshot | date, eight radar axis scores |
| ReviewItem | item reference, interval, ease, next due date (spaced repetition) |
| Recording | session, MIDI file, optional audio file |
| CoachMessage | date, plan or feedback text, source (in-app, Claude app, Hermes), linked sessions |
| Achievement | type, earned date; streak counters |

## Build plan

All features are built at once by freezing two shared contracts first — the **NoteEvent stream** and the **Score model** — so ten workstreams can build against fakes and recorded performances from day one.

Step zero (before parallel work starts):

1. Set up the multi-module project, CI and design system.
2. Define the NoteEvent, Score and Session interfaces.
3. Build a fake keyboard that replays recorded MIDI files, for development and tests.

| # | Workstream | Scope | Needs |
| --- | --- | --- | --- |
| 1 | Input and audio core | USB/BLE MIDI, built-in Yamaha USB host driver with auto-fallback, mic detection, Oboe synth, metronome, calibration, S26 Ultra latency tuning | Contracts only |
| 2 | Notation and rendering | MusicXML parsing, Verovio sheet view, falling-notes renderer, live cursor, S Pen annotations | Score model |
| 3 | Scoring engine | Matching played notes to the score, timing, dynamics, evenness, fingering generator | NoteEvent + Score |
| 4 | Content and curriculum | Relearn Path lessons, graded library, exercise generators, placement test | Score model |
| 5 | Learning modules UI | Practice studio, technique gym, theory, ear training, sight-reading, games; phone and tablet layouts | Streams 2–4 via fakes |
| 6 | AI coach | Prompts, daily plans, weekly reports, in-app chat | Session data |
| 7 | Vision and import | Camera OMR, audio-to-notes song import, arrangement simplifier, hand posture | Score model |
| 8 | Progress and platform | Room database, spaced repetition, stats, widgets, Wear OS, DeX and casting | Data model |
| 9 | Backend and connections | Ktor server on the Mac Studio, Claude proxy, MCP server with OAuth, Spotify sign-in and wishlist, Hermes and Claude app setup, sync | Data model |
| 10 | Releases and updates | GitHub repo, Actions build and signing, Releases, in-app updater, rollback | Contracts only |

Integration: a weekly build plays a set of recorded test performances through the whole app and checks the scores come out the same.

**Final step: Cloudflare hosting guide.** When coding is finished, the build produces a step-by-step guide for putting the backend online from the Mac Studio. It covers:

1. Installing `cloudflared` on the Mac Studio and logging in to your Cloudflare account.
2. Creating a named tunnel and running it as a service, so it starts on boot.
3. The public hostname(s) to add in Cloudflare DNS and the local port each maps to (API, MCP server, Spotify callback).
4. Which paths stay public (the MCP endpoint and Spotify callback, protected by the app's own OAuth so the Claude app can reach them) and which go behind Cloudflare Access (admin pages).
5. Every secret and setting the backend needs: Claude API key, Spotify client ID and secret, OAuth signing key, and the exact redirect URLs to register with Spotify.
6. Adding the MCP server to the Claude app as a custom connector and to Hermes's config.
7. Keeping the Mac Studio awake and the backend running after restarts.

## Decisions and open questions

| Topic | Decision |
| --- | --- |
| Keyboard | Yamaha DGX-305, USB-MIDI over USB-B, via a USB-B to USB-C cable |
| Keyboard driver | Android MIDI API first, built-in Yamaha USB driver as automatic fallback |
| Devices | Phone and tablet; Galaxy S26 Ultra is the reference device |
| Native layer | C++ |
| Distribution | Personal use: public GitHub repo, Releases with in-app updates, no Play Store |
| Backend | Mac Studio, published through a Cloudflare Tunnel on your Cloudflare domain |
| Music | Songs you like, picked from your Spotify library (Premium account confirmed) |
| In-app AI | Claude API, pay per use |
| Claude subscription | Through the Claude app, using the app's MCP server as a custom connector |
| Hermes | Connects to the same MCP server |

Still open:

- [ ] Get a USB-B to USB-C cable to test the keyboard. Either outcome is handled, so this doesn't block the build.

Anthropic's terms don't allow a Claude Pro or Max login to be used inside third-party apps, so the app itself uses an API key; the MCP connector is how your subscription gets involved. Sources: [Spotify developer access update](https://developer.spotify.com/blog/2026-02-06-update-on-developer-access-and-platform-security), [Spotify Web API changes](https://developer.spotify.com/blog/2024-11-27-changes-to-the-web-api), [Hermes MCP docs](https://hermes-agent.nousresearch.com/docs/user-guide/features/mcp), [The Register on Claude subscription use](https://www.theregister.com/2026/02/20/anthropic_clarifies_ban_third_party_claude_access).
