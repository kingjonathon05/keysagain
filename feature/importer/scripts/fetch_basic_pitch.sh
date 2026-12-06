#!/usr/bin/env bash
# Fetches Spotify's Basic Pitch model (Apache 2.0) for on-device audio-to-notes transcription.
# Source: https://github.com/spotify/basic-pitch (basic_pitch/saved_models/icassp_2022/nmp.tflite)
# Without it, "Song from audio" falls back to the built-in monophonic melody tracker.
set -euo pipefail
cd "$(dirname "$0")/.."
DEST=src/main/assets/basic_pitch
URL=https://raw.githubusercontent.com/spotify/basic-pitch/main/basic_pitch/saved_models/icassp_2022/nmp.tflite
mkdir -p "$DEST"
curl -fL --retry 3 -o "$DEST/nmp.tflite.part" "$URL"
# A TFLite flatbuffer carries the "TFL3" identifier at byte offset 4.
if [ "$(dd if="$DEST/nmp.tflite.part" bs=1 skip=4 count=4 2>/dev/null)" != "TFL3" ]; then
  echo "Downloaded file is not a TFLite model" >&2; rm -f "$DEST/nmp.tflite.part"; exit 1
fi
mv "$DEST/nmp.tflite.part" "$DEST/nmp.tflite"
echo "Basic Pitch model saved to feature/importer/$DEST/nmp.tflite ($(wc -c < "$DEST/nmp.tflite") bytes)"
