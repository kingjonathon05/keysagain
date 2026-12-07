# Third-party code and assets

## Workstream 1 — Input and audio core (`:core:midi`, `:core:audio`)

| Component | Where | Licence | Source |
| --- | --- | --- | --- |
| kshoji USB-MIDI-Driver (ported parts: USB-MIDI event packet decoding, MIDI endpoint discovery, queued bulk writer, USB device filter) | `core/midi/src/main/kotlin/app/keysagain/midi/parse/UsbMidiPacketParser.kt`, `.../android/UsbMidiInterfaces.kt`, `.../android/UsbHostMidiPath.kt`, `core/midi/src/main/res/xml/keysagain_usb_midi_device_filter.xml` | Apache License 2.0, Copyright K.Shoji. Licence headers kept in each ported file. | https://github.com/kshoji/USB-MIDI-Driver (`MIDIDriver/src/jp/kshoji/driver/midi/device/MidiInputDevice.java`, `MidiOutputDevice.java`, `util/UsbMidiDeviceUtils.java`, `res/xml/device_filter.xml`) |
| TinySoundFont v0.9 (`tsf.h`, unmodified) | `core/audio/src/main/cpp/third_party/tsf.h` | MIT, Copyright (C) 2017-2025 Bernhard Schelling (based on SFZero, Copyright (C) 2012 Steve Folta). Licence text is in the header. | https://github.com/schellingb/TinySoundFont |
| Florestan piano SoundFont subset (`florestan-subset.sf2`, 520 KB) | `core/audio/src/main/assets/soundfonts/florestan-subset.sf2` | Public domain (the file's ICOP field reads "Public Domain"; Nando Florestan's piano). SHA-256 `1d890349a4bf0ae8d932000f0157633c03b81e127e479e069238ff382db44a32`. | TinySoundFont repository, `examples/florestan-subset.sf2` |
| Spotify Basic Pitch model (ICASSP 2022 `nmp.tflite`, 200 KB, unmodified) | `core/midi/src/main/assets/models/basic_pitch_nmp.tflite` | Apache License 2.0, Copyright 2022 Spotify AB. SHA-256 `3db297d54af8e01c6e5618245c956b1d71b6a2b978cb2dedb527173186552676`. | https://github.com/spotify/basic-pitch (`basic_pitch/saved_models/icassp_2022/nmp.tflite`) |
| Oboe (prefab AAR `com.google.oboe:oboe`) | Gradle dependency of `:core:audio` | Apache License 2.0, Google | https://github.com/google/oboe |
| LiteRT (`com.google.ai.edge.litert:litert`) | Gradle dependency of `:core:midi` | Apache License 2.0, Google | https://ai.google.dev/edge/litert |

The YIN pitch detector (`core/midi/.../mic/YinPitchDetector.kt`) is an original implementation of the published
algorithm (de Cheveigné and Kawahara, "YIN, a fundamental frequency estimator for speech and music", JASA 2002).
The online Basic Pitch note decoder follows the thresholds of basic-pitch's `note_creation.py` (onset 0.5, frame 0.3).

## Workstream 2 — Notation and rendering (`:core:notation`)

| Item | Licence | Source | Where |
| --- | --- | --- | --- |
| Bravura music font 1.482 (SMuFL) | SIL Open Font License 1.1 | Official repository: https://github.com/steinbergmedia/bravura (`redist/otf/Bravura.otf`) | `core/notation/src/main/res/font/bravura.otf`; licence shipped as `core/notation/src/main/assets/licenses/Bravura-OFL.txt` |

Notes:
- Engraving choice: Verovio (C++, LGPL) was the plan's suggestion. Building and binding it with the NDK
  was not attempted here; instead `:core:notation` contains a native Kotlin/Canvas engraver
  (`engrave/Engraver.kt`) that draws SMuFL glyphs from Bravura. No Verovio code is included.
- Bravura is used unmodified (the OFL forbids distributing modified versions under the reserved name).
  Glyph metrics hard-coded in `engrave/Glyphs.kt` come from Bravura's published metadata (`redist/Bravura.json`).
- SHA-256 of the bundled font: `cdf0f893ee1fdb64b7f6713d71ee0dcfc349c0ac01429a8e451b01a9e79f5f3b`.

## Workstream 7 — Vision and import (`:feature:importer`)

| Component | Use | Licence | How it gets into the app |
| --- | --- | --- | --- |
| [Spotify Basic Pitch](https://github.com/spotify/basic-pitch) model `nmp.tflite` | Polyphonic audio-to-notes for "Song from audio" | Apache 2.0 | Integration: uses the copy :core:midi bundles (`models/basic_pitch_nmp.tflite`, see Workstream 1). `feature/importer/scripts/fetch_basic_pitch.sh` remains as an optional override into `feature/importer/src/main/assets/basic_pitch/`. |
| Basic Pitch note post-processing | `BasicPitchNotes` is a Kotlin port of basic-pitch's `output_to_notes_polyphonic` / `model_frames_to_time` logic (no code copied verbatim) | Apache 2.0 | Source in `feature/importer/src/main/kotlin/app/keysagain/importer/audio/Transcription.kt` |
| [MediaPipe](https://github.com/google-ai-edge/mediapipe) Tasks Vision (`com.google.mediapipe:tasks-vision`) and `hand_landmarker.task` model | Hand landmarks for the posture camera | Apache 2.0 | Library from Google Maven. Model not committed: `feature/importer/scripts/fetch_hand_model.sh` downloads it from Google's model storage to `feature/importer/src/main/assets/mediapipe/`. |
| [LiteRT](https://ai.google.dev/edge/litert) (`com.google.ai.edge.litert:litert`) | Runs Basic Pitch | Apache 2.0 | Google Maven |
| [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) | Page capture and posture camera | Apache 2.0 | Google Maven |
| [Audiveris](https://github.com/Audiveris/audiveris) (via the backend's `POST /api/omr`) | Optical music recognition of scans and PDFs | AGPL 3.0 (runs on the backend only, not linked into the app) | Workstream 9's backend |

## Find Notes backend (`:backend`, `:core:songmatch`)

| Component | Use | Licence | Source |
| --- | --- | --- | --- |
| [jsoup](https://jsoup.org) `org.jsoup:jsoup:1.21.2` | Lenient HTML parser for the source connectors | MIT | Maven Central |

The connectors read public search pages of BitMidi, FreeMidi, MidiWorld, VGMusic, the Mutopia Project and Midis101 (no
APIs exist); see docs/BACKEND_API.md › Find Notes. Midis101 (midis101.com, added 2026-12-07) was checked before it was
added: its robots.txt only disallows `/wp-admin/` and `/admin/`, and the site publishes no terms that restrict automated
access; it can be switched off like every source (`PUT /api/notes/sources`). Sites whose robots.txt forbids the
requests a connector needs (BitMidi's `/uploads/`, MidiShow's downloads) are not used for downloads; mididb.com only
offers short demo files and was not added. Downloaded MIDI files are third-party works cached for the owner's
personal practice only and are never committed or re-published. The HTML fixtures in `backend/src/test/resources/notes/`
are trimmed copies of those sites' search pages (structure only), kept for parser tests. Mutopia pieces carry their own
licences (public domain or Creative Commons), shown in `NotesSearchResult.licence`.
