# CMF Navigator — Finalized System Architecture (M0)

## 1. Architectural Scope & Decisions

- **Mobile UI:** Flutter (Android-only MVP; one-handed dashboard, permissions, diagnostics, settings).
- **Android Native Bridge:** Kotlin (`NotificationListenerService`, Google Maps parser, Android BLE LE transport, background lifecycle).
- **Watch Application:** Native Rust (`no_std`, `thumbv7em-none-eabi`, `.wp2app`) using the official `fmctools/cmf-watch-sdk` (ABI `1.3`).
- **Target Device:** CMF Watch Pro 2 (`JX402`, stock firmware `1.0.0.73` with FMC `wp2-stub` + `loader.wp2app` pre-installed; **no firmware modification**).
- **Navigation Source:** Google Maps on Android via `NotificationListenerService`.

### Explicitly Out of Scope for MVP
- Custom watch maps / vector map rendering
- Independent route calculation (OSRM / GraphHopper)
- Road sign recognition, traffic-light detection, VIETMAP integration
- Custom firmware patching or OTA flashing
- Backend servers or cloud sync
- iOS support

---

## 2. Smallest Viable End-to-End Architecture

```mermaid
flowchart LR
    GM["Google Maps (Android)<br/>Ongoing Navigation Notification"] --> NLS["Kotlin: NotificationListenerService<br/>(NavigationSource)"]
    NLS --> PARSER["Kotlin: GoogleMapsParser<br/>(NavigationParser)"]
    PARSER --> MODEL["Normalized NavigationEvent<br/>(version = 1)"]

    MODEL -->|"EventChannel<br/>cmf_navigator/events"| FLUTTER["Flutter App (Dart)<br/>Dashboard / Setup / Diagnostics / Settings"]
    FLUTTER -->|"MethodChannel<br/>cmf_navigator/control"| BRIDGE["Kotlin Native Bridge<br/>Permissions, Connect/Disconnect, Settings"]

    MODEL --> TRANS["Kotlin: FmcBleTransport<br/>(WatchTransport)<br/>FMC K-Channel (128 B binary)"]
    BRIDGE --> TRANS
    TRANS -->|"EventChannel<br/>ConnectionState"| FLUTTER

    TRANS <-->|"BLE GATT FFF1/FFF2<br/>0x90A5 MSG / 0xB0A6 EVENT"| WATCH["CMF Watch Pro 2 (Rust no_std)<br/>Protocol Decoder + Canvas UI + Haptics"]
```

---

## 3. Layer Responsibilities & Contracts

### 3.1 Flutter Mobile Application (`mobile/`)
Flutter **exclusively** owns:
- Connection dashboard & live navigation status preview.
- Guided permission setup (Notification Access, Bluetooth Connect/Scan, Battery optimization).
- User settings (vibration toggle, screen-awake preference).
- BLE & parser diagnostics screen (connection state, last sequence, raw error diagnostics — no fake success states).

Flutter **must never** directly access `NotificationListenerService` or low-level BLE GATT APIs.

#### Platform Channels
| Channel | Type | Direction | Purpose |
| --- | --- | --- | --- |
| `cmf_navigator/control` | `MethodChannel` | Flutter → Kotlin | `checkPermissions`, `openNotificationSettings`, `connectWatch`, `disconnectWatch`, `updateSettings`, `requestWatchSync`, `getDiagnostics` |
| `cmf_navigator/events` | `EventChannel` | Kotlin → Flutter | Stream of versioned `NavigationEvent` and `CONNECTION_STATUS` maps |

---

### 3.2 Kotlin Native Bridge (`mobile/android/...`)
Kotlin owns all Android OS integrations behind clean, testable, decoupled interfaces:

```kotlin
interface NavigationSource {
    fun start()
    fun stop()
}

interface NavigationParser {
    fun parse(notification: Notification): NavigationEvent?
}

interface WatchTransport {
    suspend fun connect()
    suspend fun disconnect()
    suspend fun send(event: NavigationEvent)
    fun observeConnectionState(): Flow<ConnectionState>
}
```

Key separation rules:
- `NavigationParser` is pure/testable against captured, anonymized notification fixtures with zero BLE dependency.
- `WatchTransport` encapsulates FMC K-channel BLE framing (`BleLink` + `Frame` + `KSession`), completely unaware of Google Maps.
- A foreground `Service` (`foregroundServiceType="connectedDevice"`) owns the active `WatchTransport` lifecycle so navigation survives screen-off and Flutter UI backgrounding.

---

### 3.3 Rust FMC Watch Application (`watch/cmf-navigator/`)
Built with `cmf-wp2-app` + `cmf-wp2-ui` (`no_std`, `thumbv7em-none-eabi`):
- **Screens (M1):**
  1. **Ready to Navigate** (connected & waiting for Google Maps).
  2. **Navigation Instruction** (turn arrow, distance, Vietnamese road name, instruction text, stale-data indicator).
  3. **Disconnected State** (clear link-lost status, preserves last instruction briefly or prompts reconnect).
- **Constraints honored:**
  - App binary ≤ **128 KiB** (`0x20000` in `app.ld`).
  - Thread stack = **8 KiB** (`NavState` stored in `static mut`).
  - Custom compact Vietnamese Unicode bitmap font (`vn_font.rs`) because `Api::text` only supports ASCII/Cyrillic and `cmf-wp2-ui::font` only supports ASCII/Latin-1.
  - Hardware lifecycle: handles `PAUSE`, `RESUME`, `BUTTON`, `CROWN`, `MESSAGE`, and `keep_screen_on` cleanly.

---

## 4. Shared Navigation Event Model (Conceptual JSON)

Shared conceptually across Dart (Flutter), Kotlin (Android), and Rust (Watch). The BLE wire format is a separate, compact binary encoding defined in [BLE-PROTOCOL.md](file:///e:/Code/cmf-navagator/docs/BLE-PROTOCOL.md).

```json
{
  "version": 1,
  "event": "NAVIGATION_UPDATE",
  "sequence": 12,
  "maneuver": "TURN_LEFT",
  "distance_meters": 200,
  "instruction": "Rẽ trái",
  "road_name": "Nguyễn Trãi",
  "is_active": true
}
```

### Event Types
- `NAVIGATION_START`
- `NAVIGATION_UPDATE`
- `NAVIGATION_REROUTE`
- `NAVIGATION_ARRIVED`
- `NAVIGATION_END`
- `NAVIGATION_UNKNOWN`
- `CONNECTION_STATUS`

### Maneuver Values
- `STRAIGHT`, `TURN_LEFT`, `TURN_RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `UTURN`, `ROUNDABOUT`, `ARRIVE`, `UNKNOWN`

Missing or undetectable fields (e.g., unknown `distance_meters` or absent `road_name`) must be represented as `null` / empty / `UNKNOWN` — never fabricated.
