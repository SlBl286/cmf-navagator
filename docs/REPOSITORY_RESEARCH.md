# Repository Research & Technical Feasibility Report

> Ground-truth inspection of the FMC and CMF Watch Pro 2 open-source ecosystem conducted before writing project code.

## 1. Inspected Repositories

| Repository | Role | License | Tech Stack |
| --- | --- | --- | --- |
| [`fmctools/fmc`](https://github.com/fmctools/fmc) | Web store, watchface editor, and Web Bluetooth installer/flasher | Open Source | SvelteKit (Svelte 5), TypeScript, PocketBase, Web Bluetooth |
| [`fmctools/cmf-watch-sdk`](https://github.com/fmctools/cmf-watch-sdk) | Core watch SDK (`cmf-wp2-app`, `cmf-wp2-ui`), firmware stub (`wp2-stub`), App Loader (`wp2-loader`), desktop simulator (`sim/`), and `wp2apps` Python CLI | Open Source | Rust (`no_std`, `thumbv7em-none-eabi`, edition 2024), Python 3.12+ (`uv`) |
| [`fmctools/apps`](https://github.com/fmctools/apps) | Official collection of 46+ `.wp2app` watch applications, `companion-rpc` crate, and store build tooling | Open Source | Rust (`thumbv7em-none-eabi`), Python (`scripts/store`) |
| [`fmctools/apps/apps/vela-nav`](https://github.com/fmctools/apps/tree/main/apps/vela-nav) | Pure-canvas turn-by-turn + vector map watch app (for Vela Android app) | Open Source | Rust (`cmf-wp2-app`, `cmf-wp2-ui`), Pillow font generator |
| [`fmctools/companion`](https://github.com/fmctools/companion) | Official Android & iOS companion app (BLE K-channel, `R1Q`/`R1A` RPC, `.wp2app` installer) | **MIT** | Kotlin, Jetpack Compose (`minSdk 31`, `compileSdk 36`, AGP `8.13.2`), SwiftUI |
| [`InukaAsith/cmfx`](https://github.com/InukaAsith/cmfx) | Extended fork of `fmctools/companion` with 14 "Hub" services (including OSRM + Google Maps navigation, offline maps, WhatsApp, Spotify, etc.) | **GPL-3.0** | Kotlin, Jetpack Compose (AGP `9.4.1`, `compileSdk 37`), Go (`wabridge.aar`) |

---

## 2. Watch Platform & SDK Technical Constraints (`cmf-watch-sdk`)

### 2.1 Hardware & Firmware Compatibility
- **Target Device:** CMF Watch Pro 2 (`JX402` / `jx402_01_3089c`), 466×466 round AMOLED (RGB565).
- **Base Stock Firmware:** **`1.0.0.73`** (`JX402_V1.0.0.73.bin`). Firmware hook addresses in `fw/wp2-core/src/layout.rs` are hardcoded to `1.0.0.73`.
- **Two-Layer App Runtime (No Repeated Flashing):**
  1. **Stub (`wp2-stub`, current v14, ABI `1.3`):** Small hook patched into `app.bin` and flashed **once** via OTA (e.g., FMC Web Bluetooth or `wp2apps`). **CMF Navigator does not modify stock firmware or perform OTA flashing in MVP.**
  2. **App Loader (`loader.wp2app`, slot `0xFF`):** Installed over BLE to `/NAND:/wp2apps/L.pkg`.
  3. **Installable Apps (`.wp2app`, slots `0..15`):** Up to 16 apps installed over BLE into `/NAND:/wp2apps/<0..F>.pkg` via `wp2apps install`, FMC Web Store Dev panel, or the Android companion.

### 2.2 Resource & Execution Limits
| Resource | Verified Limit | Engineering Impact for CMF Navigator |
| --- | --- | --- |
| **App binary size (`.wp2app`)** | **≤ 128 KiB** (`0x20000` in `app.ld`) | Includes 27,664 B menu icon (if embedded), `.text`, `.rodata`, `.data`, and `.bss` (baked as zeros by `llvm-objcopy`). Must stay compact; embedded Vietnamese font must be budgeted (~12–16 KiB). |
| **Thread stack** | **8 KiB** (`0x2000`, no guard page) | Never allocate large structs or frame/route buffers on the stack. Keep state in `static mut` or PSRAM `Arena`. |
| **PSRAM Heap (`Arena`)** | Dynamic via `Memory::open(api)` | Suitable for future map tiles/route geometry without inflating the 128 KiB binary. |
| **BLE App Message Payload** | **`MSG_MAX = 128` bytes** each way | Inbox and outbox each hold **4 messages**. Navigation updates must fit in ≤ 128 bytes (binary encoding, not JSON). |
| **Persistent Storage** | 4 KiB atomic blob (`Api::load`/`save`) + arbitrary named files (`Api::file_write`, 2022 B chunks) | Settings fit in 4 KiB blob; future offline map tiles/road intelligence caches can use `file_read`/`file_write`. |
| **CPU Target** | `thumbv7em-none-eabi` (soft-float) | Prefer integer / fixed-point math (like Q14 trig in `cmf-wp2-ui::motion`) over floating point. |

### 2.3 Display & Rendering Modes
1. **Canvas Mode (`Api::rect`, `Api::text`, `Api::pixels`, `Api::show` + `cmf-wp2-ui::Surface`):**
   - Single-buffered 466×466 RGB565 framebuffer owned by loader.
   - **Runs natively in the desktop simulator (`cmf-watch-sdk/sim`)** on Windows/Linux/macOS with `--cfg wp2_sim` — no QEMU or NOR dump needed for UI development!
2. **Direct Double-Buffered Display (`Api::display()`):**
   - Tear-free 466×466 RGB565 double buffer on WP2 hardware, but unsupported in desktop simulator and WP3.
3. **LVGL Retained Mode (`Api::lv()`):**
   - Up to 192 widgets, 4 stock NAND font slots, `Batch` commands. Unsupported in desktop simulator (`lv_submit` returns `-95`).

**Decision:** Use **Canvas Mode (`cmf-wp2-app` + `cmf-wp2-ui`)**, matching `vela-nav`. This enables instant desktop simulator testing, full control over custom Vietnamese bitmap fonts, high-contrast black OLED rendering, and future vector map overlays.

### 2.4 Vietnamese Unicode & Font Support
Inspected all three text rendering paths in `cmf-watch-sdk`:
1. **`Api::text` (built-in 16×16):** Supports **ASCII and Cyrillic only** (`fw/wp2-core/src/gfx.rs`). Vietnamese characters render as `?`.
2. **`cmf-wp2-ui::font` (Inter Medium 20px):** Covers ASCII (`32..=126`), Latin-1 Supplement (`160..=255`), and 5 punctuation glyphs. **Missing Vietnamese Latin Extended-A/B/Additional** (`ă`, `đ`, `ơ`, `ư`, `ế`, `ệ`, `ộ`, `ứ`, etc. render as `?`).
3. **LVGL Stock NAND Fonts:** Proprietary `/NAND:A/font*.font` coverage for Vietnamese is undocumented and unavailable in the desktop simulator.

**Feasible Strategy:** Embed a compact **custom 4-bit antialiased bitmap font** (modeled after `vela-nav/src/font.rs` + `fonts/mkfont.py`) generated from Noto Sans / Inter with the full **Vietnamese precomposed Unicode table** (95 ASCII + ~134 Vietnamese diacritic glyphs = ~230 glyphs, ~12–16 KiB packed). Use binary search over sorted Unicode codepoints. As a belt-and-suspenders fallback for non-covered symbols, include an ASCII transliteration helper on the companion side (configurable).

---

## 3. BLE Transport & RPC Analysis (`companion` vs `vela-nav` vs `cmfx`)

### 3.1 Existing FMC BLE Transport (K-Channel)
- **Coexistence with Nothing X:** Android shares one BLE LE link across multiple GATT clients. `BleLink.kt` connects as a second GATT client to `"CMF Watch"` without triggering a re-bind popup.
- **Characteristics:**
  - Shell: `77D4FF01-...` (write) / `77D4FF02-...` (notify) — `AT GETSECRET\r\n` retrieves the 16-byte channel key `K`.
  - Command: `0000FFF2-...` (write) / `0000FFF1-...` (notify) — carries `0xF5`-framed packets encrypted with AES-128-CBC + IEEE CRC-32.
- **App Messaging Opcodes:**
  - Phone → Watch: `Cmd.MSG (0x90A5)` with `slot: u8` (`0..15` or `0xFF` for active app) + `data[1..=128]`.
  - Watch → Phone: `Cmd.EVENT (0xB0A6)` with `seq: u8 || slot: u8 || data[1..=128]` (delivered unsolicited on stub/loader 1.4+ after one `PING`).
- **MTU Handling:** `BleLink` requests MTU 247 and automatically uses ATT long-writes if `data.size > mtu - 3`, so 128-byte app payloads work even at default MTU 23.
- **Security Caveat:** Because `AT GETSECRET` is readable by any nearby BLE client, the K-channel must be treated as unauthenticated/cleartext against local sniffers — never transmit credentials, API keys, or sensitive personal data over it.

### 3.2 Why Not `R1Q` Miniapp RPC for Live Navigation?
`fmctools/companion`'s `R1Q`/`R1A` protocol is **watch-initiated request/reply** (polling). Live turn-by-turn navigation is **phone-pushed** (event-driven when Google Maps updates or GPS moves). Both `vela-nav` (`n1` magic prefix) and `cmfx` (`NavWire`) therefore send compact binary messages directly over the K-channel `Cmd.MSG` / `Cmd.EVENT` channel, which `RpcService` cleanly ignores when the prefix is not `"R1Q"`.

**Decision:** Reuse FMC's exact **K-channel BLE transport (`BleLink` + `Frame` + `KSession`)** unchanged — do **not** invent a new BLE GATT protocol. Run a compact, versioned binary protocol (`CN` magic + version byte) inside the 128-byte K-channel app message payload.

---

## 4. Lessons from `apps/vela-nav` and `InukaAsith/cmfx`

- **From `apps/vela-nav`:**
  - Proves smooth 466×466 vector map + turn-by-turn navigation runs comfortably inside the 128 KiB `.wp2app` budget.
  - Demonstrates high-contrast OLED layout, procedural SDF maneuver icons (`Sign`), custom 4-bit antialiased bitmap fonts with black halo outlines, adaptive frame pacing, and keeping large state in `static mut` off the 8 KiB stack.
  - Highlights the Vietnamese gap: `vela-nav`'s `S` font is ASCII-only, causing any Vietnamese street name to fall back to the loader's ASCII/Cyrillic font and render `?`.
- **From `InukaAsith/cmfx`:**
  - Proves Google Maps turn-by-turn extraction via Android `NotificationListenerService` (`com.google.android.apps.maps`, `CATEGORY_NAVIGATION` / ongoing `"nav"` channel) works reliably in production, including using the notification's `LargeIcon` bitmap centroid to detect turn direction when localized text lacks maneuver keywords.
  - Demonstrates targeted `KSession.send(data, slot)` (avoiding sending nav updates to unrelated foreground apps) and `Coexist` checks so a dedicated companion can coexist with FMC Companion.

---

## 5. Best Repository to Fork (Recommendation)

**Recommendation: Fork / base the Android Companion on [`fmctools/companion`](https://github.com/fmctools/companion) (MIT License).**

| Criterion | `fmctools/companion` | `InukaAsith/cmfx` |
| --- | --- | --- |
| **License** | **MIT** (permissive, compatible with open-source goals) | **GPL-3.0** (copyleft; carries WhatsApp Go bridge + TwinDesk) |
| **Maintainability** | Lean, modular Kotlin + Compose, stable AGP `8.13.2` / SDK 36 | Heavy 14-app super-app, bleeding-edge AGP `9.4.1` / SDK 37 |
| **BLE Transport** | Clean, well-tested `BleLink`, `Frame`, `KSession`, `Install`, `RpcService` | Same core + targeted `slot` send & pipelining |
| **Navigation** | Not built yet (`NotificationWatcher` already wired in manifest) | Already built, but tightly coupled to CMFX Hub & GPL-3.0 |

**Strategy:**
1. **Watch App:** Build a standalone Rust watch app in `watch/` depending directly on `cmf-watch-sdk` (`cmf-wp2-app` + `cmf-wp2-ui`), using `apps/vibration-lab` and `apps/vela-nav` as structural references.
2. **Android Companion:** Extract/fork the MIT-licensed BLE K-channel core (`BleLink`, `wire/{Bytes,Frame,Session,Install}`, `RpcService`, `SecureStore`) from `fmctools/companion` into `android/`, and implement our clean-room, provider-independent navigation & road intelligence architecture (`NavigationProvider`, `GoogleMapsNotificationProvider`, `OsmOverpassProvider`, `VietMapProvider`) on top, with a separate `applicationId` so it coexists cleanly with both Nothing X and FMC Companion.

---

## 6. Technical Feasibility Verdict

| Requirement | Feasibility | Notes |
| --- | --- | --- |
| Native Rust `.wp2app` turn-by-turn UI (466×466) | **High (Verified)** | Fits well within 128 KiB; testable immediately on desktop simulator. |
| Vietnamese Unicode on watch | **High (Verified)** | Achievable via custom embedded 4-bit bitmap font (~12–16 KiB) with precomposed Vietnamese glyphs. |
| BLE communication alongside Nothing X | **High (Verified)** | K-channel (`AT GETSECRET` + `0x90A5`/`0xB0A6`, 128 B payload) already works in `fmctools/companion`. |
| Google Maps turn-by-turn on Android | **High (Verified)** | Via `NotificationListenerService` parsing ongoing `com.google.android.apps.maps` notifications + optional arrow bitmap analysis. |
| OSM traffic lights & `maxspeed` | **High (Verified)** | Overpass API with local tile/bounding-box SQLite/JSON caching (never polled continuously). |
| VIETMAP speed limits & signs | **Medium (Commercial)** | VIETMAP has 200k+ Vietnam signs, but exposes them via commercial Route v4 / MVT vector tiles / Navigation SDK (API key + transaction billing), not a free standalone REST endpoint. |
| Map rendering on watch (future phase) | **High (Verified)** | Proven by `vela-nav` (vector polylines + faded nearby streets in < 128 KiB). |
| Stock firmware untouched | **Verified Constraint** | Requires watch to already have FMC stub (`1.0.0.73`) + `loader.wp2app`; this project performs no firmware patching/flashing. |
