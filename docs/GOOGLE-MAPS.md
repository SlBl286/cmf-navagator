# Google Maps Android Notification Analysis (M0)

## 1. How Google Maps Exposes Active Navigation on Android

Google Maps does **not** provide a public Android API or Broadcast Intent for active turn-by-turn navigation. The only sanctioned, non-root mechanism is Android's **`NotificationListenerService`** observing ongoing notifications posted by package **`com.google.android.apps.maps`**.

---

## 2. Detection & Filtering Criteria (Verified Against `cmfx/GoogleNav.kt`)

Google Maps posts many non-navigation notifications (place reviews, traffic alerts, timeline prompts, download progress). Navigation notifications must be strictly filtered:
- `sbn.packageName == "com.google.android.apps.maps"`
- AND either:
  - `notification.category == Notification.CATEGORY_NAVIGATION`, OR
  - `sbn.isOngoing && notification.channelId?.contains("nav", ignoreCase = true) == true`

Lifecycle mapping:
- **Start / Update:** First matching notification → `NAVIGATION_START`; subsequent updates → `NAVIGATION_UPDATE`.
- **Rerouting:** Detected when title/text matches rerouting phrases (EN: `"Rerouting"`, VI: `"Đang tính toán lại lộ trình"` / `"Đang định tuyến lại"`).
- **Arrival:** Detected when title/text matches arrival phrases (EN: `"Arrived"`, `"You have arrived"`, VI: `"Đã đến"`, `"Bạn đã đến"`) or distance drops to `0 m` with arrival cue.
- **Navigation End:** `onNotificationRemoved(sbn)` for the active navigation notification key → `NAVIGATION_END`.

---

## 3. Notification Payload Fields & Structure

| Android Extra / Field | Typical Google Maps Content | Reliability |
| --- | --- | --- |
| `Notification.EXTRA_TITLE` | Next turn distance + short direction or road name (e.g., `"200 m"`, `"Rẽ trái vào Nguyễn Trãi"`, `"200 m · Nguyễn Trãi"`) | High, but format varies by Android & Google Maps version |
| `Notification.EXTRA_TEXT` / `EXTRA_BIG_TEXT` | Road name, `"toward ..."` / `"hướng về ..."`, or secondary instruction | Medium (sometimes empty or duplicates title) |
| `Notification.EXTRA_SUB_TEXT` / `EXTRA_INFO_TEXT` | Remaining time, distance, ETA (e.g., `"10 phút · 3,5 km · 08:45"`) | Medium (locale-dependent formatting, comma decimals in Vietnamese) |
| `notification.getLargeIcon()` | Turn arrow drawable/bitmap (e.g., left, right, slight left, roundabout, straight) | **High fallback value** when localized text only names the street |

---

## 4. Known Parsing Limitations & Vietnamese Locale Nuances

1. **No Stable Schema Across Google Maps Updates:** Google periodically changes whether distance appears in `EXTRA_TITLE` or `EXTRA_TEXT`, or uses custom `RemoteViews` (`contentView` / `bigContentView`) on some OEM skins. Our parser must inspect standard extras first and fail safely to `NAVIGATION_UNKNOWN` / `UNKNOWN` maneuver when ambiguous.
2. **Vietnamese Decimal & Unit Formats:** Vietnamese locale uses commas for decimals (`"1,2 km"`, `"3,5 km"`) and Vietnamese units (`"m"`, `"km"`, `"phút"`, `"giờ"`). Regexes must handle both `.` and `,` decimal separators.
3. **Street-Only Notifications (Missing Maneuver Text):** Google Maps often shows only `"200 m"` in `EXTRA_TITLE` and `"Nguyễn Trãi"` in `EXTRA_TEXT`, relying on the visual turn arrow icon to communicate direction!
   - **Mitigation:** Combine multilingual keyword matching (Vietnamese + English) with a **bitmap arrow classifier** on `notification.getLargeIcon()` (as proven in `cmfx/GoogleNav.kt`), falling back to `Maneuver.UNKNOWN` rather than guessing `STRAIGHT` when neither text nor icon is conclusive.
4. **Notification Throttling & Duplicate Posts:** Google Maps re-posts the notification every ~1–2 seconds as distance counts down or ETA shifts. The Kotlin layer must **deduplicate** unchanged normalized events so we do not flood the 4-slot BLE watch inbox.
5. **Privacy Hygiene:** Do not persist raw notification contents to disk or logs in production builds.

---

## 5. Real-Device Notification Capture Procedure (Required for M2 Fixtures)

> **Status in M0:** Because no physical Android phone is attached to this development workstation, real Google Maps notification payloads have **not yet been captured** on this machine. Capturing real, anonymized notification dumps across Vietnamese and English locales is a mandatory gate before finalizing the M2 parser.

### How to Capture Real Google Maps Notifications via ADB
1. Connect an Android 12+ phone with USB debugging enabled and start a real (or simulated-route) Google Maps navigation session (test both **Vietnamese** and **English** system languages).
2. Capture the live notification extras while navigating (straight, left, right, slight left/right, roundabout, rerouting, arrival, and cancel):
   ```powershell
   adb shell dumpsys notification --noredact | Select-String -Pattern "com.google.android.apps.maps" -Context 2,35
   ```
3. Anonymize any personal addresses (Home/Work) and save the captured payloads as JSON fixtures under `mobile/android/app/src/test/resources/fixtures/google_maps/` for M2 unit tests.
