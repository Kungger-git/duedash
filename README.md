# DueDash

DueDash is an offline due-payment tracker for **Android and iPhone** that
replaces a hand-edited Google Sheet. Both apps share the same Rust core and
track Credit, Bill and Loan items with due dates, repeat rules, installments
and partial payments; remind you 3 days before and on the due day; and keep
everything on the phone.

- **Offline by design:** no accounts, analytics or network calls. The Android
  APK does **not** request `INTERNET`, and the iOS app makes no network
  requests.
- **Fast daily use:** one tap (or swipe right) to mark paid, one-tap Undo,
  in-place amount and due-date editing, partial payments via row actions.
- **Sheet-friendly:** the same CSV import/export format as the original sheet
  and versioned, checksummed JSON backup/restore through the system file
  picker on both platforms (files are interchangeable).
- **Reminders and privacy:** local 09:00 reminders with Mark paid/Undo actions
  and an optional biometric app lock that hides amounts in notifications
  (Face ID / Touch ID on iOS, fingerprint/face on Android). Android also has a
  Glance widget showing the next 3 dues with Pay.
- **iOS free-account note:** the WidgetKit extension and App Groups are
  intentionally omitted because iOS widgets require a paid developer account.
  Everything else is in the iPhone app; storage stays behind one location
  abstraction so a future paid-account widget can reuse it.
- **PHP money:** centavos stored as integers and shown as `₱1,234.56`.

## Demo

| Mark paid + Undo (dark) | Add an item (light) |
| :---: | :---: |
| <img src="docs/media/pay-undo-dark.gif" width="340" alt="Tapping Pay on a bill, seeing totals update, and tapping Undo to restore it"> | <img src="docs/media/add-item-light.gif" width="340" alt="Switching to light theme and adding a bill with the numeric keypad"> |

## Architecture

```
financial-manager/
├── crates/duedash-core/         Rust core: all business rules + SQLite (rusqlite bundled)
├── crates/duedash-core-cdylib/  cdylib wrapper (libduedash_core.so) for Android/host
├── crates/duedash-core-ios/     staticlib wrapper (libduedash_core.a) for iOS
├── app/                         Android app: Jetpack Compose UI, widgets, notifications
├── ios/                         Native SwiftUI iOS app (SwiftPM + xtool)
├── scripts/                     env.sh, check.sh, release.sh
├── docs/V1.1-design.md          Planned V1.1: payday, monthly, loan payoff, calendar
└── PROGRESS.md                  Milestone log and verification results
```

### Rust core (`crates/duedash-core`)

Everything that decides or computes something lives in Rust and is exposed to
Kotlin and Swift through **UniFFI**. `duedash-core` stays a plain library;
`duedash-core-cdylib` builds the Android/host shared library and
`duedash-core-ios` builds the iOS static library:

- **Dates and money:** `CivilDate` calendar math, strict `M/D/YYYY` import
  dates, short-month anchor clamping (31 Jan → 28/29 Feb → 31 Mar), yearly
  29 Feb handling, and PHP parsing/formatting in `i64` centavos.
- **Items and views:** validation, defaults, suggestions, zero-amount
  rollover, sectioning (Overdue / Due in 7 days / Later / Nothing due /
  Completed), ordering, filters and totals in `model.rs`, `view.rs`.
- **Transitions:** atomic full/partial payments, installment increment and
  archive, anchored repeat advancement, amount modes (Fixed/Estimate/
  Statement), undo restoring a full pre-payment snapshot, soft delete/undelete,
  revision CAS and idempotent command IDs in `transition.rs`, `command.rs`.
- **Session (`DueDash`):** optimistic `submit` predicts with the same pure
  transition used by `commit`, then `commit`/`discard`/`refresh`. Kotlin never
  re-implements rules and passes the local `today` into the core.
- **Storage:** SQLite schema v1 via `rusqlite` (bundled SQLite), WAL, 5 s busy
  timeout, `PRAGMA user_version` migrations inside an `IMMEDIATE` transaction.
- **Data portability:** CSV import preview/commit with malformed-row reporting
  and sensitive-digit masking, sheet CSV export, versioned
  `duedash-backup` v1 JSON with SHA-256 checksum over canonical payload and
  fully validated transactional restore.
- **Background projections:** widget agenda (next 3 active dues) and reminder
  events (3 days before + due day) with prebuilt visible/hidden-amount text.

### Android app (`app/`)

Kotlin is a thin, testable shell over the core:

- **UI:** Jetpack Compose Material 3, dark default with one-tap light toggle
  and System option in Settings, sticky shrinking totals header, filter chips,
  `LazyColumn` with stable keys, bottom-sheet forms with the numeric keypad
  and Save above the keyboard, inline row disclosure for history/mode/repeat,
  and TalkBack labels with ≥48 dp targets.
- **State:** `HomeViewModel` serializes core operations, paints the optimistic
  predicted view, rolls back on failure with a message, and offers 6-second
  Undo snackbars. `DueDashRepository` owns one SQLite session on a single IO
  lane; `SettingsRepository` stores device-local theme/app-lock preferences in
  DataStore.
- **Files:** SAF document pickers in `DueDashRoot`; bytes move as UTF-8 in
  `data/Documents.kt`; parsing/formatting stays in Rust.
- **Background:** one `AlarmManager` chain for 09:00 reminders, notification
  actions (`Mark paid`, `Undo`) running short-lived core sessions with
  idempotent command IDs, a Glance widget with revision-keyed Pay, and boot /
  time-change rescheduling.
- **Security:** optional biometric lock (`androidx.biometric`, off by default),
  with a `BiometricRunner` seam for tests. When enabled, amounts are hidden in
  notifications and the widget immediately.
- **Build wiring:** Gradle tasks `cargoHostDebug`, `uniffiBindings`, and
  `cargoAndroidRelease`; Kotlin bindings are generated from the host debug
  cdylib, and `arm64-v8a` + `x86_64` `.so` files are cross-compiled with
  `cargo-ndk` and packaged into the APK.

### iOS app (`ios/`)

Native SwiftUI app for iOS 17+ built as a SwiftPM package with **xtool**,
linking the same Rust core through UniFFI static bindings. It mirrors the
Android app's behaviour and copy:

- **UI:** Home with collapsible totals, type filters, sections, row swipe
  actions (right Pay, left Delete), custom row action menu and sub-panels,
  full-screen item details with Overview/History tabs, 6-second Undo toast
  with restored-row highlight, History with Payments/Recently deleted tabs,
  Search command palette, Settings (themes, five logo concepts, reminders,
  security, data), and custom sheet overlays for add/edit/partial pay, CSV
  import preview and backup restore preview.
- **State:** `AppModel` is a thin `@MainActor` SwiftUI mirror of the Android
  `HomeViewModel`; all validation, optimistic predictions, commits, rollback,
  date math and totals stay in Rust. `AppEnvironment` wires one model,
  settings store and lock controller at launch.
- **Storage:** `AppStorageLocations` is the single path abstraction. On the
  free build it uses `Application Support/DueDash/duedash.db` (SQLite via Rust)
  and a separate `settings.json` for theme, logo and app-lock preferences;
  `settings.json` is never included in Rust backups. No App Group or widget
  extension is required.
- **Reminders:** `UNUserNotificationCenter` local calendar notifications fire
  at 09:00 local for the nearest 3-days-before and due-day events, capped at
  64 pending requests and replenished on launch/actions. Reminder and paid
  notifications use foreground Mark paid/Undo actions; a cold-launch action
  inbox queues actions until the model is ready. Confirmation notifications
  hide amounts when app lock is on, and stale pending/delivered reminders are
  cleared after payments, edits, deletes or app-lock changes.
- **Lock:** `LocalAuthentication` Face ID / Touch ID gate; locks on
  background/inactive and prompts again on foreground. The lock view replaces
  all app content so payment data is not composed behind it.
- **Files:** SwiftUI `.fileImporter`/`.fileExporter` move UTF-8 CSV/JSON text
  only, with the same filenames (`duedash-YYYY-MM-DD.csv`,
  `duedash-backup-YYYY-MM-DD.json`) and Rust validation/checksums.
- **Debug QA:** `--qa-self-check` launches a debug-only self-check screen that
  runs core and model flows against an isolated temporary database (add,
  partial/full pay, undo, delete/restore, search, CSV, backup/restore,
  reminders, settings persistence, bundled logos) and prints `[QA]` lines.
  `--qa-reset` clears the real local database/settings before launch (debug
  only). See the iOS install section below.
- **Generated files:** `ios/Sources/DueDashCore/DueDashCore.swift`, the C FFI
  header, and `ios/vendor/libduedash_core.a` are gitignored and rebuilt by
  `ios/scripts/build-core.sh` (called by the build/check scripts).

## Arch Linux setup

DueDash targets `minSdk 31` (Android 12) and compiles against SDK 37.1. The
local development toolchain used for this repository is:

- JDK 17 (Temurin 17)
- Android SDK platform `android-37.1`, build-tools `36.0.0`, platform-tools,
  NDK `28.2.13676358`
- Rust 1.100.0 with targets `aarch64-linux-android`, `x86_64-linux-android`,
  and `x86_64-unknown-linux-gnu`, plus `cargo-ndk` 4.1.2
- Gradle 9.9.4 (via wrapper), AGP 9.5.3, Kotlin 2.5.0

### 1. System packages (Arch)

```bash
sudo pacman -S --needed base-devel clang cmake ninja git unzip zip \
    android-tools rustup
# JDK 17 is in the official repos:
sudo pacman -S --needed jdk17-openjdk
```

If you prefer the toolchain layout this repo was developed with, install the
JDK and Android SDK under `~/.local/share/wol-toolchain/jdk17` and
`~/.local/share/wol-toolchain/android-sdk` (or `~/Android/Sdk`); `scripts/env.sh`
discovers either location. You can also point `JAVA_HOME` and `ANDROID_HOME`
at any existing installations.

### 2. Rust toolchain and Android targets

```bash
rustup default stable          # 1.100.0 or newer
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --version 4.1.2
```

### 3. Android SDK packages

Install the SDK command-line tools (or use Android Studio) and then:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"   # or your SDK path
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
    "platform-tools" "platforms;android-37.1" \
    "build-tools;36.0.0" "ndk;28.2.13676358"
```

### 4. Load the environment

```bash
source scripts/env.sh
```

`scripts/env.sh` resolves `JAVA_HOME`, `ANDROID_HOME`/`ANDROID_SDK_ROOT` and
adds JDK, platform-tools, build-tools 36.0.0 and `~/.cargo/bin` to `PATH`. Run
it (or use your own equivalents) in every shell before Cargo/Gradle commands.

## Build and test

```bash
source scripts/env.sh

# Rust: unit tests, property tests, fmt/clippy
cargo fmt --all
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings

# Android: host tests (real Rust core via JNA + Robolectric), lint, debug APK
./gradlew --no-daemon test lint assembleDebug

# Full Android + Rust gate (all of the above, minus fmt)
scripts/check.sh

# iOS: cross-build Rust core + UniFFI Swift bindings + debug app bundle
cd ios
./scripts/check.sh
```

The host test suite uses the real Rust core through JNA against a temporary
SQLite database with a fixed clock. It includes Rust unit/property tests and
Robolectric Compose tests for the home screen, add/edit/partial sheets, CSV
import/export, backup/restore, reminders, widget, background actions, biometric
lock, and the acceptance tap-count rows driven in both dark and light themes.

The debug APK is written to:

```
app/build/outputs/apk/debug/app-debug.apk
```

Debug builds use application ID `com.duedash.app.debug`; release builds use
`com.duedash.app`.

## iOS setup, build and free-provisioning install

The iOS build was developed on Linux with **xtool 1.27.0**, **Swift 6.4.4**
and the slim Darwin SDK. The scripts resolve paths relative to the repository;
`ios/scripts/build-core.sh` honors `DARWIN_IOS_SDK`, `IOS_CLANG` and
`IOS_LLVM_AR` if the SDK/tools live elsewhere.

### 1. Prerequisites

```bash
# Once per Linux machine: xtool + Darwin SDK + Apple ID login
xtool setup              # or: xtool auth login && xtool sdk install <Xcode.xip> --slim
xtool sdk status
xtool auth status
xtool ds teams           # should list the free provisioning team
rustup target add aarch64-apple-ios
```

- xtool uses a free Apple Developer account (the build has no paid
  entitlements). Sign in with an Apple ID that can use free provisioning.
- `clang` and `llvm-ar` are needed for the Rust iOS cross-build; the shared
  library build uses the SDK sysroot from `DARWIN_IOS_SDK` (default:
  `~/.swiftpm/swift-sdks/darwin.artifactbundle/.../iPhoneOS.sdk`).
- On the iPhone (iOS 17+): connect by USB, unlock it, trust the computer, and
  enable **Settings → Privacy & Security → Developer Mode** if prompted
  (restart when asked). Keep the phone unlocked while installing and accept
  the **Trust Developer Certificate** prompt under **Settings → General →
  VPN & Device Management** on first install if iOS asks.

### 2. Build and verify on the host

```bash
cd ios
./scripts/check.sh            # Rust core for aarch64-apple-ios + Swift bindings + debug .app
./scripts/build.sh release    # optional release-configuration .app

# Check the built bundle:
python3 -c 'import plistlib; print(plistlib.load(open("xtool/DueDash.app/Info.plist", "rb")))'
```

The built app is `ios/xtool/DueDash.app`; its resource bundle contains all ten
logo PNGs and the Info.plist has `NSFaceIDUsageDescription`.

### 3. Install / launch on the iPhone (free provisioning)

With the phone connected, unlocked and visible in `xtool devices`:

```bash
cd ios
./scripts/install.sh                 # debug build + free-provisioning install + launch
# or: ./scripts/install.sh release
```

`install.sh` runs `xtool dev run`, which signs the app with a free
provisioning profile and installs it. Free provisioning prefixes the installed
bundle identifier with the team ID, e.g. `XTL-344UUV8HJJ.com.duedash.app`; the
unprefixed `com.duedash.app` is used for paid/signed builds. If `xtool devices`
sees nothing, check the cable/unlock state, that Developer Mode is enabled,
and that `usbmuxd` is running. If `xtool dev run` stops after installing
without opening the app, launch it from the Home Screen (accept the developer
trust prompt if asked) or use the `pymobiledevice3` commands below.

**Free profile renewal (~7 days):** free provisioning profiles expire after
about a week, after which the app stops launching until reinstalled. Before or
when that happens, reconnect/unlock the iPhone and rerun:

```bash
cd ios
./scripts/install.sh
```

Reinstalling with the same bundle ID keeps the app's sandbox data (SQLite
database and `settings.json`). If you delete the app, erase the phone, or
change the bundle ID, that local data is lost; export a JSON backup from
Settings first. There is no iOS widget in this build: WidgetKit extensions
need a paid account and App Group entitlements.

### 4. Debug self-check and manual QA on device

On iOS 17+ the device's personalized Developer Disk Image must be mounted for
debug launches; `pymobiledevice3` handles this on Linux:

```bash
# One-time: install pymobiledevice3 in a venv (after installing the app)
python3 -m venv /tmp/pymd3 && /tmp/pymd3/bin/pip install pymobiledevice3
/tmp/pymd3/bin/pymobiledevice3 mounter auto-mount

# Find the free-provisioning bundle ID, e.g. XTL-344UUV8HJJ.com.duedash.app
/tmp/pymd3/bin/pymobiledevice3 apps list | grep duedash

# Show the in-app QA report (debug build; bundle ID may be team-prefixed):
/tmp/pymd3/bin/pymobiledevice3 developer dvt launch \
  'XTL-344UUV8HJJ.com.duedash.app --qa-self-check'

# Optional (debug only, destructive): wipe real local DB/settings before launch
/tmp/pymd3/bin/pymobiledevice3 developer dvt launch \
  'XTL-344UUV8HJJ.com.duedash.app --qa-reset'

# Take a device screenshot while the report is visible
/tmp/pymd3/bin/pymobiledevice3 developer dvt screenshot /tmp/ios-qa.png
```

`xtool launch` may report `DebugserverClient.Error.unknown` on newer iOS
versions; `pymobiledevice3 developer dvt launch` works instead once the DDI is
mounted. Pass all app launch arguments as one quoted string.

The self-check screen lists PASS/FAIL for core and app-model flows (13 checks
in the current build) and prints `[QA] ...` lines to standard output/NSLog; tap
**Open DueDash** to enter the real app. It uses an isolated temporary database
and does not touch the real storage or notification schedule.

Manual checks still needed on a device (Linux cannot automate iOS UI,
biometrics, permissions or file pickers): Face ID/Touch ID lock enable,
cancel/error/background relock, notification permission prompt and Settings
row, system file picker import/export/backup/restore, swipe/long-press
gestures, rotation, notification Mark paid/Undo actions, and 09:00 local
reminder delivery.

## Install on a phone with adb

1. On the phone, enable **Developer options → USB debugging** (and wireless
   debugging for `adb pair`/`adb connect`).
2. Connect by USB or pair wirelessly, then confirm the device is visible:

   ```bash
   source scripts/env.sh
   adb devices
   ```

3. Install the debug build (or the signed release build):

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   # after scripts/release.sh:
   adb install -r dist/duedash-<version>.apk
   ```

4. Launch:

   ```bash
   adb shell am start -n com.duedash.app.debug/com.duedash.app.MainActivity
   # release:
   adb shell am start -n com.duedash.app/com.duedash.app.MainActivity
   ```

Notes for on-device checks:

- Android 13+ asks for notification permission once; Settings → **Reminders &
  widget** re-requests it or opens system notification settings.
- Reminders are posted at 09:00 local time. Exact delivery is used when the
  system permits exact alarms; otherwise Android may defer them slightly.
- Add the **DueDash** widget from the launcher's widget picker.
- Biometric lock is off by default: Settings → **Security → App lock**.

## Signed release

Signing is configured by environment variables or a gitignored
`keystore.properties`; **never commit keys or passwords** (both are ignored by
`.gitignore`, along with `dist/`).

### 1. Generate a release keystore (once)

Keep it outside the repository, for example in `~/.config/duedash/`:

```bash
mkdir -p ~/.config/duedash
keytool -genkeypair -v \
    -keystore ~/.config/duedash/duedash-release.jks \
    -alias duedash \
    -keyalg RSA -keysize 4096 -validity 10000
chmod 600 ~/.config/duedash/duedash-release.jks
```

Back up the keystore and passwords safely: Android only accepts updates to an
installed app signed with the same key.

### 2. Provide signing values

Environment variables:

```bash
export DUEDASH_KEYSTORE="$HOME/.config/duedash/duedash-release.jks"
export DUEDASH_KEYSTORE_PASSWORD='...'
export DUEDASH_KEY_ALIAS=duedash
export DUEDASH_KEY_PASSWORD='...'
```

Or create `keystore.properties` in the repository root (gitignored):

```properties
storeFile=/home/you/.config/duedash/duedash-release.jks
storePassword=...
keyAlias=duedash
keyPassword=...
```

### 3. Build, verify and stage

```bash
source scripts/env.sh
scripts/release.sh
```

The script builds minified release APKs for `arm64-v8a` and `x86_64`, verifies
the signature with `apksigner`, asserts the APK does not request `INTERNET`,
and copies the result to `dist/duedash-<version>.apk` with its SHA-256.

## Data, backup and privacy

- On Android all data lives in the app's private SQLite database
  (`filesDir/duedash.db`); Android cloud backup is disabled in the manifest.
- On iOS all data lives in the app sandbox at
  `Application Support/DueDash/duedash.db`, with device-local
  `settings.json` alongside it (excluded from backups like Android's
  DataStore preferences).
- **CSV import/export** follows the sheet columns `Name, Amount, Due Date,
  Type` (optional header, `M/D/YYYY` dates, `₱`/comma amounts, `(paid/total)`
  installment suffixes). Import previews first, masks runs of 8+ digits (card
  and account-like numbers) before storage, reports malformed rows, and
  appends valid rows without silently deduplicating.
- **Backup/restore** uses a versioned `duedash-backup` v1 JSON file with a
  SHA-256 checksum. Restore validates the whole file before replacing data in
  one transaction; theme, logo and app-lock preferences stay device-local and
  are not included. The same CSV and backup files work across Android and iOS.
- Planned V1.1 features are described in [docs/V1.1-design.md](docs/V1.1-design.md).
