//! Procedural high-contrast vector icons for CMF Navigator (466x466 round OLED).
//! Drawn via `cmf_wp2_ui::draw` primitives (fixed-point, zero heap, tiny flash footprint).

use crate::nav::{Maneuver, RoadSign};
use crate::vn_font::{self, FontSize};
use cmf_wp2_ui::color::{BLACK, Rgb, WHITE};
use cmf_wp2_ui::{Surface, draw};

pub const CYAN: Rgb = Rgb(0, 212, 255);
pub const CYAN_DARK: Rgb = Rgb(14, 58, 74);
pub const AMBER: Rgb = Rgb(255, 190, 20);
pub const RED: Rgb = Rgb(232, 48, 48);
pub const GREEN: Rgb = Rgb(50, 220, 110);
pub const DIM: Rgb = Rgb(120, 128, 138);

/// Draws a sleek navigation compass + radar graphic for the idle (no active route) screen.
pub fn draw_idle_compass<S: Surface>(surf: &mut S, cx: i32, cy: i32) {
    // Subtle outer radar rings
    draw::ring(surf, cx, cy, 86, 89, CYAN_DARK, BLACK);
    draw::ring(surf, cx, cy, 58, 61, CYAN_DARK, BLACK);

    // Inner dark circular badge
    draw::disc(surf, cx, cy, 54, Rgb(12, 26, 36), BLACK);
    draw::ring(surf, cx, cy, 52, 55, CYAN, BLACK);

    // 4 cardinal compass ticks (N, E, S, W)
    draw::line(surf, cx, cy - 86, cx, cy - 72, 4, CYAN, BLACK);
    draw::line(surf, cx, cy + 72, cx, cy + 86, 4, DIM, BLACK);
    draw::line(surf, cx - 86, cy, cx - 72, cy, 4, DIM, BLACK);
    draw::line(surf, cx + 72, cy, cx + 86, cy, 4, DIM, BLACK);

    // Bold navigation chevron pointing up-right / north inside the compass
    draw::line(surf, cx, cy - 34, cx - 24, cy + 24, 7, CYAN, BLACK);
    draw::line(surf, cx, cy - 34, cx + 24, cy + 24, 7, WHITE, BLACK);
    draw::line(surf, cx - 24, cy + 24, cx, cy + 10, 6, CYAN, BLACK);
    draw::line(surf, cx + 24, cy + 24, cx, cy + 10, 6, WHITE, BLACK);
    draw::disc(surf, cx, cy - 34, 4, WHITE, BLACK);

    // Small glowing destination satellite dot on the outer ring (top-right)
    draw::disc(surf, cx + 62, cy - 62, 7, GREEN, BLACK);
}

/// Draws a large, high-contrast maneuver arrow centered at `(cx, cy)` with radius ~`r`.
pub fn draw_maneuver<S: Surface>(surf: &mut S, cx: i32, cy: i32, r: i32, m: Maneuver) {
    let fg = match m {
        Maneuver::Arrive => GREEN,
        Maneuver::OffRoute => AMBER,
        Maneuver::None => DIM,
        _ => WHITE,
    };
    let w = (r / 4).max(8);

    match m {
        Maneuver::Straight | Maneuver::None => {
            // Vertical shaft + upward chevron
            draw::line(surf, cx, cy + r, cx, cy - r + 10, w, fg, BLACK);
            draw_arrowhead(surf, cx, cy - r, 0, -1, r / 2, w, fg);
        }
        Maneuver::Left => {
            // Stem up, turn 90 deg left
            let jy = cy - r / 6;
            draw::line(surf, cx + r / 4, cy + r, cx + r / 4, jy, w, fg, BLACK);
            draw::disc(surf, cx + r / 4, jy, w / 2, fg, BLACK);
            draw::line(surf, cx + r / 4, jy, cx - r + 12, jy, w, fg, BLACK);
            draw_arrowhead(surf, cx - r, jy, -1, 0, r / 2, w, fg);
        }
        Maneuver::Right => {
            // Stem up, turn 90 deg right
            let jy = cy - r / 6;
            draw::line(surf, cx - r / 4, cy + r, cx - r / 4, jy, w, fg, BLACK);
            draw::disc(surf, cx - r / 4, jy, w / 2, fg, BLACK);
            draw::line(surf, cx - r / 4, jy, cx + r - 12, jy, w, fg, BLACK);
            draw_arrowhead(surf, cx + r, jy, 1, 0, r / 2, w, fg);
        }
        Maneuver::SlightLeft | Maneuver::KeepLeft => {
            draw::line(surf, cx + r / 5, cy + r, cx + r / 5, cy, w, fg, BLACK);
            draw::disc(surf, cx + r / 5, cy, w / 2, fg, BLACK);
            draw::line(surf, cx + r / 5, cy, cx - r / 2, cy - r + 12, w, fg, BLACK);
            draw_arrowhead(surf, cx - r / 2 - 4, cy - r + 6, -1, -1, r / 2, w, fg);
        }
        Maneuver::SlightRight | Maneuver::KeepRight => {
            draw::line(surf, cx - r / 5, cy + r, cx - r / 5, cy, w, fg, BLACK);
            draw::disc(surf, cx - r / 5, cy, w / 2, fg, BLACK);
            draw::line(surf, cx - r / 5, cy, cx + r / 2, cy - r + 12, w, fg, BLACK);
            draw_arrowhead(surf, cx + r / 2 + 4, cy - r + 6, 1, -1, r / 2, w, fg);
        }
        Maneuver::SharpLeft => {
            let jy = cy - r / 2;
            draw::line(surf, cx + r / 3, cy + r, cx + r / 3, jy, w, fg, BLACK);
            draw::disc(surf, cx + r / 3, jy, w / 2, fg, BLACK);
            draw::line(surf, cx + r / 3, jy, cx - r / 2, cy + r / 4, w, fg, BLACK);
            draw_arrowhead(surf, cx - r / 2 - 6, cy + r / 4 + 6, -1, 1, r / 2, w, fg);
        }
        Maneuver::SharpRight => {
            let jy = cy - r / 2;
            draw::line(surf, cx - r / 3, cy + r, cx - r / 3, jy, w, fg, BLACK);
            draw::disc(surf, cx - r / 3, jy, w / 2, fg, BLACK);
            draw::line(surf, cx - r / 3, jy, cx + r / 2, cy + r / 4, w, fg, BLACK);
            draw_arrowhead(surf, cx + r / 2 + 6, cy + r / 4 + 6, 1, 1, r / 2, w, fg);
        }
        Maneuver::UTurnLeft | Maneuver::UTurnRight => {
            let dir = if m == Maneuver::UTurnLeft { -1 } else { 1 };
            let span = r / 2;
            let top = cy - r / 2;
            draw::line(surf, cx - dir * span, cy + r, cx - dir * span, top, w, fg, BLACK);
            draw::line(surf, cx - dir * span, top, cx + dir * span, top, w, fg, BLACK);
            draw::line(surf, cx + dir * span, top, cx + dir * span, cy + r / 3, w, fg, BLACK);
            draw::disc(surf, cx - dir * span, top, w / 2, fg, BLACK);
            draw::disc(surf, cx + dir * span, top, w / 2, fg, BLACK);
            draw_arrowhead(surf, cx + dir * span, cy + r / 2 + 6, 0, 1, r / 2, w, fg);
        }
        Maneuver::Roundabout => {
            // Central ring + entry stem + exit arrow up-right
            let ring_r = r / 2;
            draw::ring(surf, cx, cy, ring_r - w / 2, ring_r + w / 2, fg, BLACK);
            draw::line(surf, cx, cy + r, cx, cy + ring_r, w, fg, BLACK);
            draw::line(surf, cx, cy - ring_r, cx, cy - r + 10, w, fg, BLACK);
            draw_arrowhead(surf, cx, cy - r, 0, -1, (r * 2) / 5, w, fg);
        }
        Maneuver::Arrive => {
            // Checkered/destination pin
            draw::disc(surf, cx, cy - r / 5, r / 2, GREEN, BLACK);
            draw::disc(surf, cx, cy - r / 5, r / 5, BLACK, GREEN);
            draw::line(surf, cx - r / 3, cy + r / 8, cx, cy + r - 4, w / 2 + 2, GREEN, BLACK);
            draw::line(surf, cx + r / 3, cy + r / 8, cx, cy + r - 4, w / 2 + 2, GREEN, BLACK);
        }
        Maneuver::OffRoute => {
            draw::ring(surf, cx, cy, r - w, r, AMBER, BLACK);
            draw::line(surf, cx, cy - r / 2, cx, cy + r / 8, w, AMBER, BLACK);
            draw::disc(surf, cx, cy + r / 2 - 4, w / 2, AMBER, BLACK);
        }
    }
}

fn draw_arrowhead<S: Surface>(surf: &mut S, tip_x: i32, tip_y: i32, dx: i32, dy: i32, size: i32, w: i32, fg: Rgb) {
    // Two angled wings forming a bold chevron at the arrow tip
    let (w1x, w1y, w2x, w2y) = match (dx, dy) {
        (0, -1) => (tip_x - size, tip_y + size, tip_x + size, tip_y + size),
        (0, 1) => (tip_x - size, tip_y - size, tip_x + size, tip_y - size),
        (-1, 0) => (tip_x + size, tip_y - size, tip_x + size, tip_y + size),
        (1, 0) => (tip_x - size, tip_y - size, tip_x - size, tip_y + size),
        (-1, -1) => (tip_x + size, tip_y + size / 6, tip_x + size / 6, tip_y + size),
        (1, -1) => (tip_x - size, tip_y + size / 6, tip_x - size / 6, tip_y + size),
        (-1, 1) => (tip_x + size, tip_y - size / 6, tip_x + size / 6, tip_y - size),
        _ => (tip_x - size, tip_y - size / 6, tip_x - size / 6, tip_y - size),
    };
    draw::line(surf, tip_x, tip_y, w1x, w1y, w, fg, BLACK);
    draw::line(surf, tip_x, tip_y, w2x, w2y, w, fg, BLACK);
    draw::disc(surf, tip_x, tip_y, w / 2, fg, BLACK);
}

/// Draws a compact live GPS speed badge (dark pill with bold km/h number).
pub fn draw_current_speed<S: Surface>(surf: &mut S, cx: i32, cy: i32, kmh: u8, limit: Option<u8>) {
    let over = limit.is_some_and(|l| l > 0 && kmh > l);
    let ring_col = if over { RED } else { CYAN_DARK };
    let txt_col = if over { RED } else { WHITE };
    let bg = Rgb(18, 22, 28);
    draw::disc(surf, cx, cy, 34, ring_col, BLACK);
    draw::disc(surf, cx, cy, 31, bg, ring_col);
    let mut buf = [0u8; 8];
    let n = crate::nav::write_u32(kmh as u32, &mut buf);
    let txt = core::str::from_utf8(&buf[..n]).unwrap_or("");
    vn_font::draw_centered(surf, cx, cy - 22, txt, FontSize::Medium, 56, txt_col, bg);
    vn_font::draw_centered(surf, cx, cy + 8, "km/h", FontSize::Small, 56, DIM, bg);
}

/// Draws a standard Vietnamese speed limit sign (red ring, white interior, black digits).
pub fn draw_speed_limit<S: Surface>(surf: &mut S, cx: i32, cy: i32, limit: u8) {
    draw::disc(surf, cx, cy, 34, RED, BLACK);
    draw::disc(surf, cx, cy, 26, WHITE, RED);
    let mut buf = [0u8; 10];
    let n = crate::nav::write_u32(limit as u32, &mut buf);
    let txt = core::str::from_utf8(&buf[..n]).unwrap_or("");
    vn_font::draw_centered(surf, cx, cy - 20, txt, FontSize::Medium, 48, BLACK, WHITE);
}

/// Draws a static traffic light location indicator (pill with signal housing + distance).
/// Note: Intentionally monochrome/neutral lights — never implies live red/green state!
pub fn draw_traffic_light_pill<S: Surface>(surf: &mut S, cx: i32, cy: i32, dist_m: u16) {
    let w = 138;
    let h = 40;
    let x0 = cx - w / 2;
    let y0 = cy - h / 2;
    let bg = Rgb(28, 32, 38);
    draw::rrect(surf, x0, y0, w, h, 20, bg, BLACK);

    // Mini traffic-light housing icon (3 neutral dots inside dark vertical frame)
    let ix = x0 + 24;
    draw::rrect(surf, ix - 8, cy - 14, 16, 28, 5, Rgb(65, 72, 82), bg);
    draw::disc(surf, ix, cy - 8, 3, AMBER, Rgb(65, 72, 82));
    draw::disc(surf, ix, cy, 3, AMBER, Rgb(65, 72, 82));
    draw::disc(surf, ix, cy + 8, 3, AMBER, Rgb(65, 72, 82));

    let mut buf = [0u8; 16];
    let txt = crate::nav::format_distance(dist_m as u32, &mut buf);
    vn_font::draw_str(surf, ix + 16, cy - 15, txt, FontSize::Small, WHITE, bg);
}

/// Draws a compact warning badge when a road sign (e.g., speed camera, school zone) is ahead.
pub fn draw_road_sign_pill<S: Surface>(surf: &mut S, cx: i32, cy: i32, sign: RoadSign) {
    if sign == RoadSign::None {
        return;
    }
    let label = sign.label_vi();
    let w = (vn_font::measure(label, FontSize::Small) + 28).clamp(110, 280);
    let h = 36;
    let bg = Rgb(54, 34, 8);
    draw::rrect(surf, cx - w / 2, cy - h / 2, w, h, 18, bg, BLACK);
    vn_font::draw_centered(surf, cx, cy - 15, label, FontSize::Small, w - 16, AMBER, bg);
}
