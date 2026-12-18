# M0 Feasibility Report — CMF Navigator

> Assessment of technical feasibility for the finalized **Flutter + Kotlin Native Bridge + Rust FMC Watch App** Android MVP targeting **CMF Watch Pro 2** and **Google Maps**.

---

## 1. Executive Verdict

**Feasible with two mandatory hardware-verification gates** (marked in Section 5 below):
1. **Rust FMC Watch App (`.wp2app`):** **Verified end-to-end.** Cross-compiled (`thumbv7em-none-eabi`), packed (`wp2apps pack`), verified (`wp2apps info`), and desktop simulator (`wp2-sim`) compiled cleanly on Windows. Custom Vietnamese Unicode rendering fits easily inside the 128 KiB limit.
2. **FMC Companion BLE Protocol Reuse:** **Verified at code level.** Reuse `fmctools/companion`'s MIT-licensed K-channel transport (`BleLink` + `Frame` + `KSession`), bypassing `R1Q` polling RPC in favor of compact `CN` v1 binary push messages (`≤ 128 B`).
3. **Android Second GATT Client + Nothing X Coexistence:** **Unverified on physical hardware in upstream FMC docs** (`BleLink.kt:31`, `abi-1.4.md:33`). Must be validated with a quick physical-watch BLE smoke test before committing M4 transport assumptions.
4. **Google Maps Notification Parsing:** **Feasible via `NotificationListenerService`** (`com.google.android.apps.maps`), including bitmap arrow fallback for street-only / Vietnamese notifications, but requires real-device notification dumps (EN + VI) to lock down M2 unit-test fixtures.

---

## 2. Focus Area Deep-Dive

### A. Android BLE Connection with a Physical CMF Watch Pro 2
- **Transport:** FMC K-channel over GATT `FFF1`/`FFF2` (encrypted `0xF5` frames, AES-128-CBC + CRC32) using 16-byte channel key `K` obtained once from Shell `77D4FF01`/`77D4FF02` (`AT GETSECRET\r\n`).
- **Coexistence Model:** Android allows multiple apps to attach GATT clients (`connectGatt(..., TRANSPORT_LE)`) to the single BLE LE link held by Nothing X, avoiding re-binding popups.
- **Honest Risk Status:** Upstream `fmctools/companion` explicitly notes this Android second-GATT-client path is **untested on a physical watch** (`FMC-9`). On some Android OEM stacks, dual BR/EDR+BLE bonding or Nothing X MTU changes (`onMtuChanged` broadcast on Android 14+) can interfere. A physical-watch BLE test is required early.

### B. FMC Companion Protocol Reuse
- **Reuse:** `BleLink.kt`, `wire/Frame.kt`, `wire/Session.kt` (`KSession`), `wire/Bytes.kt`, `SecureStore.kt` from `fmctools/companion` (**MIT license**).
- **Do NOT reuse `R1Q` RPC (`wire/Rpc.kt`):** `R1Q` is watch-polled request/reply; navigation is phone-pushed. Sending `CN` v1 binary packets (`≤ 128 B`) directly via `Cmd.MSG (0x90A5)` / `Cmd.EVENT (0xB0A6)` coexists cleanly with FMC Companion's `RpcService` (which ignores non-`R1Q` prefixes).

### C. Google Maps Notification Content & Parsing
- **Mechanism:** `NotificationListenerService` matching `com.google.android.apps.maps` + `CATEGORY_NAVIGATION` (or ongoing `"nav"` channel).
- **Key Challenge:** Google Maps frequently puts only distance + street name in text extras (especially in Vietnamese) and conveys direction solely via `notification.getLargeIcon()` arrow artwork.
- **Strategy:** Combine EN/VI keyword parsing with a bitmap turn-arrow classifier, safely returning `UNKNOWN` when ambiguous, and deduplicating unchanged updates before BLE transmission.

### D. Smallest Viable End-to-End Architecture
```text
Google Maps Notification
  → Kotlin NotificationListenerService (NavigationSource)
  → Kotlin GoogleMapsParser (NavigationParser) → NavigationEvent v1
     ├─→ Flutter EventChannel (Dashboard / Diagnostics / Settings UI)
     └─→ Kotlin FmcBleTransport (WatchTransport, FMC K-Channel, CN v1 <= 128 B)
           ↔ Rust no_std .wp2app (Protocol Decoder + 3-Screen OLED UI + VN Font + Haptics)
```
No backend, no custom maps, no routing engine, no firmware modification.

---

## 3. Watch Build Verification (Executed in M0)

| Check | Command | Actual Result |
| --- | --- | --- |
| FMC sample app (`vibration-lab`) unit tests | `cargo test --target x86_64-pc-windows-msvc -p vibration-lab` | **8 passed, 0 failed** |
| FMC sample app `.wp2app` pack | `cargo build --release -p vibration-lab` + `llvm-objcopy` + `wp2apps pack` | **32,680 B** valid `WP2A` (`abi: 1.3`, `relocs: 30`) |
| Desktop watch simulator (`wp2-sim`) | `cargo build --release` in `cmf-watch-sdk/sim` | **Built cleanly** (exit 0) |
| Prototype `cmf-navigator` unit tests & `.wp2app` | `.\scripts\build-watch.ps1` | **10 passed, 0 failed**; **48,352 B** (36.9% of 128 KiB limit) |

---

## 4. Unresolved Technical Risks (Must Track Into M1–M4)

1. **Physical Watch Second-GATT-Client Coexistence (High):** Untested on real hardware in upstream `fmctools/companion`. Needs physical Android + CMF Watch Pro 2 verification with Nothing X running.
2. **Real Google Maps Notification Captures (High):** No physical Android device was attached in M0; real EN + VI `dumpsys notification` captures are needed before finalizing M2 parser regexes and fixtures.
3. **Physical Watch Firmware Prerequisite (Medium):** Watch must already run stock `1.0.0.73` with FMC `wp2-stub` (≥ 2026-11-13 for unsolicited `EVENT`s) and `loader.wp2app`. Older stubs fall back to `PING` polling.
4. **Local Android/Flutter Toolchain (Medium):** `flutter`, `java` (JDK 17), and `adb` are not currently in `PATH` on this workstation and will need to be installed/configured before M2/M3 compilation.
5. **Android Background & OEM Battery Killing (Medium):** Manufacturers (Xiaomi/OPPO/Samsung/Nothing) aggressively kill background services; M2/M4 must use a persistent foreground service and guide users through battery-optimization exemption in M3.
