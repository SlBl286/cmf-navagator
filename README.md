# CMF Navigator

Open-source turn-by-turn navigation and Vietnam road-intelligence ecosystem for **CMF Watch Pro 2**, built on the **FMC Watch SDK (Rust)** and an **Android Companion (Kotlin)**.

## Project Status

| Phase | Scope | Status |
| --- | --- | --- |
| **Phase 1** | Repository research, feasibility audit, toolchain setup, FMC sample `.wp2app` build (`vibration-lab`) | **Done** |
| **Phase 2** | Native Rust `cmf-navigator.wp2app`, 466×466 OLED UI, Vietnamese Unicode font renderer, Hanoi mock scenarios, `CN` v1 protocol decoder, unit tests | **Done** |
| **Phase 3** | Android Companion (MIT `fmctools/companion` BLE base + `GoogleMapsNotificationProvider` + normalization tests) | Next |
| **Phase 4** | Live BLE K-channel transmission (`CN` v1), reconnection & background sync | Planned |
| **Phase 5** | Road Intelligence (`OsmProvider` Overpass caching for traffic lights & `maxspeed`, optional `VietMapProvider`) | Planned |

## Features Implemented (Phase 1–2)
- **Native Rust `.wp2app`** (`48.3 KiB` / `128 KiB` limit — 36.9% usage, leaving ~82 KiB headroom for future vector maps).
- **466×466 High-Contrast Round OLED UI:**
  - **Turn-by-Turn Screen:** Procedural vector maneuver arrows, large turn distance, Vietnamese street name, Vietnamese red-ring speed limit badge, static traffic-light intersection distance pill, road sign badge, remaining distance + ETA, and bottom progress arc.
  - **Overview Screen:** Destination, Vietnamese instruction, remaining distance/ETA, and road alerts.
  - **Status Screen:** Live BLE vs Demo mode indicator, packet counter, and controls help.
- **Vietnamese Unicode Support:** Custom `no_std` compositional bitmap font (`vn_font.rs`) covering all 134 precomposed Vietnamese diacritic characters (`Nguyễn Trãi`, `Hồ Hoàn Kiếm`, `Đinh Tiên Hoàng`, `Nguyễn Lương Bằng`, `Tây Sơn`) without falling back to `?`.
- **BLE Ready (`CN` v1):** `no_std` binary protocol decoder (`proto.rs`) over FMC's 128-byte K-channel (`Api::recv` / `Api::send`), with unit tests for validation, UTF-8 safety, and sequence-gap resync.

## Documentation
- [docs/REPOSITORY_RESEARCH.md](file:///e:/Code/cmf-navagator/docs/REPOSITORY_RESEARCH.md) — Ground-truth code audit of `fmc`, `cmf-watch-sdk`, `apps`/`vela-nav`, `companion`, and `cmfx`, plus fork recommendation.
- [docs/ARCHITECTURE.md](file:///e:/Code/cmf-navagator/docs/ARCHITECTURE.md) — System architecture, provider interfaces, watch UI, and Vietnamese font strategy.
- [docs/NAVIGATION_PROTOCOL.md](file:///e:/Code/cmf-navagator/docs/NAVIGATION_PROTOCOL.md) — Compact versioned binary protocol (`CN` v1) over FMC K-channel (`≤ 128 B`).
- [docs/ROAD_INTELLIGENCE.md](file:///e:/Code/cmf-navagator/docs/ROAD_INTELLIGENCE.md) — Google Maps notifications, OSM Overpass caching, VIETMAP commercial API audit, and Mapillary evaluation.
- [docs/DEVELOPMENT_SETUP.md](file:///e:/Code/cmf-navagator/docs/DEVELOPMENT_SETUP.md) — Verified build, desktop simulator, and physical watch installation commands.

## Quick Start (Build & Test Watch App)

```powershell
# Run unit tests, cross-compile for thumbv7em-none-eabi, and pack watch/target/cmf-navigator.wp2app
.\scripts\build-watch.ps1

# Or launch interactively in the desktop watch simulator
.\scripts\build-watch.ps1 -Sim
```

## License
MIT (watch app & new companion modules; BLE K-channel transport reuses MIT-licensed `fmctools/companion`).
