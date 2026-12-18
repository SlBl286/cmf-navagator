# CMF Navigator — Development Roadmap (M0–M5)

Incremental, milestone-gated delivery plan for the Android-only MVP (Flutter + Kotlin Native Bridge + Rust FMC Watch App).

---

## Milestone Overview

| Milestone | Goal | Key Gate / Acceptance Criteria |
| --- | --- | --- |
| **M0 – Feasibility** | Verify repositories, SDK build pipeline, BLE/GATT coexistence risks, and Google Maps parsing constraints | `ARCHITECTURE.md`, `BLE-PROTOCOL.md`, `GOOGLE-MAPS.md`, `ROADMAP.md`, `FEASIBILITY-REPORT.md` reviewed & approved; watch `.wp2app` build verified |
| **M1 – Watch Application** | Minimal native Rust `.wp2app` with 3 screens (Ready, Navigation Instruction, Disconnected), Vietnamese Unicode rendering, mock data, haptics, and hardware button lifecycle | Valid `.wp2app` ≤ 128 KiB, runs in desktop simulator/emulator, installed & verified on physical CMF Watch Pro 2 |
| **M2 – Android Native Bridge** | Kotlin `NotificationListenerService`, `NavigationSource`, `NavigationParser`, normalized `NavigationEvent`, `EventChannel`/`MethodChannel` bridge, unit tests on real anonymized Google Maps fixtures | All maneuver types + reroute/arrival/end/unknown tested on captured EN + VI fixtures; zero BLE coupling in parser |
| **M3 – Flutter Application** | One-handed mobile UI: Dashboard, Watch Connection Status, Notification Permission Setup, Live Instruction Preview, BLE Diagnostics, Vibration/Display Settings | Clean Platform Channel integration; no fake BLE success states or simulated production events |
| **M4 – BLE Integration** | Kotlin `WatchTransport` (FMC K-channel `BleLink` + `KSession`), Rust `CN` v1 decoder, sequence numbers, snapshot sync (`SYNC_REQ`), reconnection & stale-data timeout | Live Google Maps turns displayed end-to-end on physical CMF Watch Pro 2; recovers cleanly from dropped messages & disconnects |
| **M5 – Real-World Testing** | Field testing on physical phone + CMF Watch Pro 2: screen-off, background lifecycle, BLE drop/reconnect, rerouting, arrival, Vietnamese text, latency, battery, crash recovery | Actual measured test results documented (no assumed outcomes) |

---

## Strict MVP Boundaries
- **Included:** Google Maps turn-by-turn notifications on Android → Kotlin bridge → FMC K-channel BLE → Rust `.wp2app` on CMF Watch Pro 2 with Vietnamese Unicode.
- **Excluded from MVP:** Custom watch maps, independent routing engines, road-sign recognition, traffic-light detection, VIETMAP, custom firmware/OTA flashing, backend services, iOS support.
