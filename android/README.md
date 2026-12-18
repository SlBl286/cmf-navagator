# CMF Navigator — Android Companion (Phase 3)

This module will host the Kotlin / Jetpack Compose Android Companion application, based on the MIT-licensed BLE K-channel transport from [`fmctools/companion`](https://github.com/fmctools/companion).

## Planned Module Layout (Phase 3–5)
- `transport/`: `BleLink`, `Frame`, `KSession`, `Install`, `SecureStore` (reused from `fmctools/companion`, MIT).
- `navigation/`:
  - `NavigationProvider` interface + normalized `NavigationUpdate` model.
  - `GoogleMapsNotificationProvider` (`NotificationListenerService` for `com.google.android.apps.maps`).
- `intelligence/`:
  - `RoadIntelligenceProvider` interface.
  - `OsmOverpassProvider` (cached `highway=traffic_signals` & `maxspeed`).
  - `VietMapProvider` (optional commercial API interface).
- `protocol/`: `CN` v1 binary encoder/decoder matching `watch/cmf-navigator/src/proto.rs`.
- `service/`: Foreground `NavigationSyncService` with reconnection and background lifecycle handling.
