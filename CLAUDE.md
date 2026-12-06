# Keys Again

Android app that coaches a lapsed piano player back to their old level by listening to a real keyboard (USB-MIDI first; Yamaha DGX-305 is the target keyboard). Product plan: `docs/PLAN.md`. Module ownership and contract rules: `docs/WORKSTREAMS.md`.

## Build
- Java comes from Android Studio: `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"` (no system JDK).
- `./gradlew :app:assembleDebug` builds the app; `./gradlew testDebugUnitTest :core:model:test :core:testing:test` runs unit tests.
- AGP 9 with built-in Kotlin (no `kotlin-android` plugin), Hilt + KSP, Compose, minSdk 29, compile/target 37.

## Rules
- Contracts in `core/model` and `core/notation/.../Notation.kt` are frozen: add, never rename or remove.
- Every timing value in the live note path is System.nanoTime()-based nanoseconds, already latency-corrected.
- Nothing core needs the network. The Claude API key lives only on the backend.
- Never commit secrets, keystores or `keystore.properties`.
