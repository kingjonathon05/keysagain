# Releasing Keys Again

Keys Again isn't on the Play Store. Every version is a **GitHub Release** on the public repo
[`kingjonathon05/keysagain`](https://github.com/kingjonathon05/keysagain/releases), built and signed by GitHub
Actions, and the app updates itself from there (Settings → Updates).

```
scripts/release.sh minor  ──push tag v1.4.0──▶  .github/workflows/release.yml  ──▶  GitHub Release v1.4.0
                                                 test · build · sign · verify          keysagain-1.4.0-vc1040099.apk
                                                                                                │
                     phone: launch + daily check (WorkManager)  ◀── api.github.com/…/releases ──┘
                     "Update available" → download → verify signature → Android installer
```

## Contents

1. [One-time setup](#one-time-setup)
2. [Cutting a release](#cutting-a-release)
3. [Version numbers](#version-numbers)
4. [What the workflows do](#what-the-workflows-do)
5. [How the app updates itself](#how-the-app-updates-itself)
6. [Beta channel and rollback](#beta-channel-and-rollback)
7. [Troubleshooting](#troubleshooting)
8. [For other workstreams (integration)](#for-other-workstreams-integration)

## One-time setup

All of this happens on the Mac Studio. Nothing secret ever goes into the repo (`.gitignore` already excludes
`*.jks`, `*.keystore` and `keystore.properties`).

### 1. Make the repo public

The app reads releases anonymously, so `kingjonathon05/keysagain` must be public. Until it is, the Updates screen
says "No releases found" (GitHub returns 404 for private repos to anonymous callers).

### 2. Create the signing key

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
scripts/create-keystore.sh
```

This creates, **outside the repo**:

| File | What |
| --- | --- |
| `~/.keysagain/keysagain-release.jks` | PKCS12 keystore, RSA 4096, valid 30 years, alias `keysagain` |
| `~/.keysagain/keystore.properties` | its path and generated password (mode 600) |

It prints the certificate's SHA-256 fingerprint, the keystore as base64, and the `gh` commands to store it in GitHub.
Override the location with `KEYSAGAIN_SECRETS_DIR`; it refuses to write inside a git repository or over an existing
keystore. `scripts/create-keystore.sh --print` shows the commands again later.

> **Back up `~/.keysagain` now** (password manager or encrypted backup). Android only accepts an update signed
> with the same key as the installed app. Lose the key and every installed copy has to be uninstalled (losing its
> local data) before a new build can go on.

### 3. Add the GitHub secrets

Either run `scripts/create-keystore.sh --set-secrets` (needs `gh auth login`), or paste the printed commands:

| Name | Kind | Value |
| --- | --- | --- |
| `KEYSAGAIN_KEYSTORE_BASE64` | secret | the keystore, base64 |
| `KEYSAGAIN_KEYSTORE_PASSWORD` | secret | keystore password |
| `KEYSAGAIN_KEY_ALIAS` | secret | `keysagain` |
| `KEYSAGAIN_KEY_PASSWORD` | secret | key password (same as the keystore's for PKCS12) |
| `KEYSAGAIN_CERT_SHA256` | variable (optional, recommended) | certificate fingerprint; the release fails if the APK is signed with anything else |

`app/build.gradle.kts` reads `KEYSAGAIN_KEYSTORE`, `KEYSAGAIN_KEYSTORE_PASSWORD`, `KEYSAGAIN_KEY_ALIAS` and
`KEYSAGAIN_KEY_PASSWORD` from the environment; the workflow decodes the keystore to a temp file and sets them.

### 4. Local release builds (optional)

```sh
ln -s ~/.keysagain/keystore.properties keystore.properties   # repo root, gitignored
./gradlew :app:assembleRelease -PkeysagainVersion=1.4.0
```

Without a keystore, `assembleRelease` falls back to the debug key, which is fine for trying a release build but
can never update a release-signed install.

### 5. First install on each device

Debug builds (Android Studio, CI artifacts) are signed with the debug key, so a release can't install over them.
Once per device: uninstall any debug build, download the latest `keysagain-*.apk` from the Releases page and open
it (allow "Install unknown apps" for your browser or Files app when asked). From then on, updates install from
inside the app.

## Cutting a release

From an up-to-date, clean `main`:

```sh
scripts/release.sh minor              # 1.3.0 -> 1.4.0
scripts/release.sh patch              # 1.4.0 -> 1.4.1
scripts/release.sh major              # 1.4.1 -> 2.0.0
scripts/release.sh beta               # 1.4.1 -> 1.5.0-beta.1, then -beta.2, -beta.3 ...
scripts/release.sh beta patch         # 1.4.1 -> 1.4.2-beta.1
scripts/release.sh rc                 # 1.5.0-beta.3 -> 1.5.0-rc.1
scripts/release.sh final              # 1.5.0-rc.1 -> 1.5.0
scripts/release.sh 1.6.0              # explicit
scripts/release.sh minor --dry-run    # show the version and release notes, change nothing
```

It checks the tree is clean and in sync with `origin/main`, computes the version from the existing tags, refuses
anything that isn't newer than the latest tag, previews the release notes, asks for confirmation, then creates an
annotated tag `vX.Y.Z` and pushes it. `--test` runs the unit tests first, `--yes` skips the prompt,
`--allow-branch` releases from another branch.

There is no version file to bump: **the tag is the version**. Watch the build at
<https://github.com/kingjonathon05/keysagain/actions> (`gh run watch`). Devices on the matching channel see it at
their next check (app launch, daily, or "Check now").

To re-publish a release (e.g. after fixing a secret), re-run the failed workflow run; it updates the existing
release in place. To withdraw a release, delete it on GitHub (and the tag); apps stop offering it at their next check.

## Version numbers

Tags are `vMAJOR.MINOR.PATCH` with an optional `-alpha.N`, `-beta.N` or `-rc.N` (N = 0..31). The Android
`versionCode` is derived from the tag, so it always increases in the same order as the versions:

```
versionCode = major × 1,000,000 + minor × 10,000 + patch × 100 + suffix
suffix      = alpha.N → 1+N   beta.N → 33+N   rc.N → 65+N   final → 99
```

| Tag | versionCode |
| --- | --- |
| `v0.1.0` | 10099 |
| `v1.4.0-beta.2` | 1040035 |
| `v1.4.0-rc.1` | 1040066 |
| `v1.4.0` | 1040099 |
| `v2.0.0` | 2000099 |

Limits: minor and patch ≤ 99, major ≤ 2099. The same formula lives in three places, all pinned to the table above:
`app/version.gradle` (sets `versionName`/`versionCode` when the build gets `-PkeysagainVersion`, and provides
`./gradlew :app:printKeysagainVersionCode -PkeysagainVersion=1.4.0`), `scripts/version-lib.sh` and
`core/update/.../AppVersion.kt` (unit-tested). Builds without `-PkeysagainVersion` keep the defaults in
`app/build.gradle.kts`.

`app/version.gradle` is Groovy on purpose: an extra `.gradle.kts` script in the app module crashes Android Lint's
build-script analysis during `lintVitalAnalyzeRelease`.

## What the workflows do

### CI — `.github/workflows/ci.yml`

On pushes to `main` and `ws/**`, and on pull requests: JDK 21, Android SDK, then
`testDebugUnitTest :core:model:test :core:testing:test :app:assembleDebug` (plus `:backend:test` and
`:wear:assembleDebug` once those modules exist). Test reports are uploaded on failure, the debug APK on success.

### Release — `.github/workflows/release.yml`

On a pushed tag `v*`:

1. Validates the tag against the version scheme.
2. Sets up JDK 21, the Android SDK and Gradle (`scripts/ci-prepare.sh` points Gradle at the runner's JDK, since
   `gradle.properties` pins the Mac's Android Studio JBR, and creates the `backend/`/`wear/` directories that
   `settings.gradle.kts` includes before those modules exist).
3. Decodes the keystore from `KEYSAGAIN_KEYSTORE_BASE64` into the runner's temp directory (deleted at the end).
4. Runs the unit tests, then `:app:assembleRelease -PkeysagainVersion=<tag>`.
5. Verifies the APK with `apksigner` (refuses a debug-signed APK, and checks the certificate against
   `KEYSAGAIN_CERT_SHA256` when that variable is set) and checks `versionName`/`versionCode` with `aapt2`.
6. Names it `keysagain-<version>-vc<versionCode>.apk` and writes a `.sha256` next to it.
7. Writes release notes with `scripts/release-notes.sh`: commits since the previous **final** release for a final
   tag, or since the previous tag of any kind for a pre-release, grouped into New / Fixes / Other changes, plus a
   compare link and two hidden markers the app reads:
   `<!-- keysagain:versionCode=1040099 -->` and `<!-- keysagain:sha256=… -->`.
8. Publishes the GitHub Release with the APK and checksum. Tags with `-alpha`, `-beta` or `-rc` are marked
   **pre-release** (and never "latest"); others are marked latest.

All actions are pinned to full commit SHAs (version in a comment). Update them deliberately.

## How the app updates itself

Code: `:core:update` (`app.keysagain.update`). Screen: Settings → Updates (`Routes.UPDATES`).

**Checking.** On every app launch and once a day (WorkManager, network required) the app calls
`GET https://api.github.com/repos/kingjonathon05/keysagain/releases?per_page=50` with no token. Scheduling starts
automatically through `androidx.startup`; the app shell needs no wiring.

- The response's `ETag` is stored and sent back as `If-None-Match`; unchanged lists come back as `304 Not Modified`,
  which doesn't count against GitHub's limit.
- Anonymous requests are limited to 60 per hour per IP. On a `403`/`429` with `x-ratelimit-remaining: 0` (or a
  `retry-after`), the app stores the reset time and sends nothing until then, even for "Check now".
- Automatic checks run at most every 15 minutes; failed daily checks retry with backoff.
- The release list is cached on disk, so the Updates screen and rollback list work offline.

**Choosing.** Drafts and tags outside the scheme are ignored. A release counts as a pre-release if GitHub marks it
so or its tag has a pre-release suffix. The update offered is the newest release on your channel that has an APK and
a higher versionCode than the installed app. versionCode comes from the body marker, else the `-vc<code>.apk` asset
name, else the tag.

**Installing ("Download and install").**

1. Downloads the APK to the app's cache with progress. Leaving the screen doesn't stop it, and a complete,
   checksum-matching download is reused instead of fetched again.
2. Checks the size, and the SHA-256 against GitHub's own asset digest (or the body marker).
3. Reads the APK with `PackageManager.getPackageArchiveInfo(…, GET_SIGNING_CERTIFICATES)` and checks: same package
   name, the versionCode the release promised, newer than installed, and **signed by the same certificate as the
   installed app** (SHA-256 of each certificate; a rotated key is accepted when its lineage contains the installed
   certificate, the same rule Android applies). Anything else is refused with an explanation, before Android sees it.
4. If Android hasn't allowed Keys Again to install apps yet, the screen explains and opens
   *Settings → Install unknown apps → Allow from this source*; coming back continues the install automatically.
5. Hands the APK to Android's `PackageInstaller` session API. Android shows its own "Update this app?" dialog;
   when it finishes, Keys Again restarts on the new version.

A daily check that finds a new version posts one notification ("Keys Again 1.4.0 is available"), only if
notifications are allowed; the app never asks for that permission for updates alone.

## Beta channel and rollback

**Beta channel.** Settings → Updates → *Beta channel* also offers pre-releases (the tablet, for example). Turning it
off doesn't downgrade anything; that device just waits for the next final release newer than what it has (a
final `1.5.0` is always newer than `1.5.0-beta.3`).

**Rollback.** Older releases on your channel are listed under *Earlier versions*, with their notes. Android refuses
to install a lower versionCode over a higher one (only `adb install -d` on debuggable builds can), so the app
doesn't pretend it can. The downgrade-safe path it offers:

1. **Save APK**: downloads the older APK to the public *Downloads* folder (DownloadManager), where it survives an
   uninstall. Or open the release page.
2. **Uninstall…**: opens the app's system settings. Uninstalling deletes practice data stored only on this device;
   whatever the backend sync holds can be pulled back afterwards.
3. Open the saved APK from Downloads and install it.

The usual fix for a bad release is a new one: revert on `main` and `scripts/release.sh patch`; devices pick it up
as a normal update with their data intact.

## Troubleshooting

| Symptom | Cause / fix |
| --- | --- |
| "No releases found: … isn't public yet" | Repo is private or has no releases yet. |
| "The APK is signed with a different key" | The installed app is a debug build, or a release was signed with a different keystore. Check `KEYSAGAIN_CERT_SHA256`; for debug builds, uninstall and install a release APK once. |
| "GitHub's hourly limit … was reached" | 60 anonymous requests/hour per IP (shared by everything on your Wi-Fi). Wait until the time shown. |
| Release workflow: "Secret KEYSAGAIN_KEYSTORE_BASE64 is not set" | Run step 3 of the setup. |
| Release workflow: "signed with the debug key" | A keystore secret is wrong or empty; Gradle fell back to the debug key. |
| Release workflow: tag rejected | Use `vX.Y.Z` or `vX.Y.Z-beta.N` (alpha/beta/rc, N ≤ 31), ideally via `scripts/release.sh`. |
| "Android refused the update" | Usually a signature or version conflict reported by the system installer; the message has the details. |
| Install fails with "Install not allowed" / verification failure | Google Play Protect scans sideloaded APKs it hasn't seen before and may show its own dialog after Android's "Update" prompt; choose to scan/install anyway. If it rejects outright, install that one APK from the Releases page by hand. (Observed once on a Google Play emulator image: the first install of a new build was rejected after its scan; the retry went through.) |
| Update downloaded but nothing happens | Android's confirmation is shown when the Updates screen is in front; reopen it. |

## For other workstreams (integration)

- **Home screen banner** (`:feature:learn`): add `implementation(project(":core:update"))` and place
  ```kotlin
  app.keysagain.update.ui.UpdateBanner(onOpen = { nav.go(Routes.UPDATES) }, modifier = Modifier.padding(horizontal = 16.dp))
  ```
  near the top of the home screen. It renders nothing unless an update is available and not dismissed ("Later"
  hides it until a newer version appears). It never touches the network itself.
- **Notification tap**: the update notification opens the launcher activity with the string extra
  `app.keysagain.OPEN_ROUTE = "updates"` (`UpdateNotifier.EXTRA_OPEN_ROUTE`). The app shell can route it with
  `nav.go(Routes.UPDATES)`; without that it simply opens the app.
- **WorkManager**: `UpdateCheckWorker` is a plain `CoroutineWorker`, so it works with the default initializer or a
  `HiltWorkerFactory` configuration. Scheduling waits for the first Activity, i.e. after `Application.onCreate`.
- **Manifest** (merged from `:core:update`): `INTERNET`, `ACCESS_NETWORK_STATE`, `REQUEST_INSTALL_PACKAGES`,
  `POST_NOTIFICATIONS` (not requested at runtime by this module), the installer result receiver and the startup
  initializer.
