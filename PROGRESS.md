# DueDash progress

## Done

- **M0 — toolchain and repository skeleton.** Verified current stable versions against Google Maven, Maven Central and crates.io on 2026-12-29:
  - AGP 9.5.3 (built-in Kotlin), Kotlin Compose plugin 2.5.0, Gradle 9.9.4, JDK 17, compile/target SDK 37.1/37, minSdk 31, NDK 28.2.13676358, build-tools 36.0.0.
  - Compose BOM 2026.12.00, activity 1.13.1, core-ktx 1.20.0, lifecycle 2.11.1, DataStore 1.3.0, WorkManager 2.12.0, Glance 1.2.0, Biometric 1.4.0, coroutines 1.11.0, JNA 5.19.1, Robolectric 4.18.1.
  - Rust: uniffi 0.33.0, rusqlite 0.44.0 (bundled SQLite), time 0.3.55, uuid 1.30.0, csv 1.4, serde/serde_json 1, thiserror 2, proptest 1.12.0.
- Empty Compose app compiles without the INTERNET permission. Gradle `test lint assembleDebug` succeeds.

- **M1 — pure Rust domain (done):** `CivilDate` calendar math with strict ISO parsing and US `M/D/YYYY` CSV dates, PHP money parsing/formatting with `₱1,234.56`, sensitive-digit masking (runs of 8+ digits with spaces become `••` + last 4), item validation/defaults/suggestions/zero-rollover, pure home view with sections, stable ordering, type filters, totals and row presentation models.
- **M2 — pure transitions and SQLite store (done):** atomic full/partial payments, installment increment/archive, anchored monthly/yearly clamping, weekly advance, amount modes (Fixed/Estimate/Statement), undo restoring every field, soft delete/undelete, payment history with latest-only undo, migration v0→v1 with `PRAGMA user_version`, revision CAS, idempotent command log, single-transaction commits, and the app-scoped `DueDash` session with optimistic `submit`/`commit`/`discard`/`refresh`, conflict rollback and date quick chips.
  - Tests: 76 Rust unit tests + 5 proptest properties (totals equal active sums, full payments advance monotonically, undo restores state, amount round-trips, payment bounds).

- **M3 — CSV import/export and backup/restore (done):**
  - CSV preview/commit keeps row order and reports malformed rows with 1-based row numbers; accepts optional header, `₱`/comma amounts, strict `M/D/YYYY`, types, and `(paid/total)` suffixes; masks 8+ digit runs before preview/storage; appends every valid row without dedupe in one transaction; import does not change last-used type.
  - CSV export writes `Name,Amount,Due Date,Type` with `(paid/total)` suffixes, plain editable amounts, `M/D/YYYY` dates; excludes soft-deleted items and round-trips names/amounts/dates/types/installments.
  - Backup is versioned (`duedash-backup` v1) pretty JSON with SHA-256 checksum over the canonical payload; includes live items, payments (oldest first, including undo snapshots/undone flags) and app preferences; excludes soft-deleted items/payments and device-local theme/biometric settings. Restore validates format/version/checksum/fields/references, then replaces items/payments/commands/preferences in one immediate transaction; stale restored payment command IDs conflict rather than replay. `preview_backup_restore` exposes counts for the confirmation sheet.
  - Session methods `preview_import`, `commit_import`, `export_csv`, `export_backup`, `restore_backup` reject import/restore while an optimistic change is pending.

- **M4 — UniFFI bridge + Gradle native build (done):**
  - Gradle tasks `cargoHostDebug`, `uniffiBindings`, `cargoAndroidRelease`; compile*Kotlin depend on bindings, merge*JniLibFolders depends on Android `.so`s; host `Test` tasks point `uniffi.component.duedash_core.libraryOverride`/`jna.library.path` at `target/debug/libduedash_core.so`.
  - Release `.so`s for `arm64-v8a` and `x86_64` are stripped but keep exported FFI symbols; bindings generate from the unstripped host debug cdylib (library-mode metadata needs `.symtab`).
  - Renamed `CoreError` detail field from `message` to `detail` because UniFFI's Kotlin error subclasses otherwise conflict with `Throwable.message`.
  - `app/lint.xml` ignores `NewApi` only under `build/generated/uniffi/**` (UniFFI probes `java.lang.ref.Cleaner` reflectively and falls back on API < 33).
  - `CoreBridgeTest` runs a real `DueDash` session through JNA on the host: add, optimistic refresh vs authoritative history, pay + undo offer, validation error, PHP formatting, CSV/backup exports.

- **M5 — app shell, theme, home screen, history, settings (done):**
  - `DueDashApp`/`AppContainer` own one SQLite-backed `DueDashRepository` (injectable clock → Rust `today`, serialized on one IO lane) and DataStore `SettingsRepository` (`ThemeMode.DARK` default, Light, System only from Settings; never in backups). `MainActivity` is edge-to-edge and flips system-bar appearance with the resolved theme.
  - `DueDashRoot` holds the three screens (Home, Payment history, Settings) with `BackHandler`; the header `Light`/`Dark` text button stores the explicit opposite mode.
  - Home: sticky totals card that shrinks to a compact row once the list scrolls (Outstanding/Overdue/Next 7 days), filter chips All/Credit/Bill/Loan updating list and totals, sectioned `LazyColumn` with stable keys, collapsed Completed section, swipe right = Pay, swipe left = Delete, one-tap Pay, inline disclosure (actions, repeat/mode explanations, per-item payments with Undo), 6-second Undo snackbar, optimistic predicted view with rollback + message on failure, and first-run/filter-empty states (`Import from sheet` hook reserved for M7).
  - Payment history lists every payment newest first and offers Undo only where the core's `canUndo` is true.
  - Theme: obsidian dark default and warm-paper light palettes, gold accent only on actions, red only for overdue, Credit/Bill/Loan badges use colour + text, 1 dp borders, ≥48 dp targets, TalkBack descriptions on Pay/theme/back.
- **M6 — Add/Edit/Partial payment sheets (done):**
  - Keyboard-safe modal bottom sheets with Save above the keyboard; validation/conflict messages render inside the open sheet (`formError`) so the snackbar is never hidden behind the modal.
  - Add: name → suggested type/repeat via core `suggest` (first-ever type Bill, then last-used from SQLite preferences), numeric keypad on amount, due date with Material date picker (selection applies immediately, no extra Save) and quick chips (+1 month, +1 week, anchor day via core `quick_date`), type/repeat/mode toggle immediately (no Save), installments hidden behind `Add installments` and defaulting amount mode to Fixed.
  - Edit: opens with the old amount selected in the amount field, applies a minimal `ItemPatch` so untouched estimate flags/fields keep their meaning; edit/partial/delete also available from the row disclosure.
  - Partial payment: long-press Pay (accessibility custom action + disclosure button as alternatives), opens with outstanding amount selected; paying less reduces the current balance on the same due date, paying the full amount settles normally (core rule).
  - New pure UniFFI helpers so Kotlin does no business math: `default_amount_mode_for`, `anchor_day_for`, `format_date_long`, `amount_mode_hint`.
  - Host UI tests against the real Rust core via Robolectric (temp SQLite DB, fixed clock): empty state/totals, pay + Undo snackbar, add sheet + validation inside sheet + quick date chips + suggestions/installments default, edit amount selection/save, partial payment via long-press, disclosure delete + Undo, filters, theme toggle persistence + settings, history latest-only Undo.

- **M7 — import / export / backup UI (done):**
  - Settings gains a Data section: Import from sheet (CSV), Export CSV, Back up to file, Restore from backup; the home empty-state “Import from sheet” button opens the same CSV picker.
  - SAF document pickers are created in `DueDashRoot` (`OpenDocument` for CSV/JSON, `CreateDocument` with suggested `duedash-YYYY-MM-DD.csv` / `duedash-backup-YYYY-MM-DD.json` names). Bytes move UTF-8 only in `data/Documents.kt` on `Dispatchers.IO`; every parse/format/checksum rule stays in Rust.
  - CSV import: chosen file is previewed (never written) in a bottom sheet showing valid/invalid counts, each row with number, masked name, amount, due date, type, installments, and either `Ready` or `Skipped` plus the core's row error. Confirm button reads `Import N item(s)`, is disabled when nothing is valid, and commits valid rows in file order (append, no dedupe). The result (including skipped-row count) is shown in an app-level snackbar above any screen; preview/commit errors stay inside the sheet.
  - CSV export writes the core's sheet CSV (`Name,Amount,Due Date,Type`, `(paid/total)` suffix) to the chosen document; backup export writes the checksummed JSON to the chosen document.
  - Restore reads and validates the file through `preview_backup_restore`; invalid files never open a sheet and report the core's message as an app-level notice. Valid files open a confirmation sheet with item/payment/completed counts and a replace warning; only `Restore` calls `restore_backup`, then resets draft/detail state and refreshes the list. Theme/device settings are untouched (device-local DataStore).
  - `DataFlowTest` (Robolectric, real core): preview counts + masked card row + disabled confirm when only malformed rows + commit appends valid rows/skips malformed and updates totals + notice; restore preview counts, no change before confirm, confirmation replaces items/payments and shows restored due date, invalid file rejected without sheet; Settings data rows invoke all four callbacks.
- **M8 — notifications + widget (done):**
  - Rust core owns the reminder/widget projection: `agenda_entries` (active positive-balance dues sorted by due date then name, limit for the widget) and `reminder_events` (3-days-before + due-day triggers with titles and amount/hidden bodies). Exposed as `DueDash.agenda(today, limit)` and `DueDash.reminder_events(today)`; unit tests cover ordering, limit, exclusions (archived/deleted/zero/overdue) and trigger dates.
  - `ReminderScheduler` keeps one `AlarmManager` alarm for the next 09:00 trigger (exact when the OS permits it, otherwise `setAndAllowWhileIdle`), advancing after each fire. `ReminderReceiver` posts that day's reminders, `ReminderBootReceiver` rebuilds alarms/widgets on boot, clock/timezone change and package replace (`RECEIVE_BOOT_COMPLETED`).
  - Notifications use the `due_reminders` channel with stable item IDs: reminder notification has **Mark paid** (UUID command ID so double taps are idempotent); after paying it is replaced by a paid notification with **Undo** which restores the item via the core. `POST_NOTIFICATIONS` is declared and requested once on Android 13+, with a Settings row to request it again or open system notification settings. `CommitOutcome` now also exposes the created/replayed `payment_id`.
  - Glance widget (`DueDashWidget` + receiver + provider XML) shows the next 3 dues with status, amount and a one-tap **Pay** action keyed by item revision (idempotent double-tap) and opens the app on tap. `RefreshCoordinator` refreshes alarms, cancels stale reminder notifications (item deleted/paid/edited) and updates all widgets after every app commit, import/restore, notification/widget action and boot.
  - Device-local `appLockEnabled` flag (off by default) is read by widget/notifications to hide peso amounts; M9 will add the Settings toggle and biometric gate. No `INTERNET` permission.
  - Background tests: `BackgroundActionsTest` (3) covers agenda/reminder projection, scheduler next-trigger selection, idempotent Mark paid, Undo restore, hidden widget rows; `BackgroundAndroidTest` (4, Robolectric) covers manifest permissions/receivers, 09:00 alarm + boot reschedule, reminder notification → Mark paid → paid/Undo notification with hidden amount, and widget Pay idempotency + reminder cancellation.

## Next

- **M9 — biometric lock:** off-by-default lock toggle in Settings (device-local DataStore, already backed by `SettingsRepository.appLockEnabled`), `BiometricPrompt` gate on app entry/resume, hide amounts in widget/notifications when enabled (wired in M8), plus release/QA preparation.
- **M10 — tests/docs/release:** Compose Robolectric acceptance tests counting taps in dark + light themes, signed release script (never commit keys), README with Arch setup + adb install, V1.1 design doc, finalize `PROGRESS.md`.

## Decisions

- Optimistic views are computed by Rust with the same transition used for commit; Kotlin never re-implements business rules.
- SQLite is the only store; Rust owns migrations, snapshots and transactions.
- Backups are logical JSON bytes generated/validated by Rust; Android only chooses the SAF file.
- App ID `com.duedash.app`; dark theme default; PHP/English v1.

## Verification log

- 2026-12-29 M0: `cargo test --workspace` pass; `cargo clippy --workspace --all-targets -- -D warnings` pass (unused-dependency warnings only in M0 skeleton; `csv` remains unused until M3); `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL.
- 2026-12-29 M1+M2: `cargo fmt --all`; `cargo test --workspace` pass (76 unit + 5 proptest); `cargo clippy --workspace --all-targets -- -D warnings` pass (only the `csv` unused-dependency manifest warning remains, planned for M3).
- 2026-12-29 M3: `cargo fmt --all`; `cargo test --workspace` pass (99 unit + 5 proptest); `cargo clippy --workspace --all-targets -- -D warnings` pass; `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL (16 s). Added `sha2 0.11.3`.
- 2026-12-29 M4: `cargo test --workspace` pass (99 + 5); `cargo clippy --workspace --all-targets -- -D warnings` pass; `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL including `CoreBridgeTest`; debug APK contains `libduedash_core.so` + `libjnidispatch.so` for `arm64-v8a` and `x86_64`; `aapt2 dump permissions` shows no `INTERNET` (dependency-merged permissions only: biometric, wake lock, network state, boot, foreground service).
- 2026-12-29 M5+M6: `cargo fmt --all`; `cargo test --workspace` pass (99 unit + 5 proptest); `cargo clippy --workspace --all-targets -- -D warnings` pass; `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL (1 m 35 s). Kotlin host tests: `CoreBridgeTest` + 10 Robolectric Compose tests in `HomeScreenTest` + 2 in `DueDashRootTest` (real Rust core through JNA, temp SQLite, fixed clock).
- 2026-12-29 M7: `cargo test --workspace` pass (99 unit + 5 proptest); `cargo clippy --workspace --all-targets -- -D warnings` pass; `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL (1 m 44 s). Kotlin host tests: `CoreBridgeTest` (1) + Robolectric Compose tests `HomeScreenTest` (10), `DueDashRootTest` (2), `DataFlowTest` (4) = 17 tests, 0 failures.
- 2026-12-29 M8: `cargo fmt --all`; `cargo test --workspace` pass (101 unit + 5 proptest); `cargo clippy --workspace --all-targets -- -D warnings` pass; `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL (1 m 53 s). Kotlin host tests: `CoreBridgeTest` (1) + `HomeScreenTest` (10) + `DueDashRootTest` (2) + `DataFlowTest` (4) + `BackgroundActionsTest` (3) + `BackgroundAndroidTest` (4) = 24 tests, 0 failures. APK permissions check: `POST_NOTIFICATIONS` + `RECEIVE_BOOT_COMPLETED` present, no `INTERNET`; manifest contains reminder/action/boot/widget receivers.
- Toolchain used: `~/.local/share/wol-toolchain/jdk17` and `~/.local/share/wol-toolchain/android-sdk` (no system JDK/SDK).
