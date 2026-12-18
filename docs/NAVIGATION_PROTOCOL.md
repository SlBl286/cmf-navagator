# CMF Navigator — BLE Navigation Protocol (`CN` v1)

## 1. Transport Layer (Reusing FMC K-Channel)

CMF Navigator does **not** define a new BLE GATT service or framing protocol. It reuses `fmctools/cmf-watch-sdk` and `fmctools/companion`'s existing **K-Channel**:

- **GATT Characteristics:**
  - Shell (channel key retrieval): `77D4FF01-...` (write), `77D4FF02-...` (notify) → `AT GETSECRET\r\n`.
  - Command (encrypted `0xF5` frames): `0000FFF2-...` (write), `0000FFF1-...` (notify).
- **App Message Opcodes:**
  - Phone → Watch: `Cmd.MSG (0x90A5)` → `slot: u8` (`0..15` or `0xFF`) + `payload[1..=128]`.
  - Watch → Phone: `Cmd.EVENT (0xB0A6)` → `seq: u8 || slot: u8 || payload[1..=128]`.
- **Hard Payload Limit:** **`MSG_MAX = 128` bytes** per message (verified in `cmf-wp2-app/src/lib.rs`). Watch inbox and outbox queues hold **4 messages** each.
- **Coexistence:** Messages begin with the 2-byte magic `b"CN"` (not `b"R1Q"`), so `fmctools/companion`'s `RpcService` ignores them and `cmfx`-style coexistence works cleanly.
- **Security Note:** Because `AT GETSECRET` is readable over BLE without re-pairing, treat all K-channel messages as untrusted input. Always validate length, version, and UTF-8 boundaries, and never transmit API keys or private credentials.

---

## 2. Binary Wire Format (`CN` v1)

All multi-byte integers are **little-endian**. Every packet fits strictly within **`<= 128` bytes**.

### Common Header (4 bytes)
| Offset | Size | Field | Description |
| --- | --- | --- | --- |
| `0` | 2 | `magic` | `0x43, 0x4E` (`"CN"`) |
| `2` | 1 | `version` | Protocol version (`0x01` for v1) |
| `3` | 1 | `msg_type` | Message type ID |

---

### 2.1 Phone → Watch Messages

#### `0x01` — `NAV_STATE` (Turn-by-Turn & Road Intelligence Update, 21 bytes fixed)
Sent on navigation state change (throttled/deduplicated so unchanged frames are not resent; heartbeat every 5 s while active).

| Offset | Size | Type | Field | Semantics |
| --- | --- | --- | --- | --- |
| `0..4` | 4 | Header | `CN`, `0x01`, `0x01` | Header |
| `4` | 1 | `u8` | `seq` | Wrapping sequence number (`0..=255`). Gap triggers `SYNC_REQ`. |
| `5` | 1 | `u8` | `flags` | Bit 0: `ACTIVE`, Bit 1: `ARRIVED`, Bit 2: `OFF_ROUTE`, Bit 3: `HAS_ETA`, Bit 4: `HAS_SPEED_LIMIT`, Bit 5: `HAS_TRAFFIC_LIGHT`, Bit 6: `HAS_ROAD_SIGN`, Bit 7: `SNAPSHOT` |
| `6` | 1 | `u8` | `maneuver` | Maneuver enum (`0=None`, `1=Straight`, `2=SlightLeft`, `3=Left`, `4=SharpLeft`, `5=SlightRight`, `6=Right`, `7=SharpRight`, `8=UTurnLeft`, `9=UTurnRight`, `10=Roundabout`, `11=KeepLeft`, `12=KeepRight`, `13=Arrive`, `14=OffRoute`) |
| `7` | 1 | `u8` | `next_road_sign` | Road sign enum (`0=None`, `1=SpeedCamera`, `2=SchoolZone`, `3=NoEntry`, `4=NoTurnLeft`, `5=NoTurnRight`, `6=RailwayCrossing`, `7=Merge`) |
| `8..10` | 2 | `u16` | `distance_m` | Distance to next maneuver in meters (`0..65535`) |
| `10..12` | 2 | `u16` | `remaining_10m` | Remaining trip distance in **10 m units** (up to 655.35 km) |
| `12..14` | 2 | `u16` | `eta_seconds` | Remaining time in seconds (up to ~18.2 hours; `0` if `!HAS_ETA`) |
| `14` | 1 | `u8` | `speed_limit_kmh` | Posted speed limit in km/h (`0` if `!HAS_SPEED_LIMIT`) |
| `15..17` | 2 | `u16` | `traffic_light_m` | Distance to next static `highway=traffic_signals` node in meters (`0xFFFF` if `!HAS_TRAFFIC_LIGHT`) |
| `17` | 1 | `u8` | `progress_pct` | Route completion `0..=100` (`0xFF` if unknown) |
| `18` | 1 | `u8` | `current_speed_kmh` | Phone GPS speed in km/h (`0xFF` if unavailable) |
| `19` | 1 | `u8` | `alert_flags` | Bit 0: `BUZZ_TURN` (approaching maneuver), Bit 1: `BUZZ_SPEED` (over speed limit), Bit 2: `BUZZ_SIGN` |
| `20` | 1 | `u8` | `reserved` | `0x00` (must be ignored by v1 receivers for forward compatibility) |

#### `0x02` — `NAV_TEXT` (UTF-8 Text Payload, 6..=128 bytes)
Sent only when a text field actually changes (avoiding redundant BLE traffic).

| Offset | Size | Type | Field | Semantics |
| --- | --- | --- | --- | --- |
| `0..4` | 4 | Header | `CN`, `0x01`, `0x02` | Header |
| `4` | 1 | `u8` | `seq` | Sequence number |
| `5` | 1 | `u8` | `text_kind` | `1 = STREET_NAME`, `2 = DESTINATION`, `3 = INSTRUCTION_VI`, `4 = INSTRUCTION_EN` |
| `6..N` | ≤ 122 | UTF-8 | `utf8_bytes` | Valid UTF-8 string (truncated cleanly on UTF-8 char boundary by sender; max 122 bytes) |

#### `0x03` — `NAV_STOP` (Navigation Ended / Idle, 5 bytes)
| Offset | Size | Type | Field | Semantics |
| --- | --- | --- | --- | --- |
| `0..4` | 4 | Header | `CN`, `0x01`, `0x03` | Header |
| `4` | 1 | `u8` | `reason` | `0 = UserCancelled`, `1 = Arrived`, `2 = NotificationDismissed` |

---

### 2.2 Watch → Phone Messages

#### `0x81` — `SYNC_REQ` (Request Full Snapshot, 5 bytes)
Sent on watch app launch, on `RESUME`, on `seq` gap, or every 3 s while awaiting initial sync.

| Offset | Size | Type | Field | Semantics |
| --- | --- | --- | --- | --- |
| `0..4` | 4 | Header | `CN`, `0x01`, `0x81` | Header |
| `4` | 1 | `u8` | `capabilities` | Bit 0: `VN_UNICODE`, Bit 1: `VECTOR_MAP` (0 in MVP) |

#### `0x82` — `ACK` (Optional Lightweight Heartbeat / Action, 5 bytes)
| Offset | Size | Type | Field | Semantics |
| --- | --- | --- | --- | --- |
| `0..4` | 4 | Header | `CN`, `0x01`, `0x82` | Header |
| `4` | 1 | `u8` | `last_seq` | Last processed `seq` |

---

## 3. Validation, Deduplication & Reconnection Rules

1. **Strict Validation:** Watch decoder rejects any frame where `len < 5`, `magic != b"CN"`, `version != 1`, payload length doesn't match `msg_type`, or `NAV_TEXT` contains invalid UTF-8.
2. **State Synchronization:** Upon `SYNC_REQ`, the Android companion sends a `NAV_STATE` packet with `SNAPSHOT` bit set followed by current `STREET_NAME`, `DESTINATION`, and `INSTRUCTION_VI` `NAV_TEXT` packets (or `NAV_STOP` if idle).
3. **Deduplication / Battery Efficiency:** Companion caches the last transmitted `NAV_STATE` and `NAV_TEXT` values; it only emits BLE frames when a displayed value changes meaningfully (e.g., distance step, maneuver change, speed limit change) or on a 5 s liveness tick.
4. **Stale Timeout:** If the watch receives no packet for `10 s` while active, it displays a subtle disconnected indicator without erasing the last known turn instruction.
