//! Anti-aliased 2-bit TrueType Vietnamese Unicode font renderer (`no_std`).
//! Uses pre-rasterized Segoe UI Semibold / Bold glyph atlases (`vn_font_data.rs`)
//! covering ASCII + all 134 precomposed Vietnamese diacritics with smooth OLED blending.

use crate::vn_font_data::{
    Glyph, HUGE_DATA, HUGE_GLYPHS, MEDIUM_DATA, MEDIUM_GLYPHS, SMALL_DATA, SMALL_GLYPHS,
};
use cmf_wp2_ui::color::Rgb;
use cmf_wp2_ui::Surface;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FontSize {
    /// 22px Segoe UI Semibold (subtitles, ETA, labels, clock)
    Small,
    /// 30px Segoe UI Bold (street names, idle heading, destination)
    Medium,
    /// 56px Segoe UI Bold (large turn distance & "Đã đến")
    Huge,
}

impl FontSize {
    fn table(self) -> (&'static [Glyph], &'static [u8]) {
        match self {
            Self::Small => (SMALL_GLYPHS, SMALL_DATA),
            Self::Medium => (MEDIUM_GLYPHS, MEDIUM_DATA),
            Self::Huge => (HUGE_GLYPHS, HUGE_DATA),
        }
    }
}

fn lookup(glyphs: &'static [Glyph], ch: char) -> Option<&'static Glyph> {
    let code = ch as u32;
    if code <= 0xFFFF {
        if let Ok(idx) = glyphs.binary_search_by_key(&(code as u16), |g| g.code) {
            return Some(&glyphs[idx]);
        }
    }
    // Fallback to '?' if available
    glyphs.binary_search_by_key(&(b'?' as u16), |g| g.code).ok().map(|i| &glyphs[i])
}

#[inline]
fn blend(fg: Rgb, bg: Rgb, level: u8) -> u16 {
    let c = match level {
        3 => fg,
        2 => Rgb(
            ((fg.0 as u16 * 2 + bg.0 as u16) / 3) as u8,
            ((fg.1 as u16 * 2 + bg.1 as u16) / 3) as u8,
            ((fg.2 as u16 * 2 + bg.2 as u16) / 3) as u8,
        ),
        1 => Rgb(
            ((fg.0 as u16 + bg.0 as u16 * 2) / 3) as u8,
            ((fg.1 as u16 + bg.1 as u16 * 2) / 3) as u8,
            ((fg.2 as u16 + bg.2 as u16 * 2) / 3) as u8,
        ),
        _ => bg,
    };
    c.rgb565()
}

pub fn measure(s: &str, size: FontSize) -> i32 {
    let (glyphs, _) = size.table();
    let mut w = 0i32;
    for ch in s.chars() {
        if let Some(g) = lookup(glyphs, ch) {
            w += g.adv as i32;
        }
    }
    w
}

pub fn draw_str<S: Surface>(surf: &mut S, x: i32, y: i32, s: &str, size: FontSize, fg: Rgb, bg: Rgb) {
    let (glyphs, data) = size.table();
    let palette = [0u16, blend(fg, bg, 1), blend(fg, bg, 2), fg.rgb565()];
    let mut cx = x;

    for ch in s.chars() {
        let Some(g) = lookup(glyphs, ch) else {
            continue;
        };
        let gw = g.w as usize;
        let gh = g.h as usize;
        if gw > 0 && gh > 0 {
            let base = g.offset as usize;
            let gx = cx + g.x_off as i32;
            let gy = y + g.y_off as i32;
            for row in 0..gh {
                let mut col = 0usize;
                while col < gw {
                    let idx = row * gw + col;
                    let q = (data[base + (idx >> 2)] >> (6 - 2 * (idx & 3))) & 0x03;
                    if q == 0 {
                        col += 1;
                        continue;
                    }
                    let start = col;
                    col += 1;
                    while col < gw {
                        let nidx = row * gw + col;
                        let nq = (data[base + (nidx >> 2)] >> (6 - 2 * (nidx & 3))) & 0x03;
                        if nq != q {
                            break;
                        }
                        col += 1;
                    }
                    surf.rect(gx + start as i32, gy + row as i32, (col - start) as i32, 1, palette[q as usize]);
                }
            }
        }
        cx += g.adv as i32;
    }
}

/// Draws a UTF-8 string horizontally centered at `cx`, truncating with `...` if wider than `max_w`.
pub fn draw_centered<S: Surface>(
    surf: &mut S,
    cx: i32,
    y: i32,
    s: &str,
    size: FontSize,
    max_w: i32,
    fg: Rgb,
    bg: Rgb,
) {
    let total_w = measure(s, size);
    if total_w <= max_w {
        draw_str(surf, cx - total_w / 2, y, s, size, fg, bg);
        return;
    }

    let dots_w = measure("...", size);
    let budget = (max_w - dots_w).max(0);
    let (glyphs, _) = size.table();
    let mut acc_w = 0i32;
    let mut end_byte = 0usize;
    for (idx, ch) in s.char_indices() {
        let adv = lookup(glyphs, ch).map_or(0, |g| g.adv as i32);
        if acc_w + adv > budget {
            break;
        }
        acc_w += adv;
        end_byte = idx + ch.len_utf8();
    }

    let drawn_w = acc_w + dots_w;
    let start_x = cx - drawn_w / 2;
    draw_str(surf, start_x, y, &s[..end_byte], size, fg, bg);
    draw_str(surf, start_x + acc_w, y, "...", size, fg, bg);
}

#[cfg(test)]
mod tests {
    use super::*;
    use cmf_wp2_ui::color::{BLACK, WHITE};
    use cmf_wp2_ui::{Fb, SIZE};

    #[test]
    fn vietnamese_glyphs_present_in_atlas() {
        for ch in "Nguyễn Trãi Hồ Hoàn Kiếm Đinh Tiên Hoàng Sẵn sàng dẫn đường".chars() {
            let g = lookup(MEDIUM_GLYPHS, ch).expect("glyph must exist");
            assert_eq!(g.code, ch as u16, "missing glyph for '{ch}'");
        }
    }

    #[test]
    fn renders_vietnamese_smoothly() {
        let mut pixels = vec![0u16; (SIZE * SIZE) as usize];
        let mut fb = Fb::new(&mut pixels);
        draw_centered(&mut fb, 233, 180, "Sẵn sàng dẫn đường", FontSize::Medium, 380, WHITE, BLACK);
        assert!(fb.rects > 50);
    }
}
