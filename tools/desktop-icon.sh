#!/usr/bin/env bash
# Renders desktop/icon.svg into desktop/icon.png (512 px), the Linux package's icon. Needs ffmpeg built with librsvg.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
command -v ffmpeg >/dev/null || { echo "ffmpeg is missing: sudo apt install ffmpeg" >&2; exit 1; }
[[ $(ffmpeg -hide_banner -decoders 2>/dev/null) == *librsvg* ]] || { echo "this ffmpeg has no librsvg decoder" >&2; exit 1; }
echo "Rendering desktop/icon.png"
ffmpeg -loglevel error -y -i "$root/desktop/icon.svg" -frames:v 1 -pix_fmt rgba "$root/desktop/icon.png"
ffprobe -v error -show_entries stream=width,height,pix_fmt -of csv=p=0 "$root/desktop/icon.png"
