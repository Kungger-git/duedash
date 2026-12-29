# DueDash progress

## Done

- **M0 — toolchain and repository skeleton.** Verified current stable versions against Google Maven, Maven Central and crates.io on 2026-12-29:
  - AGP 9.5.3 (built-in Kotlin), Kotlin Compose plugin 2.5.0, Gradle 9.9.4, JDK 17, compile/target SDK 37.1/37, minSdk 31, NDK 28.2.13676358, build-tools 36.0.0.
  - Compose BOM 2026.12.00, activity 1.13.1, core-ktx 1.20.0, lifecycle 2.11.1, DataStore 1.3.0, WorkManager 2.12.0, Glance 1.2.0, Biometric 1.4.0, coroutines 1.11.0, JNA 5.19.1, Robolectric 4.18.1.
  - Rust: uniffi 0.33.0, rusqlite 0.44.0 (bundled SQLite), time 0.3.55, uuid 1.30.0, csv 1.4, serde/serde_json 1, thiserror 2, proptest 1.12.0.
- Empty Compose app compiles without the INTERNET permission. Gradle `test lint assembleDebug` succeeds.

## Next

- **M1 — pure Rust domain:** civil dates, money parsing/formatting, masking, items/amounts/dates, sorting, sections and totals, with tests written alongside.
- **M2 — pure transitions and SQLite store.**

## Decisions

- Optimistic views are computed by Rust with the same transition used for commit; Kotlin never re-implements business rules.
- SQLite is the only store; Rust owns migrations, snapshots and transactions.
- Backups are logical JSON bytes generated/validated by Rust; Android only chooses the SAF file.
- App ID `com.duedash.app`; dark theme default; PHP/English v1.

## Verification log

- 2026-12-29 M0: `cargo test --workspace` pass; `cargo clippy --workspace --all-targets -- -D warnings` pass (unused-dependency warnings only in M0 skeleton, all deps used from M1); `./gradlew --no-daemon test lint assembleDebug` BUILD SUCCESSFUL.
- Toolchain used: `~/.local/share/wol-toolchain/jdk17` and `~/.local/share/wol-toolchain/android-sdk` (no system JDK/SDK).
