# BLE Transport & Navigation Wire Protocol (M0)

All UUIDs, opcodes, crypto parameters, and limits below are verified directly against checked-out source in `fmctools/cmf-watch-sdk` (`docs/abi-1.4.md`, `sdk/cmf-wp2-app/src/lib.rs`) and `fmctools/companion` (`BleLink.kt`, `wire/Frame.kt`, `wire/Session.kt`, `wire/Rpc.kt`).

---

## 1. Verified FMC BLE Transport (K-Channel)

### 1.1 GATT Characteristics
| Role | UUID | Direction |
| --- | --- | --- |
| Command Write | `0000FFF2-0000-1000-8000-00805F9B34FB` | Phone → Watch |
| Command Notify | `0000FFF1-0000-1000-8000-00805F9B34FB` | Watch → Phone |
| Shell Write | `77D4FF01-2FE2-2334-0D35-9CCD078F529C` | Phone → Watch (`AT GETSECRET\r\n`) |
| Shell Notify | `77D4FF02-2FE2-2334-0D35-9CCD078F529C` | Watch → Phone (`GETSECRET:<32-hex>,OK`) |
| CCCD | `00002902-0000-1000-8000-00805F9B34FB` | Enable notifications |

### 1.2 Frame Format & Encryption (`wire/Frame.kt`, `docs/abi-1.4.md`)
- **Outer Frame (11-byte big-endian header + body):**
  `0xF5 ‖ len:u16be ‖ c1:u16be (0xFFFF) ‖ 0x0001 ‖ 0x0001 ‖ c2:u16be ‖ body`
- **Encryption:** `body = AES-128-CBC(K, IV, PKCS7(plain ‖ crc32le(plain)))`
  - Fixed IV: `50 51 52 53 54 55 56 57 60 61 62 63 64 65 66 5A`
  - Channel key `K`: 16-byte pairing secret read once from `AT GETSECRET\r\n` and cached securely on phone (changes only on watch factory reset).
- **MTU & Long Writes:** `BleLink` requests MTU `247`. If a frame exceeds `mtu - 3` (e.g., fallback MTU `23`), Android sends it via `WRITE_TYPE_DEFAULT` (ATT write-with-response long write).
- **Shared-Link Filtering:** Every GATT client on the phone receives all `FFF1` notifications. Frames that fail AES/PKCS7/CRC decryption under `K` belong to Nothing X and are dropped silently.

### 1.3 Verified K-Channel Opcodes & Hard Limits
| Opcode (`c2`) | Reply | Payload | Purpose |
| --- | --- | --- | --- |
| `0x90A0` (`INFO`) | `0xB0A0` | `slot:u8` (`0..15`, `0xFF` loader, `0xFE` stub) | Discover stub version & installed app slots |
| `0x90A5` (`MSG`) | `0xB0A5` | `slot:u8` (`0..15` or `0xFF` active) `‖ data[1..=128]` | Phone → Watch app message |
| `0xB0A6` (`EVENT`) | — | `seq:u8 ‖ slot:u8 ‖ data[1..=128]` | Watch → Phone unsolicited app message (stub/loader ≥ 2026-11-13) |
| `0x90A7` (`PING`) | `0xB0A7` | `0x00` | Register `K` host & keep-alive (`0, running_slot, app_flags`) |

- **Hard App Payload Limit (`cmf-wp2-app/src/lib.rs`):** `MSG_MAX = 128` bytes in both directions.
- **Queue Depth:** Watch inbox = **4 messages**, outbox = **4 messages**. (`0xB0A5` status `8 = FULL`, `9 = PAUSED`, `7 = NO_APP`.)

---

## 2. FMC Companion Protocol Reuse vs Custom Wire Payload

| Layer | Reuse FMC? | Rationale |
| --- | --- | --- |
| **BLE GATT + `0xF5` Framing + AES/CRC + `KSession`** | **YES — Reuse directly** (MIT code from `fmctools/companion`) | Proven against `vectors.json`; avoids re-binding popup; avoids inventing a competing BLE protocol. |
| **Miniapp `R1Q`/`R1A` RPC (`wire/Rpc.kt`)** | **NO — Do not use for live nav** | `R1Q` is watch-polled request/reply. Turn-by-turn navigation is phone-pushed when Google Maps updates. `RpcService` ignores non-`R1Q` prefixes, so custom `CN` packets coexist cleanly on the same K-channel (same pattern as `vela-nav`'s `n1` and `cmfx`'s `NavWire`). |

---

## 3. Critical Feasibility Risk: Android Second GATT Client & Nothing X Coexistence

Inspection of `fmctools/companion/android/.../BleLink.kt` (line 31), `fmctools/companion/README.md` (lines 42–43), and `cmf-watch-sdk/docs/abi-1.4.md` (line 33) reveals an **explicitly unverified assumption** in upstream FMC documentation:

> *`BleLink.kt:31`: "A second GATT client on the link Nothing X already holds ... UNTESTED ON A REAL WATCH (FMC-9, item 1)."*
> *`abi-1.4.md:33`: "Android: `connectGatt` to the bonded watch is expected to add a second GATT client on the same link (untested)."*

### What Must Be Verified on a Physical CMF Watch Pro 2 Before M4
1. **Shared Link Attachment:** Does `BluetoothManager.getConnectedDevices(GATT)` find `"CMF Watch..."` while Nothing X is connected, and does `device.connectGatt(ctx, false, cb, TRANSPORT_LE)` succeed without dropping Nothing X or showing a bind popup?
2. **BR/EDR vs BLE Dual Bonding:** CMF Watch Pro 2 bonds twice (Classic Bluetooth for calls + BLE for GATT). `BleLink` filters `it.type != DEVICE_TYPE_CLASSIC` — verify on real Android 12–15 devices.
3. **Notification Fan-out & MTU Interference:** Android 14+ broadcasts `onMtuChanged` to all GATT clients on the shared link when Nothing X negotiates MTU. Verify `BleLink`'s op-state filter handles interleaved Nothing X traffic without timing out or corrupting `FrameParser`.
4. **Fallback Path if Second GATT Client Fails:** If a specific Android OEM stack or Nothing X version blocks simultaneous `FFF1` notifications, the fallback is disconnecting/pausing Nothing X (or routing through FMC Companion's `KSession` if installed) — this must be tested empirically on hardware in M0/M4.

---

## 4. CMF Navigator Binary Wire Protocol (`CN` v1)

Separate from the internal JSON `NavigationEvent`, the BLE wire format packs every update into **`≤ 128` bytes** with strict validation and sequence tracking. All multi-byte integers are **little-endian**.

### Common Header (4 bytes)
| Offset | Size | Field | Value |
| --- | --- | --- | --- |
| `0..2` | 2 | `magic` | `0x43, 0x4E` (`"CN"`) |
| `2` | 1 | `version` | `0x01` |
| `3` | 1 | `msg_type` | Message type ID |

### Phone → Watch
1. **`0x01` `NAV_STATE` (12 bytes fixed — MVP core):**
   - `[4]` `seq: u8` (wrapping `0..255`; gap triggers watch `SYNC_REQ`)
   - `[5]` `event_type: u8` (`1=START`, `2=UPDATE`, `3=REROUTE`, `4=ARRIVED`, `5=END`, `6=UNKNOWN`)
   - `[6]` `flags: u8` (Bit 0: `IS_ACTIVE`, Bit 1: `HAS_DISTANCE`, Bit 2: `SNAPSHOT`, Bit 3: `BUZZ_ALERT`)
   - `[7]` `maneuver: u8` (`0=UNKNOWN`, `1=STRAIGHT`, `2=TURN_LEFT`, `3=TURN_RIGHT`, `4=SLIGHT_LEFT`, `5=SLIGHT_RIGHT`, `6=UTURN`, `7=ROUNDABOUT`, `8=ARRIVE`)
   - `[8..10]` `distance_m: u16` (`0xFFFF` if `!HAS_DISTANCE`)
   - `[10..12]` `reserved: u16` (`0x0000`)
2. **`0x02` `NAV_TEXT` (6..=128 bytes — sent only when text changes):**
   - `[4]` `seq: u8`
   - `[5]` `text_kind: u8` (`1 = ROAD_NAME`, `2 = INSTRUCTION`)
   - `[6..N]` `utf8_bytes` (valid UTF-8, ≤ 122 bytes, truncated on char boundary)
3. **`0x03` `NAV_END` (5 bytes):**
   - `[4]` `reason: u8` (`0=ENDED`, `1=ARRIVED`, `2=DISMISSED`)

### Watch → Phone
1. **`0x81` `SYNC_REQ` (5 bytes):**
   - `[4]` `capabilities: u8` (Bit 0: `VN_UNICODE`)
   - Sent on watch launch, on `RESUME`, on `seq` gap, or every 3 s while awaiting initial snapshot.

### Validation & Privacy Rules
- Reject any frame with `len < 5`, wrong `magic`, unsupported `version`, invalid UTF-8, or truncated payload — log/count malformed frames in diagnostics (never silently treat as valid state).
- **Privacy:** Never transmit GPS coordinates, location history, home/work addresses, or unrelated notifications over the K-channel (because `AT GETSECRET` is readable by nearby BLE devices).
