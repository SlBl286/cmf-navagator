//! 466x466 round OLED canvas renderer for CMF Navigator.
//! Flat Material Google Maps Dark aesthetic, pure black OLED background, high-density glanceable layout.

use crate::icons::{
    self, AMBER, DIM, GMAP_GREEN, GMAP_GREEN_ACCENT, GMAP_GREEN_LIGHT, GMAP_OUTLINE, GMAP_SURFACE,
    GREEN, RED,
};
use crate::nav::{
    Maneuver, NavState, RoadSign, SEG_MINOR, SEG_PRIMARY, SEG_ROUTE, SEG_SECONDARY, Screen,
    format_distance, format_eta_vi, write_bytes, write_u32,
};
use crate::vn_font::{self, FontSize};
use cmf_wp2_ui::color::{BLACK, Rgb, WHITE};
use cmf_wp2_ui::{C, SIZE, Surface, draw};

const TRACK: Rgb = GMAP_OUTLINE;
const CARD: Rgb = GMAP_SURFACE;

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
    vn_font::draw_centered(surf, C, 294, "Sẵn sàng dẫn đường", FontSize::Medium, 360, WHITE, BLACK);
    vn_font::draw_centered(
        surf,
        C,
        338,
        "Mở Google Maps trên điện thoại",
        FontSize::Small,
        360,
        DIM,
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
    vn_font::draw_centered(surf, C, 24, header, FontSize::Small, 140, WHITE, BLACK);
}

/// Draws text centered on 1 `Medium` line if it fits, or splits cleanly onto 2 `Small` lines.
#[allow(clippy::too_many_arguments)]
fn draw_wrapped_text<S: Surface>(
    surf: &mut S,
    cx: i32,
    box_y: i32,
    box_h: i32,
    text: &str,
    max_w: i32,
    fg: Rgb,
    bg: Rgb,
) {
    if vn_font::measure(text, FontSize::Medium) <= max_w {
        vn_font::draw_centered(surf, cx, box_y + (box_h - 30) / 2 - 2, text, FontSize::Medium, max_w, fg, bg);
        return;
    }
    if vn_font::measure(text, FontSize::Small) <= max_w {
        vn_font::draw_centered(surf, cx, box_y + (box_h - 22) / 2 - 2, text, FontSize::Small, max_w, fg, bg);
        return;
    }

    // Find best whitespace split point near the middle that keeps line 1 within max_w
    let mut best_split: Option<usize> = None;
    for (idx, ch) in text.char_indices() {
        if ch == ' ' && idx > 0 {
            let candidate = &text[..idx];
            if vn_font::measure(candidate, FontSize::Small) <= max_w {
                best_split = Some(idx);
            } else {
                break;
            }
        }
    }

    if let Some(sp) = best_split {
        let l1 = text[..sp].trim();
        let l2 = text[sp + 1..].trim();
        let top_y = box_y + (box_h - 50) / 2;
        vn_font::draw_centered(surf, cx, top_y, l1, FontSize::Small, max_w, fg, bg);
        vn_font::draw_centered(surf, cx, top_y + 26, l2, FontSize::Small, max_w, fg, bg);
    } else {
        vn_font::draw_centered(surf, cx, box_y + (box_h - 22) / 2 - 2, text, FontSize::Small, max_w, fg, bg);
    }
}

fn draw_turn_by_turn<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);

    // 1. Classic centered top row: Speed (left) | Large Maneuver Arrow (center) | Speed Limit (right)
    if let Some(spd) = state.current_speed_kmh {
        icons::draw_current_speed(surf, 100, 114, spd, state.speed_limit_kmh);
    }
    let arrow_cx = match (state.current_speed_kmh.is_some(), state.speed_limit_kmh.is_some()) {
        (true, false) => C + 24,
        (false, true) => C - 24,
        _ => C,
    };
    icons::draw_maneuver(surf, arrow_cx, 114, 44, state.maneuver);
    if let Some(limit) = state.speed_limit_kmh {
        icons::draw_speed_limit(surf, 366, 114, limit);
    }

    // 2. Huge centered distance to next turn (or "Đã đến" on arrival)
    let mut dist_buf = [0u8; 16];
    let dist_str = if state.arrived || state.maneuver == Maneuver::Arrive {
        "Đã đến"
    } else {
        format_distance(state.distance_m as u32, &mut dist_buf)
    };
    let dist_color = if state.arrived { GREEN } else { WHITE };
    vn_font::draw_centered(surf, C, 166, dist_str, FontSize::Huge, 390, dist_color, BLACK);

    // 3. Centered Vietnamese street name (auto 1-line Medium or 2-line Small so long names never cut off)
    let street = if !state.street_name.is_empty() {
        state.street_name.as_str()
    } else {
        state.maneuver.label_vi()
    };
    draw_wrapped_text(surf, C, 230, 56, street, 396, GMAP_GREEN_LIGHT, BLACK);

    // 4. Contextual pill row (y = 308): Road alert OR Next Step ("Sau đó [mini arrow] 150 m")
    if let Some(tl_m) = state.traffic_light_m {
        if state.next_road_sign != RoadSign::None {
            icons::draw_traffic_light_pill(surf, C - 82, 308, tl_m);
            icons::draw_road_sign_pill(surf, C + 86, 308, state.next_road_sign);
        } else {
            icons::draw_traffic_light_pill(surf, C, 308, tl_m);
        }
    } else if state.next_road_sign != RoadSign::None {
        icons::draw_road_sign_pill(surf, C, 308, state.next_road_sign);
    } else if state.next_maneuver != Maneuver::None {
        icons::draw_next_step_pill(surf, C, 308, state.next_maneuver, state.next_distance_m);
    }

    // 5. Remaining distance · Traffic-colored ETA duration ("3.5 km · 10 phút")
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
        vn_font::draw_str(surf, start_x, 340, rem_str, FontSize::Small, WHITE, BLACK);
        vn_font::draw_str(surf, start_x + w_rem, 340, sep, FontSize::Small, DIM, BLACK);
        vn_font::draw_str(surf, start_x + w_rem + w_sep, 340, eta_str, FontSize::Small, eta_col, BLACK);
    } else if !eta_str.is_empty() {
        vn_font::draw_centered(surf, C, 340, eta_str, FontSize::Small, 280, eta_col, BLACK);
    } else if !rem_str.is_empty() {
        vn_font::draw_centered(surf, C, 340, rem_str, FontSize::Small, 280, WHITE, BLACK);
    }

    // 6. Estimated arrival clock ("Đến 23:40") computed from live 24h watch clock + ETA seconds
    if let (Some((hh, mm)), Some(eta_s)) = (ctx.clock, state.eta_seconds) {
        if eta_s > 0 {
            let add_min = (eta_s as u32 + 30) / 60;
            let total_min = (hh as u32 * 60 + mm as u32 + add_min) % (24 * 60);
            let arr_h = (total_min / 60) as u8;
            let arr_m = (total_min % 60) as u8;
            let mut abuf = [0u8; 20];
            let mut an = write_bytes("Đến ".as_bytes(), &mut abuf);
            abuf[an] = b'0' + (arr_h / 10);
            abuf[an + 1] = b'0' + (arr_h % 10);
            abuf[an + 2] = b':';
            abuf[an + 3] = b'0' + (arr_m / 10);
            abuf[an + 4] = b'0' + (arr_m % 10);
            an += 5;
            let astr = core::str::from_utf8(&abuf[..an]).unwrap_or("");
            vn_font::draw_centered(surf, C, 368, astr, FontSize::Small, 220, DIM, BLACK);
        }
    }

    // 7. Bottom route progress arc (centered at 6 o'clock, spanning 90 deg)
    if let Some(pct) = state.progress_pct {
        let total_span: u32 = 16384;
        let start: u16 = 32768 - (total_span / 2) as u16;
        let fill: u32 = (total_span * (pct.min(100) as u32)) / 100;
        draw::arc(surf, C, C, 214, 222, start, fill.max(1), GMAP_GREEN_ACCENT, Some(TRACK), BLACK);
    }
}

fn draw_map<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    let hc = state.map_high_contrast;
    // Flat Google Maps Dark Mode charcoal canvas (zero navy/cyan tint)
    let bg_col = if hc { BLACK } else { Rgb(30, 32, 36) };
    surf.rect(0, 0, SIZE, SIZE, bg_col.rgb565());

    // Native 466x466 1:1 anti-aliased vector roads & Google Maps route in z-order (minor -> secondary -> primary -> route)
    let seg_count = state.map_seg_count as usize;
    let segs = &state.map_segs[..seg_count];

    let minor_col = if hc { Rgb(130, 134, 140) } else { Rgb(66, 70, 76) };
    let sec_col = if hc { Rgb(224, 228, 232) } else { Rgb(126, 132, 140) };
    let pri_col = if hc { Rgb(251, 188, 4) } else { Rgb(224, 170, 54) };
    let route_border = Rgb(138, 180, 248);
    let route_core = Rgb(66, 133, 244);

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
            draw::line(surf, x0, y0, x1, y1, 13, route_border, bg_col);
            draw::line(surf, x0, y0, x1, y1, 9, route_core, route_border);
        }
    }

    // Rider heading-up Google Maps blue navigation puck at center (C, C)
    draw::disc(surf, C, C, 15, WHITE, bg_col);
    draw::disc(surf, C, C, 12, route_core, WHITE);
    draw::line(surf, C, C - 8, C - 6, C + 5, 3, WHITE, route_core);
    draw::line(surf, C, C - 8, C + 6, C + 5, 3, WHITE, route_core);

    // Subtle radius scale badge on left edge (e.g. "320m")
    if state.map_radius_m > 0 {
        let mut sc_buf = [0u8; 12];
        let mut n = write_u32(state.map_radius_m as u32, &mut sc_buf);
        n += write_bytes(b"m", &mut sc_buf[n..]);
        let sc_str = core::str::from_utf8(&sc_buf[..n]).unwrap_or("");
        draw::rrect(surf, 16, C - 14, 62, 26, 10, CARD, bg_col);
        vn_font::draw_centered(surf, 47, C - 13, sc_str, FontSize::Small, 58, DIM, CARD);
    }

    // Top 24h clock inside compact dark pill
    if let Some((hh, mm)) = ctx.clock {
        draw::rrect(surf, C - 34, 16, 68, 26, 11, CARD, bg_col);
        let mut tbuf = [0u8; 5];
        tbuf[0] = b'0' + (hh / 10);
        tbuf[1] = b'0' + (hh % 10);
        tbuf[2] = b':';
        tbuf[3] = b'0' + (mm / 10);
        tbuf[4] = b'0' + (mm % 10);
        let tstr = core::str::from_utf8(&tbuf).unwrap_or("00:00");
        vn_font::draw_centered(surf, C, 17, tstr, FontSize::Small, 64, WHITE, CARD);
    }

    // Compact top Google Maps flat emerald turn banner (leaves max room for map)
    let banner_bg = GMAP_GREEN;
    let banner_sub = Rgb(230, 244, 234);
    draw::rrect(surf, 62, 46, SIZE - 124, 56, 16, banner_bg, bg_col);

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
    vn_font::draw_centered(surf, C, 49, hdr, FontSize::Small, SIZE - 144, WHITE, banner_bg);

    let sub = if !state.street_name.is_empty() {
        state.street_name.as_str()
    } else if state.map_seg_count == 0 {
        "Đang tải bản đồ..."
    } else {
        ""
    };
    if !sub.is_empty() {
        vn_font::draw_centered(surf, C, 75, sub, FontSize::Small, SIZE - 144, banner_sub, banner_bg);
    }

    // Compact bottom Google Maps telemetry pill: Speed · ETA (traffic color) · Remaining
    draw::rrect(surf, 68, 362, SIZE - 136, 44, 18, CARD, bg_col);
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
        let mut sbuf = [0u8; 16];
        let mut sn = 0usize;
        sn += write_u32(spd as u32, &mut sbuf[sn..]);
        sn += write_bytes(" km/h".as_bytes(), &mut sbuf[sn..]);
        let spd_str = core::str::from_utf8(&sbuf[..sn]).unwrap_or("");
        let spd_col = match state.speed_limit_kmh {
            Some(lim) if spd > lim => RED,
            _ => WHITE,
        };
        if !eta_str.is_empty() && !rem_str.is_empty() {
            vn_font::draw_centered(surf, C - 96, 371, spd_str, FontSize::Small, 96, spd_col, CARD);
            vn_font::draw_centered(surf, C + 4, 371, eta_str, FontSize::Small, 100, eta_col, CARD);
            vn_font::draw_centered(surf, C + 102, 371, rem_str, FontSize::Small, 86, DIM, CARD);
        } else if !eta_str.is_empty() {
            vn_font::draw_centered(surf, C - 66, 371, spd_str, FontSize::Small, 120, spd_col, CARD);
            vn_font::draw_centered(surf, C + 62, 371, eta_str, FontSize::Small, 130, eta_col, CARD);
        } else {
            vn_font::draw_centered(surf, C, 371, spd_str, FontSize::Small, 220, spd_col, CARD);
        }
    } else if !eta_str.is_empty() && !rem_str.is_empty() {
        vn_font::draw_centered(surf, C - 58, 371, eta_str, FontSize::Small, 130, eta_col, CARD);
        vn_font::draw_centered(surf, C + 68, 371, rem_str, FontSize::Small, 110, WHITE, CARD);
    } else if !eta_str.is_empty() {
        vn_font::draw_centered(surf, C, 371, eta_str, FontSize::Small, 220, eta_col, CARD);
    } else if !rem_str.is_empty() {
        vn_font::draw_centered(surf, C, 371, rem_str, FontSize::Small, 220, WHITE, CARD);
    }
}

fn draw_overview<S: Surface>(surf: &mut S, state: &NavState, ctx: &UiCtx) {
    draw_top_bar(surf, state, ctx);
    vn_font::draw_centered(surf, C, 56, "Tổng quan hành trình", FontSize::Small, 320, DIM, BLACK);

    // Destination / Next Street card (y = 88..162)
    draw::rrect(surf, 46, 88, SIZE - 92, 74, 16, CARD, BLACK);
    let (card_lbl, card_val) = if !state.destination.is_empty() {
        ("Điểm đến", state.destination.as_str())
    } else if !state.street_name.is_empty() {
        ("Đường tiếp theo", state.street_name.as_str())
    } else {
        ("Điểm đến", "--")
    };
    vn_font::draw_centered(surf, C, 92, card_lbl, FontSize::Small, 260, DIM, CARD);
    vn_font::draw_centered(surf, C, 120, card_val, FontSize::Medium, SIZE - 116, WHITE, CARD);

    // Full Vietnamese instruction (y = 170..220, auto-wraps up to 2 lines)
    let instr = if !state.instruction_vi.is_empty() {
        state.instruction_vi.as_str()
    } else {
        state.maneuver.label_vi()
    };
    draw_wrapped_text(surf, C, 168, 52, instr, SIZE - 72, GMAP_GREEN_LIGHT, BLACK);

    // 2x2 Flat Stats Grid (y = 228..354)
    let tile_w = 180;
    let tile_h = 58;
    let left_x = C - tile_w - 6;
    let right_x = C + 6;

    // Top-left: Remaining
    draw::rrect(surf, left_x, 228, tile_w, tile_h, 14, CARD, BLACK);
    let mut rem_buf = [0u8; 16];
    let rem = format_distance(state.remaining_m, &mut rem_buf);
    vn_font::draw_centered(surf, left_x + tile_w / 2, 232, "Còn lại", FontSize::Small, tile_w - 16, DIM, CARD);
    vn_font::draw_centered(surf, left_x + tile_w / 2, 256, rem, FontSize::Small, tile_w - 16, WHITE, CARD);

    // Top-right: ETA (traffic color)
    draw::rrect(surf, right_x, 228, tile_w, tile_h, 14, CARD, BLACK);
    let mut eta_buf = [0u8; 24];
    let eta = state.eta_seconds.map(|s| format_eta_vi(s, &mut eta_buf)).unwrap_or("--");
    let eta_col = traffic_eta_color(state.remaining_m, state.eta_seconds);
    vn_font::draw_centered(surf, right_x + tile_w / 2, 232, "Dự kiến", FontSize::Small, tile_w - 16, DIM, CARD);
    vn_font::draw_centered(surf, right_x + tile_w / 2, 256, eta, FontSize::Small, tile_w - 16, eta_col, CARD);

    // Bottom-left: Current Speed
    draw::rrect(surf, left_x, 294, tile_w, tile_h, 14, CARD, BLACK);
    let mut sbuf = [0u8; 16];
    let spd_txt = match state.current_speed_kmh {
        Some(s) => {
            let mut n = write_u32(s as u32, &mut sbuf);
            n += write_bytes(" km/h".as_bytes(), &mut sbuf[n..]);
            core::str::from_utf8(&sbuf[..n]).unwrap_or("--")
        }
        None => "--",
    };
    vn_font::draw_centered(surf, left_x + tile_w / 2, 298, "Tốc độ", FontSize::Small, tile_w - 16, DIM, CARD);
    vn_font::draw_centered(surf, left_x + tile_w / 2, 322, spd_txt, FontSize::Small, tile_w - 16, WHITE, CARD);

    // Bottom-right: Speed Limit
    draw::rrect(surf, right_x, 294, tile_w, tile_h, 14, CARD, BLACK);
    let mut lbuf = [0u8; 16];
    let lim_txt = match state.speed_limit_kmh {
        Some(l) => {
            let mut n = write_u32(l as u32, &mut lbuf);
            n += write_bytes(" km/h".as_bytes(), &mut lbuf[n..]);
            core::str::from_utf8(&lbuf[..n]).unwrap_or("--")
        }
        None => "--",
    };
    vn_font::draw_centered(surf, right_x + tile_w / 2, 298, "Giới hạn", FontSize::Small, tile_w - 16, DIM, CARD);
    vn_font::draw_centered(
        surf,
        right_x + tile_w / 2,
        322,
        lim_txt,
        FontSize::Small,
        tile_w - 16,
        if state.speed_limit_kmh.is_some() { RED } else { DIM },
        CARD,
    );

    if state.next_road_sign != RoadSign::None {
        icons::draw_road_sign_pill(surf, C, 380, state.next_road_sign);
    }
}

/// Estimates traffic congestion severity from Google Maps remaining distance & ETA.
/// Normal (>= 22 km/h) -> Google Green, Moderate (12..21 km/h) -> Google Amber, Heavy (< 12 km/h) -> Google Red.
fn traffic_eta_color(remaining_m: u32, eta_seconds: Option<u16>) -> Rgb {
    let Some(eta_s) = eta_seconds else {
        return GMAP_GREEN_LIGHT;
    };
    if remaining_m < 500 || eta_s < 120 {
        return GMAP_GREEN_LIGHT;
    }
    let avg_kmh = (remaining_m as u64 * 36) / (eta_s as u64 * 10);
    if avg_kmh < 12 {
        RED
    } else if avg_kmh < 22 {
        AMBER
    } else {
        GMAP_GREEN_LIGHT
    }
}

fn draw_page_dots<S: Surface>(surf: &mut S, screen: Screen) {
    let idx = match screen {
        Screen::TurnByTurn => 0,
        Screen::Map => 1,
        Screen::Overview => 2,
    };
    let y = 420;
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
