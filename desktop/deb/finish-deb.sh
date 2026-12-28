#!/usr/bin/env bash
# Edits the .deb that jpackage wrote in DIR, with the files next to this script (docs/LINUX_DESKTOP_SPEC.md §7.3):
#   control               Depends added to jpackage's list (it can't see GStreamer), other fields set
#   media-viewer.desktop  the menu entry; APPLICATION_* are taken from jpackage's entry
#   copyright             the notices, as share/doc/copyright
# and the launcher's settings get the build variant and commit, which the crash report shows.
# jpackage's own templates can't be used: the Compose plugin passes its own --resource-dir last and empties it.
# Usage: finish-deb.sh DIR VARIANT COMMIT
set -euo pipefail
usage="usage: finish-deb.sh DIR VARIANT COMMIT"
dir=${1:?$usage}
variant=${2:?$usage}
commit=${3:?$usage}
here=$(cd "$(dirname "$0")" && pwd)
for tool in dpkg-deb sed find; do command -v "$tool" >/dev/null || { echo "finish-deb: $tool is missing" >&2; exit 1; }; done
shopt -s nullglob
debs=("$dir"/*.deb)
[[ ${#debs[@]} -eq 1 ]] || { echo "finish-deb: expected one .deb in $dir, found ${#debs[@]}" >&2; exit 1; }
deb=${debs[0]}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
root=$work/root

echo "finish-deb: unpacking $(basename "$deb")"
dpkg-deb -R "$deb" "$root"

echo "finish-deb: control"
ctl=$root/DEBIAN/control
while IFS= read -r line; do
    [[ -z $line ]] && continue
    field=${line%%:*}
    value=${line#*: }
    if [[ $field == Depends ]]; then
        grep -q '^Depends: ' "$ctl" || { echo "finish-deb: jpackage's control has no Depends" >&2; exit 1; }
        sed -i "s|^Depends: \(.*[^ ]\) *$|Depends: \1, $value|" "$ctl"
    elif grep -q "^$field: " "$ctl"; then
        sed -i "s|^$field: .*|$field: $value|" "$ctl"
    else
        sed -i "/^Description: /i $field: $value" "$ctl"
    fi
done < "$here/control"

echo "finish-deb: menu entry"
entries=()
while IFS= read -r f; do entries+=("$f"); done < <(find "$root/opt" -name '*.desktop' -not -path '*/runtime/*')
[[ ${#entries[@]} -eq 1 ]] || { echo "finish-deb: expected one .desktop file, found ${#entries[@]}" >&2; exit 1; }
entry=${entries[0]}
get() { sed -n "s|^$1=||p" "$entry" | head -n 1; }
exec_path=$(get Exec); icon=$(get Icon); comment=$(get Comment); categories=$(get Categories)
[[ -n $exec_path && -n $icon ]] || { echo "finish-deb: no Exec or Icon in $entry" >&2; exit 1; }
sed -e "s|APPLICATION_LAUNCHER|$exec_path|" -e "s|APPLICATION_ICON|$icon|" \
    -e "s|APPLICATION_DESCRIPTION|$comment|" -e "s|DEPLOY_BUNDLE_CATEGORY|$categories|" \
    "$here/media-viewer.desktop" > "$entry"

echo "finish-deb: notices"
docs=("$root"/opt/*/share/doc)
[[ ${#docs[@]} -eq 1 ]] || { echo "finish-deb: no share/doc folder" >&2; exit 1; }
cp "$here/copyright" "${docs[0]}/copyright"

echo "finish-deb: launcher settings"
cfgs=("$root"/opt/*/lib/app/*.cfg)
[[ ${#cfgs[@]} -eq 1 ]] || { echo "finish-deb: expected one launcher .cfg, found ${#cfgs[@]}" >&2; exit 1; }
grep -q '^\[JavaOptions\]$' "${cfgs[0]}" || { echo "finish-deb: no [JavaOptions] in ${cfgs[0]}" >&2; exit 1; }
sed -i "/^\[JavaOptions\]$/a java-options=-Dmediaviewer.variant=$variant\njava-options=-Dmediaviewer.commit=$commit" "${cfgs[0]}"

echo "finish-deb: packing"
dpkg-deb --root-owner-group -b "$root" "$deb" >/dev/null
