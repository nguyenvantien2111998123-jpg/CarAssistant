#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ASSET_DIR="$APP_DIR/src/main/assets/silent"
mkdir -p "$ASSET_DIR"

command -v ffmpeg >/dev/null 2>&1 || {
  echo "ffmpeg is required to generate the bundled silent MP4 assets" >&2
  exit 1
}

for n in 01 02 03; do
  output="$ASSET_DIR/track${n}.mp4"
  if [[ -s "$output" ]]; then
    existing_duration="$(ffprobe -v error -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 "$output" 2>/dev/null || echo 0)"
    if awk -v d="$existing_duration" 'BEGIN { if (d >= 1799 && d <= 1801) exit 0; exit 1 }'; then
      echo "Bundled track ${n} already valid: ${existing_duration}s"
      continue
    fi
  fi
  ffmpeg -hide_banner -loglevel error -y \
    -f lavfi -i anullsrc=r=44100:cl=mono -t 1800 \
    -c:a aac -profile:a aac_low -b:a 8k -movflags +faststart \
    -metadata title="Media Im Lang ${n}" \
    -metadata artist="CarAsistant" \
    "$output"
  test -s "$output"
  duration="$(ffprobe -v error -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 "$output")"
  awk -v d="$duration" 'BEGIN { if (d < 1799 || d > 1801) exit 1 }'
  echo "Bundled track ${n}: $(stat -c%s "$output") bytes, ${duration}s"
done
