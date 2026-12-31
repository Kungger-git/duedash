#!/usr/bin/env bash
# Builds the DueDash iOS app with xtool: ./scripts/build.sh [debug|release]
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
CONFIGURATION="${1:-debug}"

"$SCRIPT_DIR/build-core.sh"
cd "$IOS_DIR"
echo "==> xtool dev build --configuration $CONFIGURATION"
xtool dev build --configuration "$CONFIGURATION"
echo "==> Built $IOS_DIR/xtool/DueDash.app"
