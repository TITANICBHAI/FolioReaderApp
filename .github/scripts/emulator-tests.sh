#!/usr/bin/env bash
# Runs the tests that need an emulator, and exits with Gradle's status.
#
# The render tests write every picture they draw to the log, in pieces under the tag FolioRender (a line
# "BEGIN name bytes crc", base64 lines, then "END name"). This keeps what they write while Gradle runs and
# copies it into the job log, so that the pictures can be rebuilt from the log afterwards and looked at.
set -u

log=/tmp/folio-render.log
adb logcat -c
adb logcat -v raw FolioRender:I '*:S' > "$log" &
reader=$!

status=0
./gradlew :app:connectedDebugAndroidTest --no-daemon || status=$?

# Let the last lines arrive, then stop the reader that this script started.
sleep 3
kill "$reader" 2>/dev/null || true
wait "$reader" 2>/dev/null || true

echo "::group::Pictures drawn by the render tests ($(wc -c < "$log") bytes)"
cat "$log"
echo "::endgroup::"

if [ "$status" -ne 0 ]; then
  echo "::group::Crash log"
  adb logcat -d AndroidRuntime:E DEBUG:F libc:F '*:S' | tail -300
  echo "::endgroup::"
fi
exit "$status"
