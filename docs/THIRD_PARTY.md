# Third-party code and assets

## Workstream 7 — Vision and import (`:feature:importer`)

| Component | Use | Licence | How it gets into the app |
| --- | --- | --- | --- |
| [Spotify Basic Pitch](https://github.com/spotify/basic-pitch) model `nmp.tflite` | Polyphonic audio-to-notes for "Song from audio" | Apache 2.0 | Not committed. `feature/importer/scripts/fetch_basic_pitch.sh` downloads it to `feature/importer/src/main/assets/basic_pitch/`. Without it the app uses its built-in melody tracker. |
| Basic Pitch note post-processing | `BasicPitchNotes` is a Kotlin port of basic-pitch's `output_to_notes_polyphonic` / `model_frames_to_time` logic (no code copied verbatim) | Apache 2.0 | Source in `feature/importer/src/main/kotlin/app/keysagain/importer/audio/Transcription.kt` |
| [MediaPipe](https://github.com/google-ai-edge/mediapipe) Tasks Vision (`com.google.mediapipe:tasks-vision`) and `hand_landmarker.task` model | Hand landmarks for the posture camera | Apache 2.0 | Library from Google Maven. Model not committed: `feature/importer/scripts/fetch_hand_model.sh` downloads it from Google's model storage to `feature/importer/src/main/assets/mediapipe/`. |
| [LiteRT](https://ai.google.dev/edge/litert) (`com.google.ai.edge.litert:litert`) | Runs Basic Pitch | Apache 2.0 | Google Maven |
| [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) | Page capture and posture camera | Apache 2.0 | Google Maven |
| [Audiveris](https://github.com/Audiveris/audiveris) (via the backend's `POST /api/omr`) | Optical music recognition of scans and PDFs | AGPL 3.0 (runs on the backend only, not linked into the app) | Workstream 9's backend |
