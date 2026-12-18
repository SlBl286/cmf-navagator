//! 466x466 round OLED canvas renderer for CMF Navigator.
//! Pure black background, high contrast, smooth anti-aliased Vietnamese TrueType text.

use crate::icons::{self, AMBER, CYAN, DIM, GREEN, RED};
use crate::nav::{
    Maneuver, NavState, RoadSign, SEG_MINOR, SEG_PRIMARY, SEG_ROUTE, SEG_SECONDARY, Screen,
    format_distance, format_eta_vi, write_bytes, write_u32,
};
use crate::vn_font::{self, FontSize};
use cmf_wp2_ui::color::{BLACK, Rgb, WHITE};
use cmf_wp2_ui::{C, SIZE, Surface, draw, geom};

const TRACK: Rgb = Rgb(36, 40, 48);
const CARD: Rgb = Rgb(20, 24, 30);

pub struct UiCtx {
    pub screen: Screen,
    /// `Some((hour_24, minute))` when our app owns the single 24h clock at the top.
    /// `None` if the firmware/simulator status bar is already drawing its own clock.
    pub clock: Option<(u8, u8)>,
}

pub fn render<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    // Pure black OLED clear
    surf.rect(0, 0, SIZE, SIZE, BLACK.rgb565());

    if !state.active {
        draw_idle(surf, state, ctx);
        return;
    }

    match ctx.screen {
        Screen::TurnByTurn => draw_turn_by_turn(surf, state, ctx),
        Screen::Map => draw_map(surf, state, ctx),
        Screen::Overview => draw_overview(surf, state, ctx),
    }

    draw_page_dots(surf, ctx.screen);
}

fn draw_idle<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);
    icons::draw_idle_compass(surf, C, 194);
    vn_font::draw_centered(surf, C, 302, "Sẵn sàng dẫn đường", FontSize::Medium, 360, WHITE, BLACK);
    vn_font::draw_centered(
        surf,
        C,
        346,
        "Mở Google Maps trên điện thoại",
        FontSize::Small,
        360,
        CYAN,
        BLACK,
    );
}

fn draw_top_bar<S: Surface>(surf: &mut S, _state: &NavState, ctx: &UiCtx) {
    // Single clean 24h clock centered comfortably below the top round bezel
    let Some((h, m)) = ctx.clock else {
        return;
    };
    let mut buf = [0u8; 8];
    let mut n = 0usize;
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
    let header = core::str::from_utf8(&buf[..n]).unwrap_or("");
    vn_font::draw_centered(surf, C, 34, header, FontSize::Small, 160, WHITE, BLACK);
}

fn draw_turn_by_turn<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);

    // 1. Live GPS speed badge on the left when available
    if let Some(spd) = state.current_speed_kmh {
        icons::draw_current_speed(surf, 100, 134, spd, state.speed_limit_kmh);
    }

    // 2. Large maneuver icon centered (or nudged if only one side badge is present)
    let arrow_cx = match (state.current_speed_kmh.is_some(), state.speed_limit_kmh.is_some()) {
        (true, false) => C + 28,
        (false, true) => C - 32,
        _ => C,
    };
    icons::draw_maneuver(surf, arrow_cx, 134, 48, state.maneuver);

    // 3. Speed limit badge on the right when available
    if let Some(limit) = state.speed_limit_kmh {
        icons::draw_speed_limit(surf, 366, 134, limit);
    }

    // 3. Huge smooth distance to next turn (or "Đã đến" on arrival)
    let mut dist_buf = [0u8; 16];
    let dist_str = if state.arrived || state.maneuver == Maneuver::Arrive {
        "Đã đến"
    } else {
        format_distance(state.distance_m as u32, &mut dist_buf)
    };
    let dist_color = if state.arrived { GREEN } else { WHITE };
    vn_font::draw_centered(surf, C, 196, dist_str, FontSize::Huge, 390, dist_color, BLACK);

    // 4. Next street name in smooth Vietnamese Unicode (respecting circular chord)
    let street = if !state.street_name.is_empty() {
        state.street_name.as_str()
    } else {
        state.maneuver.label_vi()
    };
    let (cx0, cx1) = geom::chord(274, 314, 16);
    let chord_w = (cx1 - cx0).max(180);
    vn_font::draw_centered(surf, C, 274, street, FontSize::Medium, chord_w, CYAN, BLACK);

    // 5. Road intelligence row: static traffic light distance OR road sign badge
    if let Some(tl_m) = state.traffic_light_m {
        if state.next_road_sign != RoadSign::None {
            icons::draw_traffic_light_pill(surf, C - 82, 338, tl_m);
            icons::draw_road_sign_pill(surf, C + 86, 338, state.next_road_sign);
        } else {
            icons::draw_traffic_light_pill(surf, C, 338, tl_m);
        }
    } else if state.next_road_sign != RoadSign::None {
        icons::draw_road_sign_pill(surf, C, 338, state.next_road_sign);
    }

    // 6. Remaining journey distance + traffic-colored ETA ("33 phút")
    let mut rem_buf = [0u8; 16];
    let mut eta_buf = [0u8; 24];
    let rem_str = if state.remaining_m > 0 {
        format_distance(state.remaining_m, &mut rem_buf)
    } else {
        ""
    };
    let eta_str = state.eta_seconds.map(|s| format_eta_vi(s, &mut eta_buf)).unwrap_or("");
    let eta_col = traffic_eta_color(state.remaining_m, state.eta_seconds);

    if !rem_str.is_empty() && !eta_str.is_empty() {
        let sep = " · ";
        let w_rem = vn_font::measure(rem_str, FontSize::Small);
        let w_sep = vn_font::measure(sep, FontSize::Small);
        let w_eta = vn_font::measure(eta_str, FontSize::Small);
        let start_x = C - (w_rem + w_sep + w_eta) / 2;
        vn_font::draw_str(surf, start_x, 372, rem_str, FontSize::Small, WHITE, BLACK);
        vn_font::draw_str(surf, start_x + w_rem, 372, sep, FontSize::Small, DIM, BLACK);
        vn_font::draw_str(surf, start_x + w_rem + w_sep, 372, eta_str, FontSize::Small, eta_col, BLACK);
    } else if !eta_str.is_empty() {
        vn_font::draw_centered(surf, C, 372, eta_str, FontSize::Small, 280, eta_col, BLACK);
    } else if !rem_str.is_empty() {
        vn_font::draw_centered(surf, C, 372, rem_str, FontSize::Small, 280, WHITE, BLACK);
    }

    // 7. Bottom route progress arc (centered at 6 o'clock, spanning 90 deg)
    if let Some(pct) = state.progress_pct {
        let total_span: u32 = 16384;
        let start: u16 = 32768 - (total_span / 2) as u16;
        let fill: u32 = (total_span * (pct.min(100) as u32)) / 100;
        draw::arc(surf, C, C, 214, 222, start, fill.max(1), CYAN, Some(TRACK), BLACK);
    }
}

fn draw_map<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    let hc = state.map_high_contrast;
    let bg_col = if hc { BLACK } else { Rgb(15, 21, 28) };
    surf.rect(0, 0, SIZE, SIZE, bg_col.rgb565());

    // Subtle distance reference rings (466x466 native anti-aliased)
    let ring_col = if hc { Rgb(24, 32, 42) } else { Rgb(26, 36, 48) };
    draw::ring(surf, C, C, 96, 98, ring_col, bg_col);
    draw::ring(surf, C, C, 184, 186, ring_col, bg_col);

    // Native 466x466 1:1 anti-aliased vector roads & blue route in z-order (minor -> secondary -> primary -> route)
    let seg_count = state.map_seg_count as usize;
    let segs = &state.map_segs[..seg_count];

    let minor_col = if hc { Rgb(135, 155, 175) } else { Rgb(84, 102, 122) };
    let sec_col = if hc { Rgb(232, 240, 248) } else { Rgb(164, 184, 204) };
    let pri_col = if hc { Rgb(255, 206, 68) } else { Rgb(224, 166, 56) };
    let route_glow = Rgb(48, 178, 242);
    let route_core = Rgb(38, 132, 255);

    for seg in segs {
        if seg.kind == SEG_MINOR {
            draw::line(
                surf,
                C + (seg.x0 as i32) * 2,
                C + (seg.y0 as i32) * 2,
                C + (seg.x1 as i32) * 2,
                C + (seg.y1 as i32) * 2,
                4,
                minor_col,
                bg_col,
            );
        }
    }
    for seg in segs {
        if seg.kind == SEG_SECONDARY {
            draw::line(
                surf,
                C + (seg.x0 as i32) * 2,
                C + (seg.y0 as i32) * 2,
                C + (seg.x1 as i32) * 2,
                C + (seg.y1 as i32) * 2,
                7,
                sec_col,
                bg_col,
            );
        }
    }
    for seg in segs {
        if seg.kind == SEG_PRIMARY {
            draw::line(
                surf,
                C + (seg.x0 as i32) * 2,
                C + (seg.y0 as i32) * 2,
                C + (seg.x1 as i32) * 2,
                C + (seg.y1 as i32) * 2,
                11,
                pri_col,
                bg_col,
            );
        }
    }
    for seg in segs {
        if seg.kind == SEG_ROUTE {
            let x0 = C + (seg.x0 as i32) * 2;
            let y0 = C + (seg.y0 as i32) * 2;
            let x1 = C + (seg.x1 as i32) * 2;
            let y1 = C + (seg.y1 as i32) * 2;
            draw::line(surf, x0, y0, x1, y1, 15, route_glow, bg_col);
            draw::line(surf, x0, y0, x1, y1, 9, route_core, route_glow);
        }
    }

    // Rider heading-up Google Maps blue navigation puck at center (C, C)
    draw::disc(surf, C, C, 15, WHITE, bg_col);
    draw::disc(surf, C, C, 12, route_core, WHITE);
    draw::line(surf, C, C - 8, C - 6, C + 5, 3, WHITE, route_core);
    draw::line(surf, C, C - 8, C + 6, C + 5, 3, WHITE, route_core);

    // Top 24h clock inside subtle dark pill
    if let Some((hh, mm)) = ctx.clock {
        draw::rrect(surf, C - 34, 24, 68, 28, 12, CARD, bg_col);
        let mut tbuf = [0u8; 5];
        tbuf[0] = b'0' + (hh / 10);
        tbuf[1] = b'0' + (hh % 10);
        tbuf[2] = b':';
        tbuf[3] = b'0' + (mm / 10);
        tbuf[4] = b'0' + (mm % 10);
        let tstr = core::str::from_utf8(&tbuf).unwrap_or("00:00");
        vn_font::draw_centered(surf, C, 26, tstr, FontSize::Small, 64, WHITE, CARD);
    }

    // Top Google Maps-style green turn banner
    let banner_bg = Rgb(15, 118, 78);
    let banner_sub = Rgb(212, 250, 232);
    draw::rrect(surf, 66, 58, SIZE - 132, 62, 18, banner_bg, bg_col);

    let mut dbuf = [0u8; 16];
    let dstr = if state.arrived {
        "Đã đến"
    } else {
        format_distance(state.distance_m as u32, &mut dbuf)
    };
    let mut hdr_buf = [0u8; 44];
    let mut hn = 0usize;
    hn += write_bytes(dstr.as_bytes(), &mut hdr_buf[hn..]);
    hn += write_bytes(" · ".as_bytes(), &mut hdr_buf[hn..]);
    hn += write_bytes(state.maneuver.label_vi().as_bytes(), &mut hdr_buf[hn..]);
    let hdr = core::str::from_utf8(&hdr_buf[..hn]).unwrap_or("");
    vn_font::draw_centered(surf, C, 62, hdr, FontSize::Small, SIZE - 154, WHITE, banner_bg);

    let sub = if !state.street_name.is_empty() {
        state.street_name.as_str()
    } else if state.map_seg_count == 0 {
        "Đang tải bản đồ..."
    } else {
        ""
    };
    if !sub.is_empty() {
        vn_font::draw_centered(surf, C, 90, sub, FontSize::Small, SIZE - 154, banner_sub, banner_bg);
    }

    // Bottom Google Maps / G Navigation telemetry pill: Speed + ETA + Remaining
    draw::rrect(surf, 78, 358, SIZE - 156, 48, 20, CARD, bg_col);
    let mut ebuf = [0u8; 24];
    let eta_str = state.eta_seconds.map(|s| format_eta_vi(s, &mut ebuf)).unwrap_or("");
    let eta_col = traffic_eta_color(state.remaining_m, state.eta_seconds);
    let mut rbuf = [0u8; 16];
    let rem_str = if state.remaining_m > 0 {
        format_distance(state.remaining_m, &mut rbuf)
    } else {
        ""
    };

    if let Some(spd) = state.current_speed_kmh {
        let mut sbuf = [0u8; 24];
        let mut sn = 0usize;
        sn += write_u32(spd as u32, &mut sbuf[sn..]);
        sn += write_bytes(" km/h".as_bytes(), &mut sbuf[sn..]);
        let spd_str = core::str::from_utf8(&sbuf[..sn]).unwrap_or("");
        let spd_col = match state.speed_limit_kmh {
            Some(lim) if spd > lim => RED,
            _ => CYAN,
        };
        if !eta_str.is_empty() {
            vn_font::draw_centered(surf, C - 66, 368, spd_str, FontSize::Small, 118, spd_col, CARD);
            vn_font::draw_centered(surf, C + 58, 368, eta_str, FontSize::Small, 128, eta_col, CARD);
        } else {
            vn_font::draw_centered(surf, C, 368, spd_str, FontSize::Small, 220, spd_col, CARD);
        }
    } else if !eta_str.is_empty() && !rem_str.is_empty() {
        vn_font::draw_centered(surf, C - 58, 368, eta_str, FontSize::Small, 130, eta_col, CARD);
        vn_font::draw_centered(surf, C + 68, 368, rem_str, FontSize::Small, 108, WHITE, CARD);
    } else if !eta_str.is_empty() {
        vn_font::draw_centered(surf, C, 368, eta_str, FontSize::Small, 220, eta_col, CARD);
    } else if !rem_str.is_empty() {
        vn_font::draw_centered(surf, C, 368, rem_str, FontSize::Small, 220, WHITE, CARD);
    }
}

fn draw_overview<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);
    vn_font::draw_centered(surf, C, 68, "Tổng quan hành trình", FontSize::Small, 320, DIM, BLACK);

    // Destination / target road card (Google Maps notifications omit final POI name, so fall back to street)
    draw::rrect(surf, 52, 108, SIZE - 104, 86, 18, CARD, BLACK);
    let (card_lbl, card_val) = if !state.destination.is_empty() {
        ("Điểm đến", state.destination.as_str())
    } else if !state.street_name.is_empty() {
        ("Đường tiếp theo", state.street_name.as_str())
    } else {
        ("Điểm đến", "--")
    };
    vn_font::draw_centered(surf, C, 114, card_lbl, FontSize::Small, 260, DIM, CARD);
    vn_font::draw_centered(surf, C, 146, card_val, FontSize::Medium, SIZE - 128, WHITE, CARD);

    // Vietnamese instruction
    let instr = if !state.instruction_vi.is_empty() {
        state.instruction_vi.as_str()
    } else {
        state.maneuver.label_vi()
    };
    vn_font::draw_centered(surf, C, 208, instr, FontSize::Small, 370, CYAN, BLACK);

    // Remaining + ETA card
    draw::rrect(surf, 52, 250, SIZE - 104, 92, 18, CARD, BLACK);
    let mut rem_buf = [0u8; 16];
    let mut eta_buf = [0u8; 24];
    let rem = format_distance(state.remaining_m, &mut rem_buf);
    vn_font::draw_str(surf, 80, 260, "Còn lại:", FontSize::Small, DIM, CARD);
    vn_font::draw_str(surf, 194, 260, rem, FontSize::Small, WHITE, CARD);

    vn_font::draw_str(surf, 80, 298, "Dự kiến:", FontSize::Small, DIM, CARD);
    let eta = state.eta_seconds.map(|s| format_eta_vi(s, &mut eta_buf)).unwrap_or("--");
    let eta_col = traffic_eta_color(state.remaining_m, state.eta_seconds);
    vn_font::draw_str(surf, 194, 298, eta, FontSize::Small, eta_col, CARD);

    // Road sign / speed limit line
    if let Some(lim) = state.speed_limit_kmh {
        let mut sbuf = [0u8; 28];
        let mut n = write_bytes("Giới hạn: ".as_bytes(), &mut sbuf);
        n += write_u32(lim as u32, &mut sbuf[n..]);
        n += write_bytes(b" km/h", &mut sbuf[n..]);
        let st = core::str::from_utf8(&sbuf[..n]).unwrap_or("");
        vn_font::draw_centered(surf, C, 354, st, FontSize::Small, 300, RED, BLACK);
    }
    if state.next_road_sign != RoadSign::None {
        vn_font::draw_centered(surf, C, 384, state.next_road_sign.label_vi(), FontSize::Small, 280, AMBER, BLACK);
    }
}

/// Estimates traffic congestion severity from Google Maps remaining distance & ETA.
/// Normal (>= 22 km/h) -> WHITE, Moderate congestion (12..21 km/h) -> AMBER, Heavy (< 12 km/h) -> RED.
fn traffic_eta_color(remaining_m: u32, eta_seconds: Option<u16>) -> Rgb {
    let Some(eta_s) = eta_seconds else {
        return WHITE;
    };
    if remaining_m < 500 || eta_s < 120 {
        return WHITE;
    }
    let avg_kmh = (remaining_m as u64 * 36) / (eta_s as u64 * 10);
    if avg_kmh < 12 {
        RED
    } else if avg_kmh < 22 {
        AMBER
    } else {
        WHITE
    }
}

fn draw_page_dots<S: Surface>(surf: &mut S, screen: Screen) {
    let idx = match screen {
        Screen::TurnByTurn => 0,
        Screen::Map => 1,
        Screen::Overview => 2,
    };
    let y = 418;
    for i in 0..3 {
        let x = C + (i - 1) * 16;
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

        // Idle screen (no active route)
        {
            let mut fb = Fb::new(&mut pixels);
            let ctx = UiCtx { screen: Screen::TurnByTurn, clock: Some((23, 55)) };
            render(&mut fb, &state, &ctx);
            assert!(fb.rects > 20, "expected draw calls for idle screen");
        }

        for step in 0..crate::nav::MOCK_STEPS.len() {
            state.load_mock(step);
            for screen in [Screen::TurnByTurn, Screen::Map, Screen::Overview] {
                let mut fb = Fb::new(&mut pixels);
                let ctx = UiCtx { screen, clock: Some((8, 35)) };
                render(&mut fb, &state, &ctx);
                assert!(fb.rects > 20, "expected draw calls for step {step}, screen {screen:?}");
            }
        }
    }
}
