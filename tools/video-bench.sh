#!/usr/bin/env bash
# The video measurement of docs/LINUX_DESKTOP_SPEC.md §4.2, on a desktop with a display.
#
#   tools/video-bench.sh                 # makes 720p and 1080p H.264 test clips with ffmpeg
#   tools/video-bench.sh DIR             # uses DIR's videos: 12 for the tiles, the largest full-window
#   COUNT=4 tools/video-bench.sh         # another number of tiles (Android plays at most 4)
#
# Prints one line per phase: CPU in % of one core, frames delivered / dropped as late / drawn.
# Pass: "dropped 0" for the full window, CPU under 150 % for the 12 tiles.
set -euo pipefail

cd "$(dirname "$0")/.."

step() { printf '\n== %s\n' "$*"; }
fail() { printf 'error: %s\n' "$*" >&2; exit 1; }

step "Checking prerequisites"
[[ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]] || fail "no display: run this in a desktop session"
command -v gst-inspect-1.0 >/dev/null || fail "GStreamer tools missing: sudo apt install gstreamer1.0-tools gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-libav"
gst-inspect-1.0 avdec_h264 >/dev/null 2>&1 || fail "no H.264 decoder: sudo apt install gstreamer1.0-libav"
for plugin in playbin videoconvert videoscale appsink; do
    gst-inspect-1.0 "$plugin" >/dev/null 2>&1 || fail "GStreamer element $plugin missing: sudo apt install gstreamer1.0-plugins-base"
done
hw=$(gst-inspect-1.0 2>/dev/null | grep -Eio '^(va|vaapi|nvcodec)[a-z]*:' | sort -u | tr -d ':' | tr '\n' ' ' || true)
echo "Hardware decoding plugins: ${hw:-none (software decoding)}"

tiles=()
if [[ $# -ge 1 ]]; then
    dir=$1
    [[ -d "$dir" ]] || fail "not a folder: $dir"
    step "Picking videos in $dir"
    mapfile -t found < <(find "$dir" -maxdepth 1 -type f \( -iname '*.mp4' -o -iname '*.mkv' -o -iname '*.webm' -o -iname '*.mov' \) -printf '%s\t%p\n' | sort -rn | cut -f2-)
    [[ ${#found[@]} -ge 1 ]] || fail "no .mp4, .mkv, .webm or .mov files in $dir"
    full=${found[0]}
    tiles=("${found[@]:0:12}")
else
    command -v ffmpeg >/dev/null || fail "ffmpeg makes the test clips: sudo apt install ffmpeg, or pass a folder of videos"
    clips=${XDG_CACHE_HOME:-$HOME/.cache}/media-viewer/video-bench
    mkdir -p "$clips"
    step "Making test clips in $clips (once)"
    for size in 1280x720 1920x1080; do
        out=$clips/test-$size.mp4
        [[ -s "$out" ]] && continue
        ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=$size:rate=30:duration=20" \
            -f lavfi -i "sine=frequency=440:duration=20" -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -shortest "$out"
        echo "made $out"
    done
    full=$clips/test-1920x1080.mp4
    tiles=("$clips/test-1280x720.mp4")
fi

step "Running the measurement (about 70 s; keep the window in front)"
echo "Tiles: ${#tiles[@]} clip(s) for ${COUNT:-12} tiles; full window: $full"
args=(--tiles "${tiles[@]}" --full "$full" --count "${COUNT:-12}")
./gradlew -q :desktop:videoBench --args="$(printf "'%s' " "${args[@]}")"
