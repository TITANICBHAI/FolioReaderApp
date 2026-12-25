#!/usr/bin/env bash
# Runs the tests that need an emulator, and exits with Gradle's status.
#
# The render tests write every picture they draw to the log, in pieces under the tag FolioRender (a line
# "BEGIN name bytes crc", base64 lines, then "END name"). This keeps what they write while Gradle runs and
# copies it into the job log, so that the pictures can be rebuilt from the log afterwards and looked at.
set -u

# Some boots of the Android 10 image give every process, the system's own included, a 16 MB heap. No real
# phone does that, and tests with large pictures then run out of memory. Set the heap a modest phone has and
# restart Android so that it is certainly in force.
heap() { adb shell getprop "dalvik.vm.$1" | tr -d '\r'; }
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "29" ]; then
  echo "Heap after boot: growth limit '$(heap heapgrowthlimit)', size '$(heap heapsize)'"
  adb root
  adb wait-for-device
  adb shell setprop dalvik.vm.heapgrowthlimit 192m
  adb shell setprop dalvik.vm.heapsize 512m
  adb shell stop
  adb shell setprop sys.boot_completed 0
  adb shell start
  for _ in $(seq 90); do
    [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
    sleep 2
  done
  # Past the lock screen that a restart brings back.
  adb shell input keyevent 82
  echo "Android restarted with growth limit '$(heap heapgrowthlimit)'"
fi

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
