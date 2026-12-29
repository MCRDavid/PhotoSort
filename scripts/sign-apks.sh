#!/usr/bin/env bash
# Signs both apps with the project key. Makes photosort-app-<name>.apk and photosort-updater-<name>.apk.
# Usage: scripts/sign-apks.sh <photosort.apk> <updater.apk> <name>
# Needs SIGNING_KEYSTORE_BASE64 and SIGNING_KEYSTORE_PASSWORD. The key alias must be "photosort".
set -euo pipefail
: "${SIGNING_KEYSTORE_BASE64:?No signing key. See docs/RELEASING.md}" "${SIGNING_KEYSTORE_PASSWORD:?No password. See docs/RELEASING.md}"
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
dir=$(mktemp -d); trap 'rm -rf "$dir"' EXIT
(umask 077; echo "$SIGNING_KEYSTORE_BASE64" | base64 -d > "$dir/key")
sign() {
  "$tools/zipalign" -P 16 -f 4 "$1" "$dir/aligned.apk"
  "$tools/apksigner" sign --ks "$dir/key" --ks-key-alias photosort --ks-pass env:SIGNING_KEYSTORE_PASSWORD \
    --v4-signing-enabled false --out "$2" "$dir/aligned.apk"
  "$tools/apksigner" verify --print-certs "$2" | grep "SHA-256"
  sha256sum "$2"
}
sign "$1" "photosort-app-$3.apk"
sign "$2" "photosort-updater-$3.apk"
