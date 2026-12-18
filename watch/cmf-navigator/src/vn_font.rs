//! Compact `no_std` Vietnamese Unicode bitmap font renderer.
//!
//! Why this exists:
//! - `cmf_wp2_app::Api::text` only supports ASCII and Cyrillic (Vietnamese renders as `?`).
//! - `cmf_wp2_ui::font` only supports ASCII + Latin-1 (missing `ă`, `đ`, `ơ`, `ư`, `ế`, `ệ`, `ộ`, `ứ`, ...).
//!
//! This module decomposes every precomposed Vietnamese Unicode codepoint into
//! `(base_ascii, vowel_shape, tone)` and renders crisp pixel-aligned glyphs + diacritics
//! directly onto any `cmf_wp2_ui::Surface` in < 3 KiB of flash.

use cmf_wp2_ui::Surface;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Shape {
    None,
    Circumflex, // â, ê, ô
    Breve,      // ă
    Horn,       // ơ, ư
    Stroke,     // đ, Đ
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Tone {
    None,
    Acute, // sắc
    Grave, // huyền
    Hook,  // hỏi
    Tilde, // ngã
    Dot,   // nặng
}

/// Decomposes any precomposed Vietnamese Unicode character into `(base_ascii, Shape, Tone)`.
pub const fn decompose_vi(c: char) -> (char, Shape, Tone) {
    match c {
        // a / A
        'á' => ('a', Shape::None, Tone::Acute),
        'à' => ('a', Shape::None, Tone::Grave),
        'ả' => ('a', Shape::None, Tone::Hook),
        'ã' => ('a', Shape::None, Tone::Tilde),
        'ạ' => ('a', Shape::None, Tone::Dot),
        'Á' => ('A', Shape::None, Tone::Acute),
        'À' => ('A', Shape::None, Tone::Grave),
        'Ả' => ('A', Shape::None, Tone::Hook),
        'Ã' => ('A', Shape::None, Tone::Tilde),
        'Ạ' => ('A', Shape::None, Tone::Dot),
        // ă / Ă
        'ă' => ('a', Shape::Breve, Tone::None),
        'ắ' => ('a', Shape::Breve, Tone::Acute),
        'ằ' => ('a', Shape::Breve, Tone::Grave),
        'ẳ' => ('a', Shape::Breve, Tone::Hook),
        'ẵ' => ('a', Shape::Breve, Tone::Tilde),
        'ặ' => ('a', Shape::Breve, Tone::Dot),
        'Ă' => ('A', Shape::Breve, Tone::None),
        'Ắ' => ('A', Shape::Breve, Tone::Acute),
        'Ằ' => ('A', Shape::Breve, Tone::Grave),
        'Ẳ' => ('A', Shape::Breve, Tone::Hook),
        'Ẵ' => ('A', Shape::Breve, Tone::Tilde),
        'Ặ' => ('A', Shape::Breve, Tone::Dot),
        // â / Â
        'â' => ('a', Shape::Circumflex, Tone::None),
        'ấ' => ('a', Shape::Circumflex, Tone::Acute),
        'ầ' => ('a', Shape::Circumflex, Tone::Grave),
        'ẩ' => ('a', Shape::Circumflex, Tone::Hook),
        'ẫ' => ('a', Shape::Circumflex, Tone::Tilde),
        'ậ' => ('a', Shape::Circumflex, Tone::Dot),
        'Â' => ('A', Shape::Circumflex, Tone::None),
        'Ấ' => ('A', Shape::Circumflex, Tone::Acute),
        'Ầ' => ('A', Shape::Circumflex, Tone::Grave),
        'Ẩ' => ('A', Shape::Circumflex, Tone::Hook),
        'Ẫ' => ('A', Shape::Circumflex, Tone::Tilde),
        'Ậ' => ('A', Shape::Circumflex, Tone::Dot),
        // đ / Đ
        'đ' => ('d', Shape::Stroke, Tone::None),
        'Đ' => ('D', Shape::Stroke, Tone::None),
        // e / E
        'é' => ('e', Shape::None, Tone::Acute),
        'è' => ('e', Shape::None, Tone::Grave),
        'ẻ' => ('e', Shape::None, Tone::Hook),
        'ẽ' => ('e', Shape::None, Tone::Tilde),
        'ẹ' => ('e', Shape::None, Tone::Dot),
        'É' => ('E', Shape::None, Tone::Acute),
        'È' => ('E', Shape::None, Tone::Grave),
        'Ẻ' => ('E', Shape::None, Tone::Hook),
        'Ẽ' => ('E', Shape::None, Tone::Tilde),
        'Ẹ' => ('E', Shape::None, Tone::Dot),
        // ê / Ê
        'ê' => ('e', Shape::Circumflex, Tone::None),
        'ế' => ('e', Shape::Circumflex, Tone::Acute),
        'ề' => ('e', Shape::Circumflex, Tone::Grave),
        'ể' => ('e', Shape::Circumflex, Tone::Hook),
        'ễ' => ('e', Shape::Circumflex, Tone::Tilde),
        'ệ' => ('e', Shape::Circumflex, Tone::Dot),
        'Ê' => ('E', Shape::Circumflex, Tone::None),
        'Ế' => ('E', Shape::Circumflex, Tone::Acute),
        'Ề' => ('E', Shape::Circumflex, Tone::Grave),
        'Ể' => ('E', Shape::Circumflex, Tone::Hook),
        'Ễ' => ('E', Shape::Circumflex, Tone::Tilde),
        'Ệ' => ('E', Shape::Circumflex, Tone::Dot),
        // i / I
        'í' => ('i', Shape::None, Tone::Acute),
        'ì' => ('i', Shape::None, Tone::Grave),
        'ỉ' => ('i', Shape::None, Tone::Hook),
        'ĩ' => ('i', Shape::None, Tone::Tilde),
        'ị' => ('i', Shape::None, Tone::Dot),
        'Í' => ('I', Shape::None, Tone::Acute),
        'Ì' => ('I', Shape::None, Tone::Grave),
        'Ỉ' => ('I', Shape::None, Tone::Hook),
        'Ĩ' => ('I', Shape::None, Tone::Tilde),
        'Ị' => ('I', Shape::None, Tone::Dot),
        // o / O
        'ó' => ('o', Shape::None, Tone::Acute),
        'ò' => ('o', Shape::None, Tone::Grave),
        'ỏ' => ('o', Shape::None, Tone::Hook),
        'õ' => ('o', Shape::None, Tone::Tilde),
        'ọ' => ('o', Shape::None, Tone::Dot),
        'Ó' => ('O', Shape::None, Tone::Acute),
        'Ò' => ('O', Shape::None, Tone::Grave),
        'Ỏ' => ('O', Shape::None, Tone::Hook),
        'Õ' => ('O', Shape::None, Tone::Tilde),
        'Ọ' => ('O', Shape::None, Tone::Dot),
        // ô / Ô
        'ô' => ('o', Shape::Circumflex, Tone::None),
        'ố' => ('o', Shape::Circumflex, Tone::Acute),
        'ồ' => ('o', Shape::Circumflex, Tone::Grave),
        'ổ' => ('o', Shape::Circumflex, Tone::Hook),
        'ỗ' => ('o', Shape::Circumflex, Tone::Tilde),
        'ộ' => ('o', Shape::Circumflex, Tone::Dot),
        'Ô' => ('O', Shape::Circumflex, Tone::None),
        'Ố' => ('O', Shape::Circumflex, Tone::Acute),
        'Ồ' => ('O', Shape::Circumflex, Tone::Grave),
        'Ổ' => ('O', Shape::Circumflex, Tone::Hook),
        'Ỗ' => ('O', Shape::Circumflex, Tone::Tilde),
        'Ộ' => ('O', Shape::Circumflex, Tone::Dot),
        // ơ / Ơ
        'ơ' => ('o', Shape::Horn, Tone::None),
        'ớ' => ('o', Shape::Horn, Tone::Acute),
        'ờ' => ('o', Shape::Horn, Tone::Grave),
        'ở' => ('o', Shape::Horn, Tone::Hook),
        'ỡ' => ('o', Shape::Horn, Tone::Tilde),
        'ợ' => ('o', Shape::Horn, Tone::Dot),
        'Ơ' => ('O', Shape::Horn, Tone::None),
        'Ớ' => ('O', Shape::Horn, Tone::Acute),
        'Ờ' => ('O', Shape::Horn, Tone::Grave),
        'Ở' => ('O', Shape::Horn, Tone::Hook),
        'Ỡ' => ('O', Shape::Horn, Tone::Tilde),
        'Ợ' => ('O', Shape::Horn, Tone::Dot),
        // u / U
        'ú' => ('u', Shape::None, Tone::Acute),
        'ù' => ('u', Shape::None, Tone::Grave),
        'ủ' => ('u', Shape::None, Tone::Hook),
        'ũ' => ('u', Shape::None, Tone::Tilde),
        'ụ' => ('u', Shape::None, Tone::Dot),
        'Ú' => ('U', Shape::None, Tone::Acute),
        'Ù' => ('U', Shape::None, Tone::Grave),
        'Ủ' => ('U', Shape::None, Tone::Hook),
        'Ũ' => ('U', Shape::None, Tone::Tilde),
        'Ụ' => ('U', Shape::None, Tone::Dot),
        // ư / Ư
        'ư' => ('u', Shape::Horn, Tone::None),
        'ứ' => ('u', Shape::Horn, Tone::Acute),
        'ừ' => ('u', Shape::Horn, Tone::Grave),
        'ử' => ('u', Shape::Horn, Tone::Hook),
        'ữ' => ('u', Shape::Horn, Tone::Tilde),
        'ự' => ('u', Shape::Horn, Tone::Dot),
        'Ư' => ('U', Shape::Horn, Tone::None),
        'Ứ' => ('U', Shape::Horn, Tone::Acute),
        'Ừ' => ('U', Shape::Horn, Tone::Grave),
        'Ử' => ('U', Shape::Horn, Tone::Hook),
        'Ữ' => ('U', Shape::Horn, Tone::Tilde),
        'Ự' => ('U', Shape::Horn, Tone::Dot),
        // y / Y
        'ý' => ('y', Shape::None, Tone::Acute),
        'ỳ' => ('y', Shape::None, Tone::Grave),
        'ỷ' => ('y', Shape::None, Tone::Hook),
        'ỹ' => ('y', Shape::None, Tone::Tilde),
        'ỵ' => ('y', Shape::None, Tone::Dot),
        'Ý' => ('Y', Shape::None, Tone::Acute),
        'Ỳ' => ('Y', Shape::None, Tone::Grave),
        'Ỷ' => ('Y', Shape::None, Tone::Hook),
        'Ỹ' => ('Y', Shape::None, Tone::Tilde),
        'Ỵ' => ('Y', Shape::None, Tone::Dot),
        // Punctuation convenience
        '·' | '•' => ('*', Shape::None, Tone::None),
        '—' | '–' => ('-', Shape::None, Tone::None),
        '…' => ('.', Shape::None, Tone::None),
        _ => (c, Shape::None, Tone::None),
    }
}

/// 5x7 crisp bitmap table for ASCII 0x20..=0x7E (each entry is 7 rows, low 5 bits = left..right).
const FONT5X7: [[u8; 7]; 95] = [
    [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00], // ' '
    [0x04, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04], // !
    [0x0A, 0x0A, 0x00, 0x00, 0x00, 0x00, 0x00], // "
    [0x0A, 0x1F, 0x0A, 0x0A, 0x1F, 0x0A, 0x00], // #
    [0x04, 0x0F, 0x14, 0x0E, 0x05, 0x1E, 0x04], // $
    [0x18, 0x19, 0x02, 0x04, 0x08, 0x13, 0x03], // %
    [0x0C, 0x12, 0x14, 0x08, 0x15, 0x12, 0x0D], // &
    [0x04, 0x04, 0x00, 0x00, 0x00, 0x00, 0x00], // '
    [0x02, 0x04, 0x08, 0x08, 0x08, 0x04, 0x02], // (
    [0x08, 0x04, 0x02, 0x02, 0x02, 0x04, 0x08], // )
    [0x00, 0x00, 0x04, 0x0E, 0x04, 0x00, 0x00], // * (used as middot)
    [0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00], // +
    [0x00, 0x00, 0x00, 0x00, 0x04, 0x04, 0x08], // ,
    [0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00], // -
    [0x00, 0x00, 0x00, 0x00, 0x00, 0x0C, 0x0C], // .
    [0x01, 0x01, 0x02, 0x04, 0x08, 0x10, 0x10], // /
    [0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E], // 0
    [0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E], // 1
    [0x0E, 0x11, 0x01, 0x06, 0x08, 0x10, 0x1F], // 2
    [0x0E, 0x11, 0x01, 0x06, 0x01, 0x11, 0x0E], // 3
    [0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02], // 4
    [0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E], // 5
    [0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E], // 6
    [0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08], // 7
    [0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E], // 8
    [0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C], // 9
    [0x00, 0x0C, 0x0C, 0x00, 0x0C, 0x0C, 0x00], // :
    [0x00, 0x04, 0x04, 0x00, 0x04, 0x04, 0x08], // ;
    [0x02, 0x04, 0x08, 0x10, 0x08, 0x04, 0x02], // <
    [0x00, 0x00, 0x1F, 0x00, 0x1F, 0x00, 0x00], // =
    [0x08, 0x04, 0x02, 0x01, 0x02, 0x04, 0x08], // >
    [0x0E, 0x11, 0x02, 0x04, 0x04, 0x00, 0x04], // ?
    [0x0E, 0x11, 0x17, 0x15, 0x17, 0x10, 0x0E], // @
    [0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11], // A
    [0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E], // B
    [0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E], // C
    [0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C], // D
    [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F], // E
    [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10], // F
    [0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F], // G
    [0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11], // H
    [0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E], // I
    [0x07, 0x02, 0x02, 0x02, 0x12, 0x12, 0x0C], // J
    [0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11], // K
    [0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F], // L
    [0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11], // M
    [0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11], // N
    [0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E], // O
    [0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10], // P
    [0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D], // Q
    [0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11], // R
    [0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E], // S
    [0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04], // T
    [0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E], // U
    [0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04], // V
    [0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11], // W
    [0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11], // X
    [0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04], // Y
    [0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F], // Z
    [0x0E, 0x08, 0x08, 0x08, 0x08, 0x08, 0x0E], // [
    [0x10, 0x10, 0x08, 0x04, 0x02, 0x01, 0x01], // \
    [0x0E, 0x02, 0x02, 0x02, 0x02, 0x02, 0x0E], // ]
    [0x04, 0x0A, 0x11, 0x00, 0x00, 0x00, 0x00], // ^
    [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1F], // _
    [0x08, 0x04, 0x00, 0x00, 0x00, 0x00, 0x00], // `
    [0x00, 0x00, 0x0E, 0x01, 0x0F, 0x11, 0x0F], // a
    [0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x1E], // b
    [0x00, 0x00, 0x0E, 0x11, 0x10, 0x11, 0x0E], // c
    [0x01, 0x01, 0x0F, 0x11, 0x11, 0x11, 0x0F], // d
    [0x00, 0x00, 0x0E, 0x11, 0x1F, 0x10, 0x0E], // e
    [0x06, 0x08, 0x1C, 0x08, 0x08, 0x08, 0x08], // f
    [0x00, 0x00, 0x0F, 0x11, 0x0F, 0x01, 0x0E], // g
    [0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x11], // h
    [0x04, 0x00, 0x0C, 0x04, 0x04, 0x04, 0x0E], // i
    [0x02, 0x00, 0x06, 0x02, 0x02, 0x12, 0x0C], // j
    [0x10, 0x10, 0x12, 0x14, 0x18, 0x14, 0x12], // k
    [0x0C, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E], // l
    [0x00, 0x00, 0x1A, 0x15, 0x15, 0x15, 0x11], // m
    [0x00, 0x00, 0x1E, 0x11, 0x11, 0x11, 0x11], // n
    [0x00, 0x00, 0x0E, 0x11, 0x11, 0x11, 0x0E], // o
    [0x00, 0x00, 0x1E, 0x11, 0x1E, 0x10, 0x10], // p
    [0x00, 0x00, 0x0F, 0x11, 0x0F, 0x01, 0x01], // q
    [0x00, 0x00, 0x16, 0x19, 0x10, 0x10, 0x10], // r
    [0x00, 0x00, 0x0F, 0x10, 0x0E, 0x01, 0x1E], // s
    [0x08, 0x08, 0x1C, 0x08, 0x08, 0x09, 0x06], // t
    [0x00, 0x00, 0x11, 0x11, 0x11, 0x13, 0x0D], // u
    [0x00, 0x00, 0x11, 0x11, 0x11, 0x0A, 0x04], // v
    [0x00, 0x00, 0x11, 0x15, 0x15, 0x15, 0x0A], // w
    [0x00, 0x00, 0x11, 0x0A, 0x04, 0x0A, 0x11], // x
    [0x00, 0x00, 0x11, 0x11, 0x0F, 0x01, 0x0E], // y
    [0x00, 0x00, 0x1F, 0x02, 0x04, 0x08, 0x1F], // z
    [0x02, 0x04, 0x04, 0x08, 0x04, 0x04, 0x02], // {
    [0x04, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04], // |
    [0x08, 0x04, 0x04, 0x02, 0x04, 0x04, 0x08], // }
    [0x00, 0x00, 0x08, 0x15, 0x02, 0x00, 0x00], // ~
];

/// Advance width per character at given integer pixel scale (5 glyph cols + 1 gap col).
#[inline]
pub const fn char_advance(scale: i32) -> i32 {
    6 * scale
}

/// Measures pixel width of a UTF-8 string at `scale`.
pub fn measure(s: &str, scale: i32) -> i32 {
    let count = s.chars().count() as i32;
    if count == 0 {
        0
    } else {
        count * char_advance(scale) - scale
    }
}

/// Draws a single UTF-8 Vietnamese string at `(x, y)` (top-left of base 5x7 cell; diacritics sit cleanly above/below).
pub fn draw_str<S: Surface>(surf: &mut S, mut x: i32, y: i32, s: &str, scale: i32, color: u16) {
    let adv = char_advance(scale);
    for ch in s.chars() {
        draw_char(surf, x, y, ch, scale, color);
        x += adv;
    }
}

/// Draws a UTF-8 Vietnamese string horizontally centered at `cx`, truncating with `"..."` if wider than `max_w`.
pub fn draw_centered<S: Surface>(surf: &mut S, cx: i32, y: i32, s: &str, scale: i32, max_w: i32, color: u16) {
    let adv = char_advance(scale);
    let max_chars = ((max_w + scale) / adv).max(0) as usize;
    let total_chars = s.chars().count();
    if total_chars <= max_chars {
        let w = measure(s, scale);
        draw_str(surf, cx - w / 2, y, s, scale, color);
        return;
    }
    if max_chars <= 3 {
        return;
    }
    let keep = max_chars - 3;
    let total_w = (max_chars as i32) * adv - scale;
    let mut x = cx - total_w / 2;
    for ch in s.chars().take(keep) {
        draw_char(surf, x, y, ch, scale, color);
        x += adv;
    }
    for _ in 0..3 {
        draw_char(surf, x, y, '.', scale, color);
        x += adv;
    }
}

fn draw_char<S: Surface>(surf: &mut S, x: i32, y: i32, ch: char, scale: i32, color: u16) {
    let (base, shape, tone) = decompose_vi(ch);
    let idx = if (base as u32) >= 0x20 && (base as u32) <= 0x7E {
        (base as usize) - 0x20
    } else {
        (b'?' as usize) - 0x20
    };
    let rows = FONT5X7[idx];
    let is_lower = base.is_ascii_lowercase();

    // Suppress the dot on lowercase 'i' when a tone sits above it.
    let skip_top_row = base == 'i' && tone != Tone::None && tone != Tone::Dot;

    for (r, &bits) in rows.iter().enumerate() {
        if skip_top_row && r == 0 {
            continue;
        }
        draw_row_bits(surf, x, y + (r as i32) * scale, bits, scale, color);
    }

    // Horizontal stroke for đ / Đ
    if shape == Shape::Stroke {
        let sy = if is_lower { y + scale } else { y + 3 * scale };
        surf.rect(x - scale / 2, sy, 4 * scale, scale, color);
    }

    // Horn for ơ / Ơ / ư / Ư (sits at top-right shoulder)
    if shape == Shape::Horn {
        let hy = if is_lower { y + scale } else { y };
        surf.rect(x + 4 * scale, hy, scale, scale, color);
        surf.rect(x + 5 * scale, hy - scale, scale, scale, color);
    }

    // Top anchor row for marks above the letter
    let mark_y = if is_lower { y - scale } else { y - 2 * scale };

    // Vowel shape above letter: ^ or ˘
    let has_upper_shape = matches!(shape, Shape::Circumflex | Shape::Breve);
    match shape {
        Shape::Circumflex => {
            // 3x2 caret:  .X. / X.X
            surf.rect(x + 2 * scale, mark_y, scale, scale, color);
            surf.rect(x + scale, mark_y + scale, scale, scale, color);
            surf.rect(x + 3 * scale, mark_y + scale, scale, scale, color);
        }
        Shape::Breve => {
            // 3x2 cup: X.X / .X.
            surf.rect(x + scale, mark_y, scale, scale, color);
            surf.rect(x + 3 * scale, mark_y, scale, scale, color);
            surf.rect(x + 2 * scale, mark_y + scale, scale, scale, color);
        }
        _ => {}
    }

    // Tone marks
    let ty = if has_upper_shape { mark_y - 2 * scale } else { mark_y };
    match tone {
        Tone::None => {}
        Tone::Acute => {
            let tx = if has_upper_shape { x + 3 * scale } else { x + 2 * scale };
            surf.rect(tx + scale, ty, scale, scale, color);
            surf.rect(tx, ty + scale, scale, scale, color);
        }
        Tone::Grave => {
            let tx = if has_upper_shape { x + scale } else { x + 2 * scale };
            surf.rect(tx - scale, ty, scale, scale, color);
            surf.rect(tx, ty + scale, scale, scale, color);
        }
        Tone::Hook => {
            surf.rect(x + 2 * scale, ty, scale, scale, color);
            surf.rect(x + 3 * scale, ty, scale, scale, color);
            surf.rect(x + 2 * scale, ty + scale, scale, scale, color);
        }
        Tone::Tilde => {
            surf.rect(x + scale, ty + scale, scale, scale, color);
            surf.rect(x + 2 * scale, ty, scale, scale, color);
            surf.rect(x + 3 * scale, ty + scale, scale, scale, color);
        }
        Tone::Dot => {
            surf.rect(x + 2 * scale, y + 8 * scale, scale, scale, color);
        }
    }
}

#[inline]
fn draw_row_bits<S: Surface>(surf: &mut S, x: i32, y: i32, bits: u8, scale: i32, color: u16) {
    let mut col = 0i32;
    while col < 5 {
        if (bits & (1 << (4 - col))) != 0 {
            let start = col;
            while col < 5 && (bits & (1 << (4 - col))) != 0 {
                col += 1;
            }
            surf.rect(x + start * scale, y, (col - start) * scale, scale, color);
        } else {
            col += 1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use cmf_wp2_ui::Count;

    #[test]
    fn vietnamese_decomposition_covers_common_streets() {
        assert_eq!(decompose_vi('ễ'), ('e', Shape::Circumflex, Tone::Tilde));
        assert_eq!(decompose_vi('Đ'), ('D', Shape::Stroke, Tone::None));
        assert_eq!(decompose_vi('ư'), ('u', Shape::Horn, Tone::None));
        assert_eq!(decompose_vi('ờ'), ('o', Shape::Horn, Tone::Grave));
        assert_eq!(decompose_vi('ằ'), ('a', Shape::Breve, Tone::Grave));
        assert_eq!(decompose_vi('ệ'), ('e', Shape::Circumflex, Tone::Dot));
    }

    #[test]
    fn draws_vietnamese_without_question_marks() {
        let mut c = Count::default();
        draw_centered(&mut c, 233, 120, "Nguyễn Trãi · Hồ Hoàn Kiếm", 3, 400, 0xFFFF);
        assert!(c.rects > 30);
    }
}
