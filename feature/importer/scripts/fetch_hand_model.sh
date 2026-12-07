#!/usr/bin/env bash
# Fetches MediaPipe's hand landmarker model (Apache 2.0) for the hand-posture camera.
# Source: Google's official MediaPipe model storage.
# Without it, the Posture screen explains how to install the model instead of tracking hands.
set -euo pipefail
cd "$(dirname "$0")/.."
DEST=src/main/assets/mediapipe
URL=https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task
mkdir -p "$DEST"
curl -fL --retry 3 -o "$DEST/hand_landmarker.task.part" "$URL"
# .task bundles are zip archives (Google's has 2 padding bytes before the header, so test with unzip).
if ! unzip -l "$DEST/hand_landmarker.task.part" 2>/dev/null | grep -q "hand_landmarks_detector.tflite"; then
  echo "Downloaded file is not a MediaPipe task bundle" >&2; rm -f "$DEST/hand_landmarker.task.part"; exit 1
fi
mv "$DEST/hand_landmarker.task.part" "$DEST/hand_landmarker.task"
echo "Hand landmarker saved to feature/importer/$DEST/hand_landmarker.task ($(wc -c < "$DEST/hand_landmarker.task") bytes)"
