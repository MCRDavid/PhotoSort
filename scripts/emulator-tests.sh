#!/usr/bin/env bash
# Installs both apps on a running emulator and runs the device tests in order.
# Usage: scripts/emulator-tests.sh <output folder>
set -uo pipefail
out=${1:-build/emulator}; mkdir -p "$out"
pkg=uk.daviduk.photosort
adb install -r -g updater/build/outputs/apk/debug/updater-debug.apk || exit 1
adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
adb shell appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES ACCESS_MEDIA_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $pkg android.permission.$p; done
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
adb logcat -c

fail=0
run() {
  echo "::group::$1"
  timeout "$2" adb shell am instrument -w -e class "$pkg.$1" $pkg.test/androidx.test.runner.AndroidJUnitRunner | tee "$out/$(echo "$1" | tr '#' '-').txt"
  echo "::endgroup::"
  if grep -q "^OK (" "$out/$(echo "$1" | tr '#' '-').txt"; then echo "PASS $1"; else echo "::error::FAILED $1"; fail=1; fi
}
run MoverTest 180
run ScreenTest#step1_updaterDownloadsModelsAndPhotoSortTakesThem 600
run ScanTest 420
run ScreenTest#step2_scanReviewMoveUndo 420
adb shell locksettings set-pin 1234
run ScreenTest#step3_lockAndScreenshotBlock 120
adb shell locksettings clear --old 1234

adb pull /sdcard/Download/photosort-shots "$out/" >/dev/null 2>&1
adb logcat -d > "$out/logcat.txt"
grep -E "PhotoSortTest" "$out/logcat.txt" | sed 's/^.*PhotoSortTest: //'
exit $fail
