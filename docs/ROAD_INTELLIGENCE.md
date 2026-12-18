# Road Intelligence Strategy (Vietnam Focus)

CMF Navigator separates **Primary Turn-by-Turn Navigation** (Google Maps) from **Road Intelligence** (speed limits, static traffic light locations, and road signs) behind provider-independent interfaces.

> **Critical Safety & Integrity Principle:**
> - **Never fabricate unavailable data.** Missing fields remain `null` and are omitted on the watch.
> - **Static traffic light locations ≠ real-time signal state.** OpenStreetMap `highway=traffic_signals` only indicates that an intersection has traffic lights — the app must **never** infer or display red/yellow/green status from static map data.

---

## 1. Google Maps (`GoogleMapsNotificationProvider`)

- **Mechanism:** Android `NotificationListenerService` listening for `com.google.android.apps.maps` notifications (`CATEGORY_NAVIGATION` or ongoing `"nav"` notification channel).
- **Reality Check:** Google Maps does **not** expose active turn-by-turn routes via a public Android API. Notification parsing is the only sanctioned, non-root method.
- **Extractable Fields:**
  - Next turn distance (meters/km) and street name / instruction text (supports both Vietnamese e.g. `"Rẽ trái vào Nguyễn Trãi"`, `"Đi thẳng"`, `"Vào vòng xoay"` and English e.g. `"Turn left onto ..."`).
  - Remaining trip distance & ETA (from notification `subText` / secondary line when present).
  - Maneuver direction fallback: analyzing the notification's `LargeIcon` turn-arrow bitmap when localized text only shows the street name (validated as effective in `cmfx/GoogleNav.kt`).
- **Limitations:** Does not provide full route geometry, speed limits, or traffic lights.

---

## 2. OpenStreetMap / Overpass API (`OsmProvider`)

- **Target Tags (Vietnam):**
  - `node["highway"="traffic_signals"]` — static traffic light intersection coordinates.
  - `way["maxspeed"]` — posted speed limits (normalized from `"50"`, `"50 km/h"`, `"VN:urban"` → km/h).
  - `node["highway"="speed_camera"]` / `node["enforcement"="maxspeed"]` — community-mapped speed cameras.
  - `way["oneway"]`, `relation["type"="restriction"]` — road restrictions.
- **Caching & Query Discipline (Mandatory):**
  - **Never query Overpass continuously while driving.**
  - Partition queries into coarse geographic tiles (e.g., `0.05° × 0.05°`, ~5.5 km grid cells) and cache results locally on Android (SQLite / Room or file cache) with a long TTL (e.g., 14–30 days).
  - Query Overpass at most once per uncached tile with a polite `User-Agent`, exponential backoff on HTTP 429/504, and an offline-first lookup path.
  - At runtime, filter cached nodes purely in-memory using the phone's GPS coordinates + heading cone (e.g., ±30° ahead within 50–400 m) to compute `next_traffic_light_distance`.
- **Vietnam Coverage Notes:** Major cities (Hanoi, Ho Chi Minh City, Da Nang) have solid `highway=traffic_signals` coverage on main arterials, while `maxspeed` coverage is partial and uneven on secondary streets — always treat `speed_limit` as optional.

---

## 3. VIETMAP (`VietMapProvider`)

Investigation of [`maps.vietmap.vn/docs`](https://maps.vietmap.vn/docs/):

- **Vietnam Data Coverage:** Strongest local Vietnam road dataset (>200,000 traffic signs, speed limits, speed cameras, and motorcycle/car/truck profiles).
- **API Reality Check:**
  - VIETMAP does **not** expose a free standalone public REST endpoint specifically for `GET /speed-limit?lat=...&lon=...`.
  - Speed limits, traffic signs, and camera data are delivered through:
    1. **Route v4 API** (`https://maps.vietmap.vn/api/route/v4`) — returns routes respecting vehicle profiles (`car`, `motorcycle`, `truck`, `container`) and toll annotations.
    2. **Vector Tiles / MVT** (`https://maps.vietmap.vn/maps/tiles/tf/{z}/{x}/{y}.pbf`) — traffic/sign layers embedded in commercial vector tiles.
    3. **VIETMAP Mobile / Navigation SDKs** (Android/Flutter) — real-time speed limit and camera callbacks.
- **Pricing & Licensing:** Commercial API key required, billed per **Transaction** (e.g., 25 tile requests = 1 transaction; Route API = `floor(points/5) + 1` transactions).
- **MVP Decision:** Implement `VietMapProvider` behind the `RoadIntelligenceProvider` interface as an **optional, user-configured commercial provider** (API key supplied by user in local settings, never committed to git). MVP defaults to `OsmProvider` (free, open data).

---

## 4. Mapillary (`MapillaryProvider` — Optional Future Enhancement)

- **Capabilities:** Computer-vision detected traffic signs via Graph API v4 (`/map_features` with `bbox` < `0.01` sq deg) and vector tiles (`tiles.mapillary.com`, 50,000 req/day).
- **Vietnam Coverage:** Growing in Hanoi and Ho Chi Minh City (boosted by community and ride-hailing contributions), though Vietnamese-specific regulatory signs can have lower precision than global classes.
- **MVP Decision:** Strictly optional enhancement (post-MVP). Interface stub only; not a mandatory dependency.
