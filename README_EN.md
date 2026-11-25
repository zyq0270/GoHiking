# GoHiking 🏔

An Android hiking recorder for mountain lovers: fully offline-capable, private by design, and built for real terrain.
From route planning to on-trail recording to post-hike analysis — the complete loop for a day in the mountains.

> Current version **0.10.1** (in development) · See [CHANGELOG.md](CHANGELOG.md) · 中文：[README.md](README.md)

## Features

| Module | Capabilities |
| --- | --- |
| 🗺 Route planning | Map pick / search, auto-suggested walking routes, manual waypoints, outbound & return legs, ascent & difficulty estimation, direction arrows, route export |
| 🥾 Track recording | Start/pause/resume/finish, live track & pace, barometric altitude (optional hardware, multi-level fallback), step counting with four-level fallback, distance/altitude alerts with TTS voice |
| 📊 History & stats | Distance/duration/pace/ascent/calories (MET estimate), altitude profile & per-km pace charts, kilometer & climb split tables |
| 📷 Photo map | Scans on-device photos/videos with location (WGS-84→GCJ-02 conversion), grid-cluster bubbles, thumbnail sheet, full-screen viewer, auto-association with trips (±30 min + 500 m) |
| 💾 Data ownership | Export trip JSON / GPX / full ZIP backup, import with conflict preview (ZIP safety guards), single key, no cloud |
| 🧰 Diagnostics & export | Diagnostic log export, GPX 1.1 (always WGS-84) export, batch export, share / import, plan-to-recording shortcut |
| 🌐 Bilingual | First-class i18n (English fallback + Simplified Chinese), light/dark themes follow the system |

Design principles: **usable in weak-coverage mountains** (offline fallbacks everywhere), **never fabricate data** (show "—" when sensors are unavailable), **privacy first** (the AMap SDK is initialized only after user consent).

## Tech Stack

- **Language/UI**: Kotlin 2.1 + Jetpack Compose (Material 3) + MVVM
- **DI**: Hilt · **Persistence**: Room + DataStore · **Async**: Coroutines + Flow
- **Maps/Location/Search**: AMap Android SDK (official combined artifact `3dmap-location-search`)
- **Build**: AGP 8.7.3 · Gradle 8.9 · JDK 17 · minSdk 26 / targetSdk 35

## Project Layout

```
GoHiking/                     # Gradle multi-module (20 modules)
├── app/                      # Shell: privacy gate + screen assembly
├── core/                     # Foundation
│   ├── common/               #   Result types / formatters / polyline simplification
│   ├── model/                #   Domain models (enums are protocol, never translated)
│   ├── database/             #   Room (tracks / media / planned routes / elevation cache)
│   ├── datastore/            #   Preferences
│   ├── resources/            #   Bilingual strings (key alignment enforced by checkStringKeys)
│   ├── designsystem/         #   Theme (light & dark)
│   ├── location/             #   AMap/Fused dual sources, GCJ-02↔WGS-84 conversion
│   ├── map/                  #   Map rendering, search & route-planning clients
│   ├── elevation/            #   Elevation 3-level fallback + route ascent/difficulty
│   └── data/                 #   Recording session / repositories
├── feature/                  # Screens: home / blindwalk / plan / recording / history / media / io / profile / settings
├── docs/                     # PRD · Development design · Prototype alignment · Terrain feasibility · archive/
└── prototype/                # Interactive HTML prototypes (P-01~P-18, 393×852)
```

## Getting Started

### Prerequisites

- Android Studio (JDK **17** for running Gradle — the AGP/Gradle combination caps the JDK version)
- Android SDK 35
- An [AMap Android Key](https://console.amap.com/) bound to package `com.gohiking.app` and your signing SHA1

### Configure the AMap Key

The key is injected via `local.properties` and **never committed** (see `local.properties.example`):

```properties
AMAP_KEY_DEBUG=your debug key
AMAP_KEY_RELEASE=your release key
```

### Build & Verify

```bash
# Debug APK (app/build/outputs/apk/debug/GoHiking-debug-v<version>.apk)
./gradlew assembleDebug

# Full gate (required before committing): build + lint + string-key alignment + unit tests
./gradlew assembleDebug :app:lintDebug :core:resources:checkStringKeys \
  :core:data:testDebugUnitTest :core:location:testDebugUnitTest \
  :core:common:testDebugUnitTest :core:elevation:testDebugUnitTest
```

## Known Limitation: 16 KB Page Alignment

This app uses the **AMap combined SDK** (`3dmap-location-search` 10.0.700), whose bundled
native libs (`libAMapSDK_MAP_v10_0_700.so` etc.) still carry a 4 KB `p_align` in their ELF program headers
and are **not 16 KB page-aligned**.

- Android 15 (API 35) supports a 16 KB page size; Google Play requires 16 KB alignment for
  apps with `targetSdk >= 35` from 2025-11-01;
- this app targets `targetSdk = 35`, so loading AMap map/location native libs fails on 16 KB devices;
- **only AMap can fix this** in the SDK — repackaging or aligning third-party `.so` is not possible app-side.

**Verification (observable only, not a fix):** `tools/verify_16kb_alignment.py` uses only the
Python standard library to parse ELF32/ELF64 program headers of every `lib/*/*.so`, printing
each LOAD segment with `p_align < 16384` (ABI / name / `p_align`) plus a summary:

<!-- 审查修复：SPC-8-16 / STD-8-13 —— version synced with gradle.properties (the single source of truth); the APK name follows the CI `APK_VERSION_DASHED` rule -->
```bash
python tools/verify_16kb_alignment.py --apk app/build/outputs/apk/release/GoHiking-release-v0-10-1.apk
python tools/verify_16kb_alignment.py --dir app/build/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib
python tools/verify_16kb_alignment.py --apk <apk> --allow-list 'libAMapSDK_MAP*'
```

It exits 1 when unexempted non-compliant libs are found. **Until AMap ships a fix the script
will report non-compliance** — an upstream defect the script merely makes visible; it does not
and cannot align third-party `.so`. The CI `16kb-check` job uses `--allow-list` to report
without failing and writes the output to the Job Summary, so the release pipeline never turns
red because of this upstream issue. Until resolved, mark distributions as
"16 KB page devices not supported yet".

## Documentation

| Document | Contents |
| --- | --- |
| [docs/PRD.md](docs/PRD.md) | Product requirements baseline (feature IDs `F-XXX-nn`, acceptance criteria, roadmap) |
| [docs/DEV-DESIGN.md](docs/DEV-DESIGN.md) | Development design (modules / interfaces / algorithm parameters / build baseline) |
| [docs/PROTOTYPE-ALIGNMENT.md](docs/PROTOTYPE-ALIGNMENT.md) | Prototype alignment checklist (per-page `prototype/` ↔ app status) |
| [docs/archive/](docs/archive/README.md) | Archive of completed docs (shipped features / closed reviews — no longer maintained, kept for traceability) |
| [CHANGELOG.md](CHANGELOG.md) | Release history & versioning rules |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Contribution guide (engineering constraints & pre-commit gate) |

## Development Status

- ✅ M0 skeleton & map verification (v0.1.0)
- ✅ M1 recording & history (v0.2.0)
- ✅ M2 route planning (v0.3.0)
- ✅ M3 alerts/TTS, settings, export/import + M4 charts, photo map, polish (v0.4.0)
- ✅ Two review rounds & documentation wrap-up (v0.5.0)
- ✅ Blind walk: random destination + direction arrow + voice + own record type (v0.6.0 / v0.6.1)
- ✅ **v0.7.0** Planning / recording / blind-walk / review & export completed, release engineering (16 KB check script, CI gates, instrumentation baseline) and docs finalized (PRD v1.28 / DEV v1.24)
- ✅ **v0.8.0** Wearable health devices (direct JRing link, health samples stored with trips and reviewable, auto-reconnect), Room v7 and privacy switches
- ⏳ On-device regression (full recording flow / alerts + TTS / export-import round trip / photo map / language switch) and v1.0 wrap-up

## License

[Apache-2.0](LICENSE). Third-party library licenses are governed by their upstream repositories.
