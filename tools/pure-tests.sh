#!/usr/bin/env bash
# The pure-Kotlin unit tests without Gradle or the Android SDK (docs/RESEARCH_2026-10.md §0):
# domain/*, the tag, duration and preview readers, the Search files walk, APNG / WebP containers, file types, and the MTP
# connection, mirror and transfers against a fake device (data/mtp).
# Downloads (kotlinc, JUnit, coroutines) go to $TYPECHECK_WORK, shared with tools/typecheck/run.sh.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
W="${TYPECHECK_WORK:-${TMPDIR:-/tmp}/android-explorer-typecheck}"
mkdir -p "$W"
KOTLINC="${KOTLINC:-$W/kotlinc}"
if [ ! -x "$KOTLINC/bin/kotlinc" ]; then
  curl -sSfL --retry 4 --retry-delay 3 -o "$W/kotlinc.zip" https://github.com/JetBrains/kotlin/releases/download/v2.1.20/kotlin-compiler-2.1.20.zip
  unzip -q -o "$W/kotlinc.zip" -d "$W"
fi
# Maven Central, then its Apache mirror (repo1 sometimes answers 429 to busy build containers).
for j in junit/junit/4.13.2/junit-4.13.2 org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3 \
  org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.1/kotlinx-coroutines-core-jvm-1.10.1; do
  f="$W/$(basename $j).jar"
  [ -s "$f" ] && unzip -tq "$f" >/dev/null 2>&1 && continue
  # tools/typecheck/run.sh may have fetched it already.
  [ -s "$W/jars/$(basename $j).jar" ] && cp "$W/jars/$(basename $j).jar" "$f" && continue
  curl -sSfL --retry 4 --retry-delay 3 -o "$f" "https://repo1.maven.org/maven2/$j.jar" ||
    curl -sSfL --retry 4 --retry-delay 3 -o "$f" "https://repo.maven.apache.org/maven2/$j.jar"
done
CO="$W/kotlinx-coroutines-core-jvm-1.10.1.jar"
CM="$REPO/core/src/main/kotlin/com/mediaviewer"
CT="$REPO/core/src/test/kotlin/com/mediaviewer"
OUT="$W/pure-out"
rm -rf "$OUT"
"$KOTLINC/bin/kotlinc" -nowarn -cp "$W/junit-4.13.2.jar:$CO" -d "$OUT" "$CM/platform/Log.kt" "$CM/platform/SystemClock.kt" \
  "$CM"/domain/*.kt "$CM/domain/model/FileEntry.kt" "$CM/data/fs/FileTypes.kt" "$CM/data/tags/MediaTags.kt" "$CM/data/tags/MediaDuration.kt" "$CM/data/tags/BlockSource.kt" \
  "$CM/data/thumbs/DocCovers.kt" "$CM/data/thumbs/WebpAnim.kt" "$CM/data/thumbs/ApngAnim.kt" \
  "$CM/data/fs/FolderScanner.kt" "$CM/data/fs/FileOps.kt" "$CM/data/fs/Archive.kt" "$CM/data/fs/FileFinder.kt" "$CM/data/fs/TextFile.kt" "$CM/data/thumbs/TextDecode.kt" \
  "$CM/data/mtp/MtpPaths.kt" "$CM/data/mtp/MtpDriver.kt" "$CM/data/mtp/MtpConnection.kt" "$CM/data/mtp/MtpMirror.kt" "$CM/data/mtp/MtpTransfer.kt" "$CM/data/mtp/MtpStream.kt" \
  "$CM/data/ssh/SshConfig.kt" "$CM/data/ssh/SshMounts.kt" "$CM/data/ssh/RemoteHosts.kt" "$CM/data/fs/FolderPoll.kt" "$CM/data/fs/FolderWatcher.kt" "$CM/data/thumbs/HeavyWork.kt" "$CM/data/thumbs/PriorityGate.kt" \
  "$CT"/domain/*.kt "$CT/data/MediaTagsTest.kt" "$CT/data/MediaDurationTest.kt" "$CT/data/BlockSourceTest.kt" "$CT/data/PreviewTest.kt" "$CT/data/ApngAnimTest.kt" "$CT/data/WebpAnimTest.kt" "$CT/data/FileTypesTest.kt" "$CT/data/FileFinderTest.kt" "$CT/data/FileOpsTest.kt" "$CT/data/ArchiveTest.kt" \
  "$CT/data/MtpPathsTest.kt" "$CT"/data/mtp/*.kt "$CT"/data/ssh/*.kt "$CT/data/thumbs/HeavyWorkTest.kt"
CLASSES=$(cd "$OUT" && find . -name '*Test.class' ! -name '*$*' | sed 's|^\./||; s|\.class$||; s|/|.|g')
java -cp "$OUT:$W/junit-4.13.2.jar:$W/hamcrest-core-1.3.jar:$CO:$KOTLINC/lib/kotlin-stdlib.jar" org.junit.runner.JUnitCore $CLASSES
