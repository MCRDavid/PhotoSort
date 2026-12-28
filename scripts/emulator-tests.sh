#!/usr/bin/env bash
# Installs both apps on a running emulator and runs the device tests in order.
# Usage: scripts/emulator-tests.sh <output folder> <models folder>
set -uo pipefail
out=${1:-build/emulator}; mkdir -p "$out"
models=${2:-build/models}
pkg=uk.daviduk.photosort
adb install -r -g updater/build/outputs/apk/debug/updater-debug.apk || exit 1
# PhotoSort is installed by the Updater test, then again here in case that failed.
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
app_apk=app/build/outputs/apk/debug/app-debug.apk
adb install -r updater/build/outputs/apk/androidTest/debug/updater-debug-androidTest.apk || exit 1
adb push $app_apk /data/local/tmp/photosort.apk >/dev/null || exit 1
adb shell appops set $pkg.updater REQUEST_INSTALL_PACKAGES allow
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
# A slow emulator's own apps can freeze while starting, and the "isn't responding" box covers
# ours. Hide those boxes and close any that is already open. A crash in our apps still fails
# its test, because the screen it waits for never shows.
adb shell settings put global hide_error_dialogs 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
adb shell am force-stop com.google.android.apps.nexuslauncher
# Lets the scan tests run even if the Updater's download test fails.
adb push "$models" /data/local/tmp/models >/dev/null || exit 1
adb shell ls -l /data/local/tmp/models
adb logcat -c

fail=0
# run <test> <seconds> [app package]
run() {
  echo "::group::$1"
  timeout "$2" adb shell am instrument -w -e class "${3:-$pkg}.$1" ${3:-$pkg}.test/androidx.test.runner.AndroidJUnitRunner | tee "$out/$(echo "$1" | tr '#' '-').txt"
  echo "::endgroup::"
  if grep -q "^OK (" "$out/$(echo "$1" | tr '#' '-').txt"; then echo "PASS $1"; else echo "::error::FAILED $1"; fail=1; fi
}
run InstallTest 180 $pkg.updater
adb uninstall $pkg.updater.test >/dev/null
adb install -r $app_apk || exit 1
adb shell appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES ACCESS_MEDIA_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $pkg android.permission.$p; done
run MoverTest 180
run GroupsTest 120
run ScreenTest#step1_updaterDownloadsModelsAndPhotoSortTakesThem 600
run ScanTest 420
run ScreenTest#step2_scanReviewMoveUndo 420
adb shell locksettings set-pin 1234
run ScreenTest#step3_lockAndScreenshotBlock 120
adb shell locksettings clear --old 1234

adb pull /sdcard/Download/photosort-shots "$out/" >/dev/null 2>&1
adb logcat -d > "$out/logcat.txt"
grep -E "PhotoSortTest" "$out/logcat.txt" | sed 's/^.*PhotoSortTest: //'
echo "Freezes and crashes in our apps:"; grep -E "ANR in uk.daviduk|FATAL EXCEPTION" -A2 "$out/logcat.txt" || echo none
exit $fail
