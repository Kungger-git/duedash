#!/usr/bin/env bash
# Cross-builds the shared Rust core for iOS and regenerates the UniFFI Swift
# bindings. Run from anywhere; all paths are resolved relative to this script.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT="$(cd "$IOS_DIR/.." && pwd)"
TARGET="aarch64-apple-ios"
SDK="${DARWIN_IOS_SDK:-$HOME/.swiftpm/swift-sdks/darwin.artifactbundle/Developer/Platforms/iPhoneOS.platform/Developer/SDKs/iPhoneOS.sdk}"
CLANG="${IOS_CLANG:-$(command -v clang)}"
LLVM_AR="${IOS_LLVM_AR:-$(command -v llvm-ar || true)}"
GENERATED="$IOS_DIR/.generated"

if [[ ! -d "$SDK" ]]; then
    echo "error: iOS SDK not found at $SDK" >&2
    echo "Install the xtool Darwin SDK or set DARWIN_IOS_SDK to an iPhoneOS.sdk directory." >&2
    exit 1
fi
if [[ -z "$LLVM_AR" || ! -x "$LLVM_AR" ]]; then
    echo "error: llvm-ar is required (set IOS_LLVM_AR)" >&2
    exit 1
fi
if ! rustup target list --installed | grep -qx "$TARGET"; then
    echo "error: Rust target $TARGET is missing. Run: rustup target add $TARGET" >&2
    exit 1
fi

mkdir -p "$GENERATED"
CC_WRAPPER="$GENERATED/ios-cc"
cat > "$CC_WRAPPER" <<EOF
#!/usr/bin/env bash
exec "$CLANG" -target arm64-apple-ios17.0 -isysroot "$SDK" "\$@"
EOF
chmod +x "$CC_WRAPPER"

cd "$ROOT"
echo "==> cargo build -p duedash-core-ios ($TARGET, release)"
TARGET_ENV="${TARGET//-/_}"
env \
    "CC_${TARGET_ENV}=$CC_WRAPPER" \
    "AR_${TARGET_ENV}=$LLVM_AR" \
    "CFLAGS_${TARGET_ENV}=-fPIC" \
    "SDKROOT=$SDK" \
    "IPHONEOS_DEPLOYMENT_TARGET=17.0" \
    cargo build -p duedash-core-ios --release --target "$TARGET"

STATIC_LIB="$ROOT/target/$TARGET/release/libduedash_core.a"
echo "==> uniffi-bindgen (swift)"
rm -rf "$GENERATED/bindings"
mkdir -p "$GENERATED/bindings"
cargo run -q -p duedash-core --features cli --bin uniffi-bindgen -- \
    generate --no-format --library "$STATIC_LIB" --language swift \
    --out-dir "$GENERATED/bindings"

mkdir -p "$IOS_DIR/Sources/DueDashCore" "$IOS_DIR/Sources/DueDashCoreFFI/include" "$IOS_DIR/vendor"
cp "$GENERATED/bindings/DueDashCore.swift" "$IOS_DIR/Sources/DueDashCore/DueDashCore.swift"
cp "$GENERATED/bindings/DueDashCoreFFI.h" "$IOS_DIR/Sources/DueDashCoreFFI/include/DueDashCoreFFI.h"
cp "$STATIC_LIB" "$IOS_DIR/vendor/libduedash_core.a"
echo "==> iOS core ready ($(du -h "$IOS_DIR/vendor/libduedash_core.a" | cut -f1))"
