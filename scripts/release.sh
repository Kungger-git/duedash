#!/usr/bin/env bash
# Builds, verifies and stages a signed release APK.
# Signing material is read from environment variables or a gitignored
# keystore.properties in the repo root; never commit keys or passwords.
set -euo pipefail
cd "$(dirname "$0")/.."
# shellcheck source=env.sh
source scripts/env.sh

if [[ -z "${DUEDASH_KEYSTORE:-}" && ! -f keystore.properties ]]; then
    cat >&2 <<'MSG'
error: release signing is not configured.

Provide signing values through environment variables:
  DUEDASH_KEYSTORE           path to the .jks/.keystore
  DUEDASH_KEYSTORE_PASSWORD  keystore password
  DUEDASH_KEY_ALIAS          key alias
  DUEDASH_KEY_PASSWORD       key password

or create a gitignored keystore.properties in the repo root:
  storeFile=/path/to/duedash-release.jks
  storePassword=...
  keyAlias=duedash
  keyPassword=...
See README.md "Signed release" for generating a keystore.
MSG
    exit 1
fi

echo "==> Building signed release APK"
./gradlew --no-daemon :app:assembleRelease --console=plain "$@"

apk="app/build/outputs/apk/release/app-release.apk"
if [[ ! -f "$apk" ]]; then
    echo "error: signed release APK was not produced at $apk" >&2
    echo "Check the signing configuration (Gradle falls back to an unsigned APK when it is incomplete)." >&2
    exit 1
fi

echo "==> Verifying signature"
apksigner verify --verbose --print-certs "$apk"

echo "==> Checking permissions (offline: no INTERNET)"
perms="$(aapt2 dump permissions "$apk")"
if grep -q 'android.permission.INTERNET' <<<"$perms"; then
    echo "error: release APK unexpectedly requests INTERNET" >&2
    exit 1
fi
echo "$perms"

version="$(aapt2 dump badging "$apk" | sed -n "s/^package: name='[^']*' versionCode='[^']*' versionName='\([^']*\)'.*/\1/p" | head -n 1)"
mkdir -p dist
out="dist/duedash-${version:-release}.apk"
cp -f "$apk" "$out"
sha256sum "$out"
echo "Signed release APK staged at: $out"
