#!/usr/bin/env bash
# Full milestone gate: core tests, lints, Android unit/UI tests, lint and debug APK.
set -euo pipefail
cd "$(dirname "$0")/.."
# shellcheck source=env.sh
source scripts/env.sh

echo "==> cargo test"
cargo test --workspace
echo "==> cargo clippy"
cargo clippy --workspace --all-targets -- -D warnings
echo "==> Gradle test lint assembleDebug"
./gradlew --no-daemon test lint assembleDebug --console=plain "$@"
