#!/usr/bin/env bash
# Checks finished APKs, not just the build's manifest: permissions as Android will read
# them, and no bundled Android framework classes (Play Protect blocks those).
# Usage: scripts/check-apk.sh <photosort.apk> <updater.apk>
set -euo pipefail
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
app=$("$tools/aapt2" dump permissions "$1"); updater=$("$tools/aapt2" dump permissions "$2")
echo "$app"; echo "$updater"
if echo "$app" | grep -E "INTERNET|ACCESS_NETWORK_STATE|ACCESS_WIFI_STATE"; then echo "::error::PhotoSort asks for network access"; exit 1; fi
if echo "$updater" | grep -E "MEDIA|EXTERNAL_STORAGE"; then echo "::error::The Updater asks for photo or file access"; exit 1; fi
if echo "$updater" | grep REQUEST_INSTALL_PACKAGES; then echo "::error::Play Protect blocks an Updater that asks to install apps"; exit 1; fi
# The build renames some kinds of asset (.gz loses its ending), so look for the exact name.
for f in places subjects explicit_graph; do
  if ! unzip -l "$1" assets/$f.bin >/dev/null; then echo "::error::PhotoSort is missing assets/$f.bin"; exit 1; fi
done
for apk in "$1" "$2"; do
  tmp=$(mktemp -d); unzip -q -o "$apk" 'classes*.dex' -d "$tmp"
  found=$(for d in "$tmp"/classes*.dex; do "$tools/dexdump" "$d" | grep "Class descriptor"; done | grep "'Landroid/" | grep -v "'Landroid/support/" || true)
  if [ -n "$found" ]; then echo "$found" | head; echo "::error::$apk bundles Android framework classes"; exit 1; fi
done
echo "Both APKs passed."
