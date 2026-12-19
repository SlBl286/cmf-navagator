//! Procedural high-contrast vector icons for CMF Navigator (466x466 round OLED).
//! Drawn via `cmf_wp2_ui::draw` primitives + anti-aliased scanline filled triangles
//! (fixed-point, zero heap, tiny flash footprint).

use crate::nav::{Maneuver, RoadSign};
use crate::vn_font::{self, FontSize};
use cmf_wp2_ui::color::{BLACK, Rgb, WHITE};
use cmf_wp2_ui::motion::isqrt;
use cmf_wp2_ui::{ONE, Surface, draw};

pub const GMAP_GREEN: Rgb = Rgb(24, 128, 56);
pub const GMAP_GREEN_LIGHT: Rgb = Rgb(129, 201, 149);
pub const GMAP_GREEN_ACCENT: Rgb = Rgb(52, 168, 83);
pub const GMAP_SURFACE: Rgb = Rgb(32, 33, 36);
pub const GMAP_OUTLINE: Rgb = Rgb(60, 64, 67);
pub const AMBER: Rgb = Rgb(251, 188, 4);
pub const RED: Rgb = Rgb(234, 67, 53);
pub const GREEN: Rgb = Rgb(52, 168, 83);
pub const DIM: Rgb = Rgb(154, 160, 166);
const GHOST_BRANCH: Rgb = Rgb(95, 99, 104);

/// Draws a flat Google Maps-style navigation badge for the idle (no active route) screen.
pub fn draw_idle_compass<S: Surface>(surf: &mut S, cx: i32, cy: i32) {
    // Flat Google Maps emerald circle badge (clean, minimal, no radar rings)
    draw::disc(surf, cx, cy, 62, GMAP_GREEN, BLACK);

    // Crisp white Google Maps navigation arrow (two symmetric triangles forming a dart)
    fill_triangle(
        surf,
        (cx, cy - 34),
        (cx - 26, cy + 28),
        (cx, cy + 12),
        WHITE,
        GMAP_GREEN,
    );
    fill_triangle(
        surf,
        (cx, cy - 34),
        (cx + 26, cy + 28),
        (cx, cy + 12),
        Rgb(232, 245, 233),
        GMAP_GREEN,
    );
}

/// Draws a large, sleek Google Maps-style maneuver arrow centered at `(cx, cy)` with radius ~`r`.
pub fn draw_maneuver<S: Surface>(surf: &mut S, cx: i32, cy: i32, r: i32, m: Maneuver) {
    let fg = match m {
        Maneuver::Arrive => GREEN,
        Maneuver::OffRoute => AMBER,
        Maneuver::None => DIM,
        _ => WHITE,
    };
    // Scale proportionally to r (designed for r = 48 -> ~96x96 icon)
    let sc = |v: i32| (v * r + 24) / 48;
    let w = sc(12).max(8);
    let hw = w / 2;
    let head_len = sc(26).max(16);
    let head_hw = sc(21).max(13);

    match m {
        Maneuver::Straight | Maneuver::None => {
            let bot_y = cy + sc(44);
            let shaft_top = cy - sc(18);
            draw::line(surf, cx, bot_y, cx, shaft_top, w, fg, BLACK);
            draw::disc(surf, cx, bot_y, hw, fg, BLACK);
            draw_filled_arrowhead(surf, cx, cy - sc(44), 0, -1, head_len + 2, head_hw, fg, BLACK);
        }
        Maneuver::Left => {
            // Smooth 90-degree rounded elbow (Google Maps style)
            let stem_x = cx + sc(20);
            let bend_y = cy + sc(6);
            let bend_r = sc(18);
            let arc_cx = stem_x - bend_r;
            let exit_y = bend_y - bend_r;

            draw::line(surf, stem_x, cy + sc(44), stem_x, bend_y, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::arc(surf, arc_cx, bend_y, bend_r - hw, bend_r + hw, 49152, 16384, fg, None, BLACK);
            draw::line(surf, arc_cx, exit_y, cx - sc(18), exit_y, w, fg, BLACK);
            draw_filled_arrowhead(surf, cx - sc(44), exit_y, -1, 0, head_len, head_hw, fg, BLACK);
        }
        Maneuver::Right => {
            let stem_x = cx - sc(20);
            let bend_y = cy + sc(6);
            let bend_r = sc(18);
            let arc_cx = stem_x + bend_r;
            let exit_y = bend_y - bend_r;

            draw::line(surf, stem_x, cy + sc(44), stem_x, bend_y, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::arc(surf, arc_cx, bend_y, bend_r - hw, bend_r + hw, 32768, 16384, fg, None, BLACK);
            draw::line(surf, arc_cx, exit_y, cx + sc(18), exit_y, w, fg, BLACK);
            draw_filled_arrowhead(surf, cx + sc(44), exit_y, 1, 0, head_len, head_hw, fg, BLACK);
        }
        Maneuver::SlightLeft | Maneuver::KeepLeft => {
            // Google Maps fork/slight style: dim gray opposite branch + bold white active slight-left arrow
            let stem_x = cx + sc(12);
            let j_y = cy + sc(6);
            let ghost_w = (w - 3).max(6);
            if m == Maneuver::KeepLeft {
                draw::line(surf, stem_x, j_y, stem_x, cy - sc(32), ghost_w, GHOST_BRANCH, BLACK);
                draw::disc(surf, stem_x, cy - sc(32), ghost_w / 2, GHOST_BRANCH, BLACK);
            } else {
                // Dim opposite diagonal branch (just like Google Maps slight turn icon)
                draw::line(surf, stem_x, j_y, stem_x + sc(22), j_y - sc(24), ghost_w, GHOST_BRANCH, BLACK);
                draw::disc(surf, stem_x + sc(22), j_y - sc(24), ghost_w / 2, GHOST_BRANCH, BLACK);
            }
            draw::line(surf, stem_x, cy + sc(44), stem_x, j_y, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::disc(surf, stem_x, j_y, hw, fg, BLACK);
            let diag_x = stem_x - sc(26);
            let diag_y = j_y - sc(22);
            draw::line(surf, stem_x, j_y, diag_x, diag_y, w, fg, BLACK);
            draw_filled_arrowhead(surf, diag_x - sc(18), diag_y - sc(15), -26, -22, head_len, head_hw, fg, BLACK);
        }
        Maneuver::SlightRight | Maneuver::KeepRight => {
            // Google Maps fork/slight style: dim gray opposite branch + bold white active slight-right arrow
            let stem_x = cx - sc(12);
            let j_y = cy + sc(6);
            let ghost_w = (w - 3).max(6);
            if m == Maneuver::KeepRight {
                draw::line(surf, stem_x, j_y, stem_x, cy - sc(32), ghost_w, GHOST_BRANCH, BLACK);
                draw::disc(surf, stem_x, cy - sc(32), ghost_w / 2, GHOST_BRANCH, BLACK);
            } else {
                // Dim opposite diagonal branch (matches Google Maps slight-right icon)
                draw::line(surf, stem_x, j_y, stem_x - sc(22), j_y - sc(24), ghost_w, GHOST_BRANCH, BLACK);
                draw::disc(surf, stem_x - sc(22), j_y - sc(24), ghost_w / 2, GHOST_BRANCH, BLACK);
            }
            draw::line(surf, stem_x, cy + sc(44), stem_x, j_y, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::disc(surf, stem_x, j_y, hw, fg, BLACK);
            let diag_x = stem_x + sc(26);
            let diag_y = j_y - sc(22);
            draw::line(surf, stem_x, j_y, diag_x, diag_y, w, fg, BLACK);
            draw_filled_arrowhead(surf, diag_x + sc(18), diag_y - sc(15), 26, -22, head_len, head_hw, fg, BLACK);
        }
        Maneuver::SharpLeft => {
            // Vertical stem + tight 135-degree top hairpin arc + diagonal down-left shaft
            let stem_x = cx + sc(22);
            let arc_cy = cy - sc(22);
            let arc_r = sc(12);
            let arc_cx = stem_x - arc_r;

            draw::line(surf, stem_x, cy + sc(44), stem_x, arc_cy, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::arc(surf, arc_cx, arc_cy, arc_r - hw, arc_r + hw, 40960, 24576, fg, None, BLACK);
            let d0x = arc_cx - sc(8);
            let d0y = arc_cy - sc(8);
            let d1x = d0x - sc(20);
            let d1y = d0y + sc(20);
            draw::line(surf, d0x, d0y, d1x, d1y, w, fg, BLACK);
            draw_filled_arrowhead(surf, d1x - sc(17), d1y + sc(17), -1, 1, head_len, head_hw, fg, BLACK);
        }
        Maneuver::SharpRight => {
            let stem_x = cx - sc(22);
            let arc_cy = cy - sc(22);
            let arc_r = sc(12);
            let arc_cx = stem_x + arc_r;

            draw::line(surf, stem_x, cy + sc(44), stem_x, arc_cy, w, fg, BLACK);
            draw::disc(surf, stem_x, cy + sc(44), hw, fg, BLACK);
            draw::arc(surf, arc_cx, arc_cy, arc_r - hw, arc_r + hw, 32768, 24576, fg, None, BLACK);
            let d0x = arc_cx + sc(8);
            let d0y = arc_cy - sc(8);
            let d1x = d0x + sc(20);
            let d1y = d0y + sc(20);
            draw::line(surf, d0x, d0y, d1x, d1y, w, fg, BLACK);
            draw_filled_arrowhead(surf, d1x + sc(17), d1y + sc(17), 1, 1, head_len, head_hw, fg, BLACK);
        }
        Maneuver::UTurnLeft | Maneuver::UTurnRight => {
            // Smooth 180-degree semicircular U-arch
            let dir = if m == Maneuver::UTurnLeft { -1 } else { 1 };
            let arch_r = sc(20);
            let arch_cy = cy - sc(16);
            let entry_x = cx - dir * arch_r;
            let exit_x = cx + dir * arch_r;

            draw::line(surf, entry_x, cy + sc(44), entry_x, arch_cy, w, fg, BLACK);
            draw::disc(surf, entry_x, cy + sc(44), hw, fg, BLACK);
            draw::arc(surf, cx, arch_cy, arch_r - hw, arch_r + hw, 32768, 32768, fg, None, BLACK);
            draw::line(surf, exit_x, arch_cy, exit_x, cy + sc(14), w, fg, BLACK);
            draw_filled_arrowhead(surf, exit_x, cy + sc(40), 0, 1, head_len, head_hw, fg, BLACK);
        }
        Maneuver::Roundabout => {
            // Vietnam right-hand traffic roundabout: dim full ring + bright active right-side arc + exit arrow
            let ring_cy = cy + sc(4);
            let ring_r = sc(21);
            let rw = sc(10).max(7);
            let rhw = rw / 2;

            // Entry stem from bottom into ring
            draw::line(surf, cx, cy + sc(46), cx, ring_cy + ring_r, rw, fg, BLACK);
            draw::disc(surf, cx, cy + sc(46), rhw, fg, BLACK);
            // Full ring: dim gray on inactive left half, bright white on active right half (12 o'clock -> 6 o'clock CW)
            draw::arc(
                surf,
                cx,
                ring_cy,
                ring_r - rhw,
                ring_r + rhw,
                49152,
                32768,
                fg,
                Some(GHOST_BRANCH),
                BLACK,
            );
            // Exit shaft & crisp arrowhead pointing up-left (2nd/3rd exit silhouette) or straight up
            draw::line(surf, cx, ring_cy - ring_r, cx, cy - sc(26), rw, fg, BLACK);
            draw_filled_arrowhead(surf, cx, cy - sc(46), 0, -1, sc(22).max(14), sc(18).max(12), fg, BLACK);
        }
        Maneuver::Arrive => {
            // Sleek Google Maps teardrop location pin
            let pin_cy = cy - sc(12);
            let pin_r = sc(26);
            fill_triangle(
                surf,
                (cx - sc(21), pin_cy + sc(12)),
                (cx + sc(21), pin_cy + sc(12)),
                (cx, cy + sc(42)),
                GREEN,
                BLACK,
            );
            draw::disc(surf, cx, pin_cy, pin_r, GREEN, BLACK);
            draw::disc(surf, cx, pin_cy, sc(10), BLACK, GREEN);
        }
        Maneuver::OffRoute => {
            draw::ring(surf, cx, cy, sc(36), sc(44), AMBER, BLACK);
            draw::rrect(surf, cx - sc(5), cy - sc(22), sc(10), sc(26), sc(5), AMBER, BLACK);
            draw::disc(surf, cx, cy + sc(16), sc(6), AMBER, BLACK);
        }
    }
}

/// Draws a crisp, anti-aliased solid filled triangular arrowhead whose tip is at `(tip_x, tip_y)`
/// pointing along direction `(dir_x, dir_y)`.
#[allow(clippy::too_many_arguments)]
fn draw_filled_arrowhead<S: Surface>(
    surf: &mut S,
    tip_x: i32,
    tip_y: i32,
    dir_x: i32,
    dir_y: i32,
    head_len: i32,
    half_w: i32,
    fg: Rgb,
    bg: Rgb,
) {
    // Normalize direction to Q8 fixed point (256 = 1.0)
    let len = isqrt(65536 * (dir_x * dir_x + dir_y * dir_y));
    if len == 0 {
        return;
    }
    let ux = (dir_x * 65536) / len; // Q8
    let uy = (dir_y * 65536) / len; // Q8
    let px = -uy;
    let py = ux;

    let bx = tip_x - (ux * head_len + 128) / 256;
    let by = tip_y - (uy * head_len + 128) / 256;
    let w1 = (bx + (px * half_w + 128) / 256, by + (py * half_w + 128) / 256);
    let w2 = (bx - (px * half_w + 128) / 256, by - (py * half_w + 128) / 256);
    fill_triangle(surf, (tip_x, tip_y), w1, w2, fg, bg);
}

/// Anti-aliased solid filled triangle using 2x2 subpixel supersampling and horizontal `draw::Run` merging.
fn fill_triangle<S: Surface>(
    surf: &mut S,
    p0: (i32, i32),
    p1: (i32, i32),
    p2: (i32, i32),
    fg: Rgb,
    bg: Rgb,
) {
    // Ensure consistent winding (counter-clockwise in screen coords: area >= 0)
    let cross = (p1.0 - p0.0) * (p2.1 - p0.1) - (p1.1 - p0.1) * (p2.0 - p0.0);
    if cross == 0 {
        return;
    }
    let (a, b, c) = if cross > 0 { (p0, p1, p2) } else { (p0, p2, p1) };

    let min_x = a.0.min(b.0).min(c.0);
    let max_x = a.0.max(b.0).max(c.0);
    let min_y = a.1.min(b.1).min(c.1);
    let max_y = a.1.max(b.1).max(c.1);

    // Precompute 4x-scaled coordinates so subpixel offsets (+1, +3) stay pure integer
    let (ax, ay) = (a.0 * 4, a.1 * 4);
    let (bx, by) = (b.0 * 4, b.1 * 4);
    let (cx, cy) = (c.0 * 4, c.1 * 4);

    let edge = |x0: i32, y0: i32, x1: i32, y1: i32, px: i32, py: i32| -> bool {
        (x1 - x0) * (py - y0) - (y1 - y0) * (px - x0) >= 0
    };

    let full565 = fg.rgb565();
    for y in min_y..=max_y {
        let mut run = draw::Run::new(surf, y, false);
        let y4 = y * 4;
        for x in min_x..=max_x {
            let x4 = x * 4;
            let mut hits = 0i32;
            for oy in [1, 3] {
                let sy = y4 + oy;
                for ox in [1, 3] {
                    let sx = x4 + ox;
                    if edge(ax, ay, bx, by, sx, sy)
                        && edge(bx, by, cx, cy, sx, sy)
                        && edge(cx, cy, ax, ay, sx, sy)
                    {
                        hits += 1;
                    }
                }
            }
            if hits == 4 {
                run.put(x, 1, full565);
            } else if hits > 0 {
                run.put(x, 1, bg.mix(fg, hits * ONE / 4).rgb565());
            }
        }
    }
}

/// Draws a flat Material dark live GPS speed badge (neutral charcoal, turns red when speeding).
pub fn draw_current_speed<S: Surface>(surf: &mut S, cx: i32, cy: i32, kmh: u8, limit: Option<u8>) {
    let over = limit.is_some_and(|l| l > 0 && kmh > l);
    let bg = if over { Rgb(76, 22, 20) } else { GMAP_SURFACE };
    let txt_col = if over { RED } else { WHITE };
    draw::disc(surf, cx, cy, 34, bg, BLACK);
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
    let bg = GMAP_SURFACE;
    draw::rrect(surf, x0, y0, w, h, 20, bg, BLACK);

    // Mini traffic-light housing icon (3 neutral dots inside dark vertical frame)
    let ix = x0 + 24;
    draw::rrect(surf, ix - 8, cy - 14, 16, 28, 5, GMAP_OUTLINE, bg);
    draw::disc(surf, ix, cy - 8, 3, AMBER, GMAP_OUTLINE);
    draw::disc(surf, ix, cy, 3, AMBER, GMAP_OUTLINE);
    draw::disc(surf, ix, cy + 8, 3, AMBER, GMAP_OUTLINE);

    let mut buf = [0u8; 16];
    let txt = crate::nav::format_distance(dist_m as u32, &mut buf);
    vn_font::draw_str(surf, ix + 16, cy - 15, txt, FontSize::Small, WHITE, bg);
}

/// Draws a compact "Sau đó [mini arrow] 150 m" pill for the upcoming follow-up turn.
pub fn draw_next_step_pill<S: Surface>(
    surf: &mut S,
    cx: i32,
    cy: i32,
    next_m: Maneuver,
    next_dist_m: u16,
) {
    if next_m == Maneuver::None {
        return;
    }
    let bg = GMAP_SURFACE;
    let mut dbuf = [0u8; 16];
    let dist_txt = if next_dist_m > 0 {
        crate::nav::format_distance(next_dist_m as u32, &mut dbuf)
    } else {
        ""
    };
    let lbl = "Sau đó";
    let w_lbl = vn_font::measure(lbl, FontSize::Small);
    let w_dist = if !dist_txt.is_empty() { vn_font::measure(dist_txt, FontSize::Small) } else { 0 };
    let arrow_box = 28;
    let pad = 16;
    let gap = 8;
    let total_w = pad * 2 + w_lbl + gap + arrow_box + if w_dist > 0 { gap + w_dist } else { 0 };
    let h = 38;
    let x0 = cx - total_w / 2;
    let y0 = cy - h / 2;
    draw::rrect(surf, x0, y0, total_w, h, 19, bg, BLACK);

    vn_font::draw_str(surf, x0 + pad, cy - 14, lbl, FontSize::Small, DIM, bg);
    let ax = x0 + pad + w_lbl + gap + arrow_box / 2;
    draw_mini_maneuver(surf, ax, cy, next_m, WHITE, bg);
    if !dist_txt.is_empty() {
        vn_font::draw_str(surf, ax + arrow_box / 2 + gap, cy - 14, dist_txt, FontSize::Small, WHITE, bg);
    }
}

/// Crisp compact vector maneuver icon (~20x20 px) for the "Sau đó" follow-up pill.
fn draw_mini_maneuver<S: Surface>(surf: &mut S, cx: i32, cy: i32, m: Maneuver, fg: Rgb, bg: Rgb) {
    let w = 3;
    match m {
        Maneuver::Left => {
            draw::line(surf, cx + 4, cy + 9, cx + 4, cy - 2, w, fg, bg);
            draw::line(surf, cx + 4, cy - 2, cx - 3, cy - 2, w, fg, bg);
            draw_filled_arrowhead(surf, cx - 10, cy - 2, -1, 0, 7, 6, fg, bg);
        }
        Maneuver::Right => {
            draw::line(surf, cx - 4, cy + 9, cx - 4, cy - 2, w, fg, bg);
            draw::line(surf, cx - 4, cy - 2, cx + 3, cy - 2, w, fg, bg);
            draw_filled_arrowhead(surf, cx + 10, cy - 2, 1, 0, 7, 6, fg, bg);
        }
        Maneuver::SlightLeft | Maneuver::KeepLeft => {
            draw::line(surf, cx + 3, cy + 9, cx + 3, cy + 1, w, fg, bg);
            draw::line(surf, cx + 3, cy + 1, cx - 3, cy - 4, w, fg, bg);
            draw_filled_arrowhead(surf, cx - 8, cy - 9, -1, -1, 7, 6, fg, bg);
        }
        Maneuver::SlightRight | Maneuver::KeepRight => {
            draw::line(surf, cx - 3, cy + 9, cx - 3, cy + 1, w, fg, bg);
            draw::line(surf, cx - 3, cy + 1, cx + 3, cy - 4, w, fg, bg);
            draw_filled_arrowhead(surf, cx + 8, cy - 9, 1, -1, 7, 6, fg, bg);
        }
        Maneuver::SharpLeft => {
            draw::line(surf, cx + 5, cy + 9, cx + 5, cy - 6, w, fg, bg);
            draw::line(surf, cx + 5, cy - 6, cx - 3, cy + 2, w, fg, bg);
            draw_filled_arrowhead(surf, cx - 8, cy + 7, -1, 1, 7, 6, fg, bg);
        }
        Maneuver::SharpRight => {
            draw::line(surf, cx - 5, cy + 9, cx - 5, cy - 6, w, fg, bg);
            draw::line(surf, cx - 5, cy - 6, cx + 3, cy + 2, w, fg, bg);
            draw_filled_arrowhead(surf, cx + 8, cy + 7, 1, 1, 7, 6, fg, bg);
        }
        Maneuver::UTurnLeft | Maneuver::UTurnRight => {
            let dir = if m == Maneuver::UTurnLeft { -1 } else { 1 };
            draw::line(surf, cx - dir * 5, cy + 9, cx - dir * 5, cy - 4, w, fg, bg);
            draw::arc(surf, cx, cy - 4, 3, 7, 32768, 32768, fg, None, bg);
            draw::line(surf, cx + dir * 5, cy - 4, cx + dir * 5, cy + 2, w, fg, bg);
            draw_filled_arrowhead(surf, cx + dir * 5, cy + 9, 0, 1, 7, 6, fg, bg);
        }
        Maneuver::Roundabout => {
            draw::arc(surf, cx, cy + 1, 4, 7, 49152, 32768, fg, Some(GHOST_BRANCH), bg);
            draw::line(surf, cx, cy + 10, cx, cy + 6, w, fg, bg);
            draw_filled_arrowhead(surf, cx, cy - 10, 0, -1, 6, 5, fg, bg);
        }
        Maneuver::Arrive => {
            draw::disc(surf, cx, cy - 2, 6, GREEN, bg);
            draw::disc(surf, cx, cy - 2, 2, bg, GREEN);
            fill_triangle(surf, (cx - 5, cy + 1), (cx + 5, cy + 1), (cx, cy + 9), GREEN, bg);
        }
        _ => {
            draw::line(surf, cx, cy + 9, cx, cy - 3, w, fg, bg);
            draw_filled_arrowhead(surf, cx, cy - 10, 0, -1, 7, 6, fg, bg);
        }
    }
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
