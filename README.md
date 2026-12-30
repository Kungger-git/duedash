# DueDash

DueDash is an offline Android due-payment tracker that replaces a hand-edited
Google Sheet. It tracks Credit, Bill and Loan items with due dates, repeat
rules, installments and partial payments; reminds you 3 days before and on the
due day; and keeps everything on the phone.

- **Offline by design:** no accounts, analytics or network calls, and the APK
  does **not** request `INTERNET`.
- **Fast daily use:** one tap (or swipe right) to mark paid, one-tap Undo,
  in-place amount and due-date editing, partial payments on long-press.
- **Sheet-friendly:** CSV import/export compatible with the original sheet and
  versioned, checksummed JSON backup/restore through the system file picker.
- **Android extras:** 09:00 reminders with Mark paid/Undo actions, a Glance
  widget showing the next 3 dues with Pay, and an optional biometric app lock
  that hides amounts in notifications and the widget.
- **PHP money:** centavos stored as integers and shown as `₱1,234.56`.

## Demo

| Mark paid + Undo (dark) | Add an item (light) |
| :---: | :---: |
| <img src="docs/media/pay-undo-dark.gif" width="340" alt="Tapping Pay on a bill, seeing totals update, and tapping Undo to restore it"> | <img src="docs/media/add-item-light.gif" width="340" alt="Switching to light theme and adding a bill with the numeric keypad"> |

## Architecture

```
financial-manager/
├── crates/duedash-core/   Rust core: all business rules + SQLite (rusqlite bundled)
├── app/                   Android app: Jetpack Compose UI, widgets, notifications
├── scripts/               env.sh, check.sh, release.sh
├── docs/V1.1-design.md    Planned V1.1: payday, monthly, loan payoff, calendar
└── PROGRESS.md            Milestone log and verification results
```

### Rust core (`crates/duedash-core`)

Everything that decides or computes something lives in Rust and is exposed to
Kotlin through **UniFFI**:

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

# Full milestone gate (all of the above, minus fmt)
scripts/check.sh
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

- All data lives in the app's private SQLite database (`filesDir/duedash.db`);
  Android cloud backup is disabled in the manifest.
- **CSV import/export** follows the sheet columns `Name, Amount, Due Date,
  Type` (optional header, `M/D/YYYY` dates, `₱`/comma amounts, `(paid/total)`
  installment suffixes). Import previews first, masks runs of 8+ digits (card
  and account-like numbers) before storage, reports malformed rows, and
  appends valid rows without silently deduplicating.
- **Backup/restore** uses a versioned `duedash-backup` v1 JSON file with a
  SHA-256 checksum. Restore validates the whole file before replacing data in
  one transaction; theme and app-lock preferences stay device-local and are
  not included.
- Planned V1.1 features are described in [docs/V1.1-design.md](docs/V1.1-design.md).
