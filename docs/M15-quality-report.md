# M15 quality report — Macrobenchmark and TalkBack

Measured on 2026-12-30 against the M15 code (reduced-motion audit, TalkBack semantics,
Macrobenchmark harness; latest feature commit `9bbae42`).

## Device and build

| Item | Value |
| --- | --- |
| Device | Samsung Galaxy S26 Ultra, `SM-S948B` (`m3q`) |
| OS | Android 17, API 37, build `CP2A.260605.016` / `S948BXXS7BZL3_OXM7BZL3` |
| Display | 1080×2340, peak refresh rate 120 Hz, VRR min frame interval 8.33 ms |
| CPU / RAM | 8 cores, 11.6 GB RAM (CPU locked by Macrobenchmark) |
| Target | `com.duedash.app`, `benchmark` build type: R8-minified/profileable release-like APK |
| Compilation mode | `CompilationMode.None()` (run-from-apk) |
| Data set | 30 seeded active items, dark theme (app default) |
| Iterations | 5 per test, no warm-up iterations |

The 120 Hz frame budget is **8.33 ms**. Results below are copied from the generated
`benchmarkData.json` and benchmark message files; build outputs and traces stay in the
gitignored `macrobenchmark/build/` tree.

## Macrobenchmark results

### Startup (`StartupTimingMetric`)

| Test | Metric | Min | Median | Max |
| --- | --- | ---: | ---: | ---: |
| `coldStartup` | time to initial display (ms) | 99.7 | **107.3** | 119.7 |
| `warmStartup` | time to initial display (ms) | 27.1 | **29.7** | 32.5 |

Each startup iteration waits for the seeded home surface (`DueDash`, `Search` and
`Benchmark item 1`) before finishing; setup reseeds the 30 items and force-stops the app.

### Frame timing (`FrameTimingMetric`)

`homeScrollFrameTiming` performs three short upward swipes and three downward swipes
through the 30-item home list per iteration.

| Metric | P50 | P90 | P95 | P99 | Max |
| --- | ---: | ---: | ---: | ---: | ---: |
| `frameDurationCpuMs` | 3.9 | 5.7 | 6.8 | 8.6 | 10.5 |
| `frameOverrunMs` | −2.4 | −0.3 | 0.4 | 2.5 | 4.4 |

- Frames per iteration: 145–150 (median 148); 737 frames sampled across 5 runs.
- P90/P95 CPU frame time is inside the 8.33 ms 120 Hz budget; P99 is 8.6 ms (one
  percentile slightly over) and the worst frame is 10.5 ms. Overrun is negative through
  P90 and 2.5 ms at P99, so scroll frames stay smooth with only a thin tail of missed
  120 Hz deadlines.

`paletteExpandAndMenuFrameTiming` drives the new interactions end to end in every
iteration: open the palette and type `benchmark`, close it, open the row menu, enter
the Change type sub-panel and return, dismiss the menu, expand the row, switch to the
History tab, return to Overview, and collapse with Back.

| Metric | P50 | P90 | P95 | P99 | Max |
| --- | ---: | ---: | ---: | ---: | ---: |
| `frameDurationCpuMs` | 3.3 | 5.5 | 6.7 | 12.3 | 21.1 |
| `frameOverrunMs` | −2.9 | 2.6 | 4.1 | 7.3 | 19.5 |

- Frames per iteration: 380–392 (median 390); 1,943 frames sampled across 5 runs.
- Median CPU frame time is 3.3 ms and P95 is 6.7 ms, within the 8.33 ms budget. The
  animation-heavy transition flow has a visible P99/max tail (12.3/21.1 ms CPU) from
  a few frames during the full-screen shared-element/palette/menu sequence; the median
  and 95th percentile remain within the 120 Hz budget and there is no sustained jank.

### Reproduce

```sh
source scripts/env.sh
export ADB_SERIAL="$(~/.agents/skills/android-device/scripts/connect.sh)"
./gradlew --no-daemon :macrobenchmark:connectedBenchmarkAndroidTest --console=plain
```

The suite builds and installs the benchmark target and test APKs, seeds 30 items through
the benchmark-only `BenchmarkSeedReceiver` (explicit broadcast with
`FLAG_INCLUDE_STOPPED_PACKAGES`), and writes the JSON summary plus Perfetto traces to
`macrobenchmark/build/outputs/connected_android_test_additional_output/benchmark/`.

## TalkBack and accessibility timeout audit (on device)

Performed on the same `SM-S948B` device with the benchmark APK seeded with 30 items and
TalkBack (`com.google.android.marvin.talkback/.TalkBackService`) temporarily enabled
through the secure accessibility settings.

- TalkBack bound successfully (`dumpsys accessibility` showed the service in
  `Bound services` with touch exploration enabled), and the visible TalkBack focus ring
  confirmed the service was driving the UI.
- Inspected the live accessibility tree with TalkBack active for: home controls
  (`DueDash` heading, `Search`, `+ Add`, per-row `Mark … paid`, `More actions for …`,
  `⋯`), row menu and Change type sub-panel (`Change type`, type options, labelled
  `Back`), palette empty/query states (`Search items or type a command`, `Close`,
  `Overdue`, `Best match`), details (`Back`, `Details`, `Overview`, `History`, due
  date/installments fields, pinned `Pay`), and Payment history (unique labels
  `Undo payment for Benchmark item 1` / `Benchmark item 3`, `Back to DueDash`).
  Labels, roles and actions were present for every audited interactive element.
- **Longer undo toast:** set both `accessibility_interactive_ui_timeout_ms` and
  `accessibility_non_interactive_ui_timeout_ms` to 20000 ms while TalkBack was bound;
  `dumpsys accessibility` reported `interactiveUiTimeout=20000` and
  `nonInteractiveUiTimeout=20000`. Paid an item and captured screenshots at ~1.1 s and
  ~7.0 s: the `Marked Benchmark item 3 paid` / `Undo` toast was still visible at
  ~7.0 s with its countdown ring roughly one-third elapsed, proving the timeout is
  extended beyond the 6 s default. The 6 s default and host-side clamping are covered
  by `AccessibilityTest` (4 tests).
- Device settings restored afterwards: `accessibility_enabled=0`,
  `enabled_accessibility_services=null`, timeout settings deleted, touch-exploration
  keys deleted, and the temporary benchmark package uninstalled (only the QA debug
  package `com.duedash.app.debug` remains).

## Automated coverage backing the audit

- Rust: 114 unit tests + 5 proptest properties (`cargo test --workspace`).
- Kotlin Robolectric Compose: 67 host tests, including reduced-motion paths in dark and
  light themes, scroll preservation, menu flipping, undo restore/highlight, double-tap
  pay guard, and `AccessibilityTest` labels/roles/48 dp targets/custom actions/timeout.
- Android lint and `assembleDebug`: clean.
