#!/usr/bin/env bash
# Installs the latest built app on a connected, unlocked iPhone using xtool's
# free-provisioning device flow. Free profiles expire after about 7 days; rerun
# this script to reinstall and renew the profile. Data stays in the app's
# sandbox across reinstalls with the same bundle ID.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
CONFIGURATION="${1:-debug}"

"$SCRIPT_DIR/build.sh" "$CONFIGURATION"
cd "$IOS_DIR"
echo "==> xtool dev run --configuration $CONFIGURATION"
xtool dev run --configuration "$CONFIGURATION"
