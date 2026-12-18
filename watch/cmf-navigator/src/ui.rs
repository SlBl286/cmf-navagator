//! 466x466 round OLED canvas renderer for CMF Navigator.
//! Pure black background, high contrast, Vietnamese Unicode text, and minimal draw calls.

use crate::icons::{self, AMBER, CYAN, DIM, GREEN, RED};
use crate::nav::{Maneuver, NavState, RoadSign, Screen, format_distance, format_eta_vi, write_bytes, write_u32};
use crate::vn_font;
use cmf_wp2_ui::color::{BLACK, Rgb, WHITE};
use cmf_wp2_ui::{C, SIZE, Surface, draw, geom};

const TRACK: Rgb = Rgb(36, 40, 48);
const CARD: Rgb = Rgb(20, 24, 30);

pub struct UiCtx {
    pub screen: Screen,
    pub clock: Option<(u8, u8)>,
}

pub fn render<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    // Pure black OLED clear
    surf.rect(0, 0, SIZE, SIZE, BLACK.rgb565());

    match ctx.screen {
        Screen::TurnByTurn => draw_turn_by_turn(surf, state, ctx),
        Screen::Overview => draw_overview(surf, state, ctx),
        Screen::Status => draw_status(surf, state, ctx),
    }

    draw_page_dots(surf, ctx.screen);
}

fn draw_top_bar<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    // Top clock or mode badge centered below loader status-bar clearance (y = 36)
    let mut buf = [0u8; 24];
    let mut n = 0usize;
    if let Some((h, m)) = ctx.clock {
        if h < 10 {
            buf[n] = b'0';
            n += 1;
        }
        n += write_u32(h as u32, &mut buf[n..]);
        buf[n] = b':';
        n += 1;
        if m < 10 {
            buf[n] = b'0';
            n += 1;
        }
        n += write_u32(m as u32, &mut buf[n..]);
    } else {
        n += write_bytes(b"CMF NAV", &mut buf[n..]);
    }
    if !state.live_ble {
        n += write_bytes(b" * DEMO", &mut buf[n..]);
    }
    let header = core::str::from_utf8(&buf[..n]).unwrap_or("");
    let color = if state.live_ble { DIM } else { CYAN };
    vn_font::draw_centered(surf, C, 38, header, 2, 220, color.rgb565());
}

fn draw_turn_by_turn<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);

    // 1. Large maneuver icon centered-left (or centered if no speed limit badge)
    let arrow_cx = if state.speed_limit_kmh.is_some() { C - 32 } else { C };
    icons::draw_maneuver(surf, arrow_cx, 148, 52, state.maneuver);

    // 2. Speed limit badge on the right when available
    if let Some(limit) = state.speed_limit_kmh {
        icons::draw_speed_limit(surf, 366, 148, limit);
    }

    // 3. Large distance to next turn (or "Đã đến" on arrival)
    let mut dist_buf = [0u8; 16];
    let dist_str = if state.arrived || state.maneuver == Maneuver::Arrive {
        "Đã đến"
    } else {
        format_distance(state.distance_m as u32, &mut dist_buf)
    };
    let dist_color = if state.arrived { GREEN } else { WHITE };
    vn_font::draw_centered(surf, C, 224, dist_str, 5, 380, dist_color.rgb565());

    // 4. Next street name in Vietnamese Unicode (respecting circular chord)
    let street = if !state.street_name.is_empty() {
        state.street_name.as_str()
    } else {
        state.maneuver.label_vi()
    };
    let (cx0, cx1) = geom::chord(286, 314, 16);
    let chord_w = (cx1 - cx0).max(160);
    vn_font::draw_centered(surf, C, 286, street, 3, chord_w, CYAN.rgb565());

    // 5. Road intelligence row: static traffic light distance OR road sign badge
    if let Some(tl_m) = state.traffic_light_m {
        if state.next_road_sign != RoadSign::None {
            icons::draw_traffic_light_pill(surf, C - 82, 344, tl_m);
            icons::draw_road_sign_pill(surf, C + 86, 344, state.next_road_sign);
        } else {
            icons::draw_traffic_light_pill(surf, C, 344, tl_m);
        }
    } else if state.next_road_sign != RoadSign::None {
        icons::draw_road_sign_pill(surf, C, 344, state.next_road_sign);
    }

    // 6. Remaining journey distance + ETA
    let mut rem_buf = [0u8; 16];
    let mut eta_buf = [0u8; 16];
    let mut line_buf = [0u8; 40];
    let mut ln = 0usize;
    if state.remaining_m > 0 {
        ln += write_bytes(format_distance(state.remaining_m, &mut rem_buf).as_bytes(), &mut line_buf[ln..]);
    }
    if let Some(eta_s) = state.eta_seconds {
        if ln > 0 {
            ln += write_bytes(b" * ", &mut line_buf[ln..]);
        }
        ln += write_bytes(format_eta_vi(eta_s, &mut eta_buf).as_bytes(), &mut line_buf[ln..]);
    }
    if ln > 0 {
        let summary = core::str::from_utf8(&line_buf[..ln]).unwrap_or("");
        vn_font::draw_centered(surf, C, 384, summary, 2, 260, WHITE.rgb565());
    }

    // 7. Bottom route progress arc (centered at 6 o'clock, spanning 90 deg)
    if let Some(pct) = state.progress_pct {
        let total_span: u32 = 16384; // 90 deg in 16-bit turns (65536 = 360 deg)
        let start: u16 = 32768 - (total_span / 2) as u16; // 6 o'clock (32768) +/- 45 deg
        let fill: u32 = (total_span * (pct.min(100) as u32)) / 100;
        draw::arc(surf, C, C, 214, 222, start, fill.max(1), CYAN, Some(TRACK), BLACK);
    }
}

fn draw_overview<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);
    vn_font::draw_centered(surf, C, 78, "Tổng quan hành trình", 2, 300, DIM.rgb565());

    // Destination card
    draw::rrect(surf, 56, 114, SIZE - 112, 76, 18, CARD, BLACK);
    vn_font::draw_centered(surf, C, 126, "Điểm đến", 2, 260, DIM.rgb565());
    let dest = if !state.destination.is_empty() { state.destination.as_str() } else { "--" };
    vn_font::draw_centered(surf, C, 154, dest, 3, SIZE - 136, WHITE.rgb565());

    // Vietnamese instruction
    let instr = if !state.instruction_vi.is_empty() {
        state.instruction_vi.as_str()
    } else {
        state.maneuver.label_vi()
    };
    vn_font::draw_centered(surf, C, 214, instr, 2, 360, CYAN.rgb565());

    // Remaining + ETA + Speed card
    draw::rrect(surf, 56, 254, SIZE - 112, 86, 18, CARD, BLACK);
    let mut rem_buf = [0u8; 16];
    let mut eta_buf = [0u8; 16];
    let rem = format_distance(state.remaining_m, &mut rem_buf);
    vn_font::draw_str(surf, 84, 270, "Còn lại:", 2, DIM.rgb565());
    vn_font::draw_str(surf, 200, 270, rem, 2, WHITE.rgb565());

    vn_font::draw_str(surf, 84, 304, "Dự kiến:", 2, DIM.rgb565());
    let eta = state.eta_seconds.map(|s| format_eta_vi(s, &mut eta_buf)).unwrap_or("--");
    vn_font::draw_str(surf, 200, 304, eta, 2, WHITE.rgb565());

    // Road sign / speed limit line
    if let Some(lim) = state.speed_limit_kmh {
        let mut sbuf = [0u8; 24];
        let mut n = write_bytes(b"Gioi han: ", &mut sbuf);
        n += write_u32(lim as u32, &mut sbuf[n..]);
        n += write_bytes(b" km/h", &mut sbuf[n..]);
        let st = core::str::from_utf8(&sbuf[..n]).unwrap_or("");
        vn_font::draw_centered(surf, C, 360, st, 2, 300, RED.rgb565());
    }
    if state.next_road_sign != RoadSign::None {
        vn_font::draw_centered(surf, C, 390, state.next_road_sign.label_vi(), 2, 280, AMBER.rgb565());
    }
}

fn draw_status<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);
    vn_font::draw_centered(surf, C, 84, "CMF Navigator", 3, 300, WHITE.rgb565());
    vn_font::draw_centered(surf, C, 120, "v0.1.0 * Protocol CN v1", 2, 320, DIM.rgb565());

    draw::rrect(surf, 64, 160, SIZE - 128, 128, 18, CARD, BLACK);
    let mode_lbl = if state.live_ble { "BLE: Đã kết nối" } else { "Chế độ: Dữ liệu mẫu" };
    let mode_col = if state.live_ble { GREEN } else { CYAN };
    vn_font::draw_centered(surf, C, 182, mode_lbl, 2, 300, mode_col.rgb565());

    let mut pbuf = [0u8; 24];
    let mut pn = write_bytes(b"Goi BLE: ", &mut pbuf);
    pn += write_u32(state.packets_rx, &mut pbuf[pn..]);
    let pstr = core::str::from_utf8(&pbuf[..pn]).unwrap_or("");
    vn_font::draw_centered(surf, C, 218, pstr, 2, 280, WHITE.rgb565());

    vn_font::draw_centered(surf, C, 252, "Unicode TV: Bật", 2, 280, GREEN.rgb565());

    vn_font::draw_centered(surf, C, 322, "Chạm màn hình: Đổi bước", 2, 320, DIM.rgb565());
    vn_font::draw_centered(surf, C, 352, "Xoay núm: Chuyển trang", 2, 320, DIM.rgb565());
}

fn draw_page_dots<S: Surface>(surf: &mut S, screen: Screen) {
    let idx = match screen {
        Screen::TurnByTurn => 0,
        Screen::Overview => 1,
        Screen::Status => 2,
    };
    let y = 414;
    for i in 0..3 {
        let x = C + (i - 1) * 18;
        let col = if i == idx { WHITE } else { TRACK };
        draw::disc(surf, x, y, 4, col, BLACK);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use cmf_wp2_ui::Fb;

    #[test]
    fn renders_all_screens_and_mock_steps_without_panic() {
        let mut pixels = vec![0u16; (SIZE * SIZE) as usize];
        let mut state = NavState::new();

        for step in 0..crate::nav::MOCK_STEPS.len() {
            state.load_mock(step);
            for screen in [Screen::TurnByTurn, Screen::Overview, Screen::Status] {
                let mut fb = Fb::new(&mut pixels);
                let ctx = UiCtx { screen, clock: Some((8, 35)) };
                render(&mut fb, &state, &ctx);
                assert!(fb.rects > 20, "expected draw calls for step {step}, screen {screen:?}");
            }
        }
    }
}
