# :feature:progress

Routes `PROGRESS` and `REPERTOIRE`, the home-screen widget, practice reminders and TV presentation.

- **Progress**: streak/XP/level, practice-calendar heatmap (tap or hover), minutes and accuracy trends (Vico),
  skill radar with a history slider, achievements, before-and-after recordings, daily goal and reminder settings.
  Card grid is 1/2/3 columns at <600 / <1200 / >=1200 dp (phone, tablet or landscape, DeX/monitor).
  Keyboard: Next/Previous scroll cards, Confirm opens Repertoire.
- **Repertoire**: due now / coming up with SM-2 intervals and a memory estimate; "Play it now" opens
  `Routes.studio(pieceId, mode = "REVIEW")`; manual 0..5 rating (keys C D E F G A answer grades 0..5).
  Two-pane at >= 840 dp. Keyboard: Next/Previous select, Confirm plays.
- **Widget** (`StreakWidgetReceiver`, Glance): streak, today's minutes vs goal, next unfinished block of today's
  plan. Refreshed by `WidgetProgressListener` after every save and hourly.
- **Reminders** (`ReminderScheduler` + `ReminderWorker`, WorkManager): one notification a day at the chosen time,
  skipped when today's goal is met (optional). Asks for `POST_NOTIFICATIONS` on Android 13+ when switched on.
- **Recording playback** (`RecordingPlayer`): MIDI out to the keyboard when available, else the optional `Synth`
  (`@BindsOptionalOf`, bound by workstream 1), else shows a message.

## PresentationHelper (casting to a TV)

`cast/PresentationHelper.kt` shows Compose content on a secondary display (HDMI, Miracast/Chromecast screen
mirroring, DeX monitor) through `android.app.Presentation`, while the phone keeps its own UI.

```kotlin
val cast = rememberPresentationHelper()            // null outside a ComponentActivity; auto start/stop
val displays by cast?.displays?.collectAsState() ?: remember { mutableStateOf(emptyList()) }
if (displays.isNotEmpty()) IconButton(onClick = {
    if (cast.showingOn.value != null) cast.dismiss()
    else cast.show { FallingNotesPresentation(displayState, positionTick = { run.position.value }, low, high) }
}) { Icon(Icons.Filled.Cast, "Show on TV") }
```

- `displays: StateFlow<List<PresentationDisplay>>` — presentation-capable displays, live.
- `show(displayId: Int? = null, content: @Composable () -> Unit): Boolean` — replaces anything shown; false if no display.
- `dismiss()`, `showingOn: StateFlow<Int?>`; auto-dismissed when the display disconnects or the helper stops.
- Content runs in its own composition (dark `KeysAgainTheme`) and can read the same StateFlows/lambdas as the studio.
- `FallingNotesPresentation(state, positionTick, lowestNote, highestNote, lookaheadMs = 4000.0)` wraps ws2's
  `FallingNotesView` full-screen on black. The Progress screen uses the helper to show a big streak + radar view.
