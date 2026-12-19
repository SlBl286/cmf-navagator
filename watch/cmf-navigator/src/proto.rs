//! Binary BLE navigation protocol (`CN` v1) over FMC K-Channel (`MSG_MAX = 128` bytes).
//! See `docs/NAVIGATION_PROTOCOL.md` for the wire specification.

use crate::nav::{MAX_MAP_SEGS, Maneuver, MapSeg, NavState, RoadSign};

pub const MAGIC: [u8; 2] = *b"CN";
pub const VERSION: u8 = 1;

pub const MSG_NAV_STATE: u8 = 0x01;
pub const MSG_NAV_TEXT: u8 = 0x02;
pub const MSG_NAV_STOP: u8 = 0x03;
pub const MSG_MAP_VECTORS: u8 = 0x04;
pub const MSG_SYNC_REQ: u8 = 0x81;

pub const MAP_FLAG_FIRST: u8 = 1 << 0;
pub const MAP_FLAG_LAST: u8 = 1 << 1;
pub const MAP_FLAG_HIGH_CONTRAST: u8 = 1 << 2;

pub const FLAG_ACTIVE: u8 = 1 << 0;
pub const FLAG_ARRIVED: u8 = 1 << 1;
pub const FLAG_OFF_ROUTE: u8 = 1 << 2;
pub const FLAG_HAS_ETA: u8 = 1 << 3;
pub const FLAG_HAS_SPEED_LIMIT: u8 = 1 << 4;
pub const FLAG_HAS_TRAFFIC_LIGHT: u8 = 1 << 5;
pub const FLAG_HAS_ROAD_SIGN: u8 = 1 << 6;
pub const FLAG_SNAPSHOT: u8 = 1 << 7;

pub const TEXT_STREET: u8 = 1;
pub const TEXT_DESTINATION: u8 = 2;
pub const TEXT_INSTRUCTION_VI: u8 = 3;

pub const ALERT_BUZZ_TURN: u8 = 1 << 0;
pub const ALERT_BUZZ_SPEED: u8 = 1 << 1;

pub const CAP_VN_UNICODE: u8 = 1 << 0;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Effect {
    None,
    Updated { buzz_turn: bool, buzz_speed: bool },
    ResyncNeeded,
}

/// Watch -> Phone sync request packet (5 bytes).
pub const fn sync_req_packet() -> [u8; 5] {
    [MAGIC[0], MAGIC[1], VERSION, MSG_SYNC_REQ, CAP_VN_UNICODE]
}

/// Validates and applies a single incoming K-channel message (`<= 128` bytes) to `NavState`.
pub fn apply(state: &mut NavState, pkt: &[u8]) -> Effect {
    if pkt.len() < 5 || pkt[0] != MAGIC[0] || pkt[1] != MAGIC[1] || pkt[2] != VERSION {
        return Effect::None;
    }
    match pkt[3] {
        MSG_NAV_STATE => apply_state(state, pkt),
        MSG_NAV_TEXT => apply_text(state, pkt),
        MSG_NAV_STOP => {
            state.live_ble = true;
            state.active = false;
            state.arrived = pkt[4] == 1;
            state.map_seg_count = 0;
            state.map_staging_count = 0;
            state.packets_rx = state.packets_rx.wrapping_add(1);
            Effect::Updated { buzz_turn: false, buzz_speed: false }
        }
        MSG_MAP_VECTORS => apply_map_vectors(state, pkt),
        _ => Effect::None,
    }
}

fn apply_state(state: &mut NavState, pkt: &[u8]) -> Effect {
    if pkt.len() < 21 {
        return Effect::None;
    }
    let seq = pkt[4];
    let flags = pkt[5];
    let snapshot = (flags & FLAG_SNAPSHOT) != 0;

    let mut resync = false;
    if !snapshot {
        if let Some(prev) = state.last_seq {
            if seq != prev.wrapping_add(1) && seq != prev {
                resync = true;
            }
        }
    }
    state.last_seq = Some(seq);
    state.live_ble = true;
    state.packets_rx = state.packets_rx.wrapping_add(1);

    state.active = (flags & FLAG_ACTIVE) != 0;
    state.arrived = (flags & FLAG_ARRIVED) != 0;
    state.off_route = (flags & FLAG_OFF_ROUTE) != 0;
    state.maneuver = Maneuver::from_u8(pkt[6]);
    state.next_road_sign = if (flags & FLAG_HAS_ROAD_SIGN) != 0 {
        RoadSign::from_u8(pkt[7])
    } else {
        RoadSign::None
    };

    state.distance_m = u16::from_le_bytes([pkt[8], pkt[9]]);
    let rem_10m = u16::from_le_bytes([pkt[10], pkt[11]]);
    state.remaining_m = (rem_10m as u32) * 10;

    let eta_s = u16::from_le_bytes([pkt[12], pkt[13]]);
    state.eta_seconds = if (flags & FLAG_HAS_ETA) != 0 { Some(eta_s) } else { None };

    let spd = pkt[14];
    state.speed_limit_kmh = if (flags & FLAG_HAS_SPEED_LIMIT) != 0 && spd > 0 { Some(spd) } else { None };

    let tl_m = u16::from_le_bytes([pkt[15], pkt[16]]);
    state.traffic_light_m = if (flags & FLAG_HAS_TRAFFIC_LIGHT) != 0 && tl_m != u16::MAX {
        Some(tl_m)
    } else {
        None
    };

    state.progress_pct = if pkt[17] <= 100 { Some(pkt[17]) } else { None };
    state.current_speed_kmh = if pkt[18] != 0xFF { Some(pkt[18]) } else { None };

    if pkt.len() >= 23 {
        state.next_maneuver = Maneuver::from_u8(pkt[20]);
        state.next_distance_m = u16::from_le_bytes([pkt[21], pkt[22]]);
    } else {
        state.next_maneuver = Maneuver::None;
        state.next_distance_m = 0;
    }

    let alerts = pkt[19];
    if resync {
        Effect::ResyncNeeded
    } else {
        Effect::Updated {
            buzz_turn: (alerts & ALERT_BUZZ_TURN) != 0,
            buzz_speed: (alerts & ALERT_BUZZ_SPEED) != 0,
        }
    }
}

fn apply_text(state: &mut NavState, pkt: &[u8]) -> Effect {
    if pkt.len() < 6 || pkt.len() > 128 {
        return Effect::None;
    }
    let text = match core::str::from_utf8(&pkt[6..]) {
        Ok(s) => s,
        Err(_) => return Effect::None,
    };
    state.live_ble = true;
    state.packets_rx = state.packets_rx.wrapping_add(1);
    match pkt[5] {
        TEXT_STREET => state.street_name.set(text),
        TEXT_DESTINATION => state.destination.set(text),
        TEXT_INSTRUCTION_VI => state.instruction_vi.set(text),
        _ => return Effect::None,
    }
    Effect::Updated { buzz_turn: false, buzz_speed: false }
}

fn apply_map_vectors(state: &mut NavState, pkt: &[u8]) -> Effect {
    if pkt.len() < 8 || pkt.len() > 128 {
        return Effect::None;
    }
    let frame_id = pkt[4];
    let flags = pkt[5];
    let radius_10m = pkt[6].max(5);
    let count = pkt[7] as usize;
    if pkt.len() < 8 + count * 5 {
        return Effect::None;
    }
    state.live_ble = true;
    state.packets_rx = state.packets_rx.wrapping_add(1);

    let is_first = (flags & MAP_FLAG_FIRST) != 0;
    let is_last = (flags & MAP_FLAG_LAST) != 0;

    if is_first || frame_id != state.map_staging_frame {
        state.map_staging_frame = frame_id;
        state.map_staging_count = 0;
    }

    let mut dst = state.map_staging_count as usize;
    for i in 0..count {
        if dst >= MAX_MAP_SEGS {
            break;
        }
        let off = 8 + i * 5;
        state.map_staging[dst] = MapSeg {
            x0: pkt[off] as i8,
            y0: pkt[off + 1] as i8,
            x1: pkt[off + 2] as i8,
            y1: pkt[off + 3] as i8,
            kind: pkt[off + 4],
        };
        dst += 1;
    }
    state.map_staging_count = dst as u8;

    if is_last {
        state.map_radius_m = (radius_10m as u16) * 10;
        state.map_high_contrast = (flags & MAP_FLAG_HIGH_CONTRAST) != 0;
        state.map_seg_count = state.map_staging_count;
        state.map_segs[..dst].copy_from_slice(&state.map_staging[..dst]);
        Effect::Updated { buzz_turn: false, buzz_speed: false }
    } else {
        Effect::None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_valid_nav_state_and_text() {
        let mut s = NavState::new();
        let flags = FLAG_ACTIVE | FLAG_HAS_ETA | FLAG_HAS_SPEED_LIMIT | FLAG_HAS_TRAFFIC_LIGHT | FLAG_SNAPSHOT;
        let pkt: [u8; 21] = [
            b'C', b'N', VERSION, MSG_NAV_STATE,
            1,                       // seq
            flags,                   // flags
            Maneuver::Left as u8,    // maneuver
            RoadSign::None as u8,    // road sign
            200, 0,                  // distance_m = 200
            94, 1,                   // remaining_10m = 350 -> 3500 m
            88, 2,                   // eta_seconds = 600
            50,                      // speed_limit = 50
            120, 0,                  // traffic_light_m = 120
            25,                      // progress_pct = 25
            38,                      // current_speed_kmh = 38
            ALERT_BUZZ_TURN,         // alerts
            0,                       // reserved
        ];

        assert_eq!(apply(&mut s, &pkt), Effect::Updated { buzz_turn: true, buzz_speed: false });
        assert!(s.live_ble);
        assert!(s.active);
        assert_eq!(s.maneuver, Maneuver::Left);
        assert_eq!(s.distance_m, 200);
        assert_eq!(s.remaining_m, 3500);
        assert_eq!(s.eta_seconds, Some(600));
        assert_eq!(s.speed_limit_kmh, Some(50));
        assert_eq!(s.traffic_light_m, Some(120));
        assert_eq!(s.progress_pct, Some(25));

        let mut txt = [0u8; 32];
        let name = "Nguyễn Trãi".as_bytes();
        txt[0..6].copy_from_slice(&[b'C', b'N', VERSION, MSG_NAV_TEXT, 2, TEXT_STREET]);
        txt[6..6 + name.len()].copy_from_slice(name);
        assert_eq!(
            apply(&mut s, &txt[..6 + name.len()]),
            Effect::Updated { buzz_turn: false, buzz_speed: false }
        );
        assert_eq!(s.street_name.as_str(), "Nguyễn Trãi");
    }

    #[test]
    fn reject_wrong_magic_or_version() {
        let mut s = NavState::new();
        assert_eq!(apply(&mut s, b"R1Q\x01\x01"), Effect::None);
        assert_eq!(apply(&mut s, b"CN\x02\x03\x00"), Effect::None);
        assert!(!s.live_ble);
    }

    #[test]
    fn detect_sequence_gap() {
        let mut s = NavState::new();
        let mut pkt = [0u8; 21];
        pkt[0..4].copy_from_slice(&[b'C', b'N', VERSION, MSG_NAV_STATE]);
        pkt[4] = 1;
        pkt[5] = FLAG_ACTIVE | FLAG_SNAPSHOT;
        assert_eq!(apply(&mut s, &pkt), Effect::Updated { buzz_turn: false, buzz_speed: false });

        // Skip seq 2 -> jump to seq 5 without SNAPSHOT
        pkt[4] = 5;
        pkt[5] = FLAG_ACTIVE;
        assert_eq!(apply(&mut s, &pkt), Effect::ResyncNeeded);
    }

    #[test]
    fn decode_map_vectors_packet() {
        let mut s = NavState::new();
        let pkt: [u8; 18] = [
            b'C', b'N', VERSION, MSG_MAP_VECTORS,
            1, MAP_FLAG_FIRST | MAP_FLAG_LAST | MAP_FLAG_HIGH_CONTRAST, 32, 2,
            (-50i8) as u8, 0, 50, 0, 2,
            0, (-80i8) as u8, 0, 80, 3,
        ];
        assert_eq!(apply(&mut s, &pkt), Effect::Updated { buzz_turn: false, buzz_speed: false });
        assert_eq!(s.map_radius_m, 320);
        assert!(s.map_high_contrast);
        assert_eq!(s.map_seg_count, 2);
        assert_eq!(s.map_segs[0], MapSeg { x0: -50, y0: 0, x1: 50, y1: 0, kind: 2 });
        assert_eq!(s.map_segs[1], MapSeg { x0: 0, y0: -80, x1: 0, y1: 80, kind: 3 });
    }
}
