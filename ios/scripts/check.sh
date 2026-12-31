#!/usr/bin/env bash
# Offline milestone gate for the iOS app: regenerates the Rust bridge and builds
# the debug app bundle with xtool. Device install/QA needs a connected iPhone.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
"$SCRIPT_DIR/build.sh" debug
