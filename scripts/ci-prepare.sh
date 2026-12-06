#!/usr/bin/env bash
# Makes the checked-in Gradle setup work on a CI runner. Used by .github/workflows/*.yml.
set -euo pipefail
cd "$(dirname "$0")/.."

# gradle.properties pins org.gradle.java.home to Android Studio's JBR on the Mac. Properties in
# ~/.gradle/gradle.properties take precedence over the project's, so point Gradle at the runner's JDK instead.
: "${JAVA_HOME:?JAVA_HOME must be set (actions/setup-java does this)}"
mkdir -p "$HOME/.gradle"
echo "org.gradle.java.home=$JAVA_HOME" >> "$HOME/.gradle/gradle.properties"

# settings.gradle.kts includes :backend and :wear; Gradle refuses missing project directories, and an empty
# directory isn't tracked by git. Harmless once those modules exist.
mkdir -p backend wear

# The Android SDK location comes from ANDROID_HOME (set by android-actions/setup-android).
if [ ! -f local.properties ] && [ -n "${ANDROID_HOME:-}" ]; then
  echo "sdk.dir=$ANDROID_HOME" > local.properties
fi
# :core:audio builds C++ (Oboe via prefab) with externalNativeBuild: pinned NDK and CMake (see core/audio/build.gradle.kts).
if [ -n "${ANDROID_HOME:-}" ]; then
  SDKMANAGER="$(command -v sdkmanager || true)"
  [ -z "$SDKMANAGER" ] && SDKMANAGER="$(ls "$ANDROID_HOME"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | head -n1 || true)"
  if [ -n "$SDKMANAGER" ]; then
    (yes || true) | "$SDKMANAGER" --install "cmake;3.31.6" "ndk;30.0.16248370" >/dev/null
  fi
fi
chmod +x gradlew
