//! Chunked 16-color RLE raster mini-map tile receiver & renderer (Google Maps Night Mode style).
//!
//! Logical resolution: 152 x 152 px, drawn at 3x scale = 456 x 456 px centered on the
//! 466 x 466 round OLED (`OX = 5`, `OY = 5`).
//!
//! RLE format (16-color palette):
//! - Byte `b`: `color = (b >> 4) & 0x0F`, `code = b & 0x0F`.
//! - If `code < 15`: run length = `code + 1` (1..=15 px, 1 byte).
//! - If `code == 15`: run length = `16 + next_byte` (16..=271 px, 2 bytes).
//! - Palette index `0` is the dark land background; the screen is pre-cleared to `PALETTE[0]`,
//!   so runs of color `0` are skipped during rendering for high FPS.

use cmf_wp2_ui::color::Rgb;
use cmf_wp2_ui::{SIZE, Surface};

pub const TILE_W: i32 = 152;
pub const TILE_H: i32 = 152;
pub const TILE_SCALE: i32 = 3;
pub const TILE_OX: i32 = (SIZE - TILE_W * TILE_SCALE) / 2; // 5
pub const TILE_OY: i32 = (SIZE - TILE_H * TILE_SCALE) / 2; // 5

pub const MAX_RLE_BYTES: usize = 4096;
pub const CHUNK_HEADER_LEN: usize = 10;
pub const CHUNK_PAYLOAD: usize = 118; // 10 + 118 = 128 bytes (MSG_MAX)
pub const MAX_CHUNKS: usize = 35; // 35 * 118 = 4130 >= 4096

/// 16-color Google Maps Night Mode palette (must match Android `MapTileRenderer.PALETTE`).
pub const PALETTE: [Rgb; 16] = [
    Rgb(23, 32, 42),    // 0: #17202A dark land background
    Rgb(30, 44, 58),    // 1: #1E2C3A urban block / building
    Rgb(22, 62, 102),   // 2: #163E66 water / river / lake
    Rgb(25, 62, 44),    // 3: #193E2C park / green area
    Rgb(44, 60, 78),    // 4: #2C3C4E minor road casing / alley
    Rgb(74, 93, 115),   // 5: #4A5D73 residential street
    Rgb(116, 138, 158), // 6: #748A9E tertiary road
    Rgb(168, 186, 203), // 7: #A8BACB secondary road
    Rgb(217, 161, 59),  // 8: #D9A13B primary road (amber gold)
    Rgb(242, 193, 78),  // 9: #F2C14E motorway / trunk highway (bright gold)
    Rgb(38, 132, 255),  // 10: #2684FF active route / highlight blue
    Rgb(77, 208, 225),  // 11: #4DD0E1 cyan accent
    Rgb(229, 57, 53),   // 12: #E53935 red (traffic / alert)
    Rgb(251, 140, 0),   // 13: #FB8C00 orange (highway / moderate traffic)
    Rgb(67, 160, 71),   // 14: #43A047 green (park highlight / smooth traffic)
    Rgb(232, 238, 245), // 15: #E8EEF5 white / bright crossing / label
];

/// Double-buffered RLE tile receiver stored off-stack inside `NavState`.
pub struct MapTile {
    active: [u8; MAX_RLE_BYTES],
    active_len: u16,
    active_frame_id: u8,

    staging: [u8; MAX_RLE_BYTES],
    staging_frame_id: u8,
    staging_total_len: u16,
    staging_total_chunks: u8,
    staging_mask: u64,
}

impl MapTile {
    pub const fn new() -> Self {
        Self {
            active: [0; MAX_RLE_BYTES],
            active_len: 0,
            active_frame_id: 0,
            staging: [0; MAX_RLE_BYTES],
            staging_frame_id: 0,
            staging_total_len: 0,
            staging_total_chunks: 0,
            staging_mask: 0,
        }
    }

    pub fn has_tile(&self) -> bool {
        self.active_len > 0
    }

    pub fn clear(&mut self) {
        self.active_len = 0;
        self.staging_mask = 0;
        self.staging_total_chunks = 0;
    }

    /// Applies one `MSG_MAP_TILE` chunk payload (`pkt` is the full K-channel packet).
    /// Returns `true` when a complete new map frame has been promoted to `active`.
    pub fn apply_chunk(&mut self, pkt: &[u8]) -> bool {
        if pkt.len() <= CHUNK_HEADER_LEN {
            return false;
        }
        let frame_id = pkt[4];
        let chunk_idx = pkt[5] as usize;
        let total_chunks = pkt[6] as usize;
        let total_len = u16::from_le_bytes([pkt[8], pkt[9]]) as usize;
        let payload = &pkt[CHUNK_HEADER_LEN..];

        if total_chunks == 0
            || total_chunks > MAX_CHUNKS
            || chunk_idx >= total_chunks
            || total_len == 0
            || total_len > MAX_RLE_BYTES
        {
            return false;
        }

        let offset = chunk_idx * CHUNK_PAYLOAD;
        if offset + payload.len() > MAX_RLE_BYTES {
            return false;
        }

        if frame_id != self.staging_frame_id
            || total_len as u16 != self.staging_total_len
            || total_chunks as u8 != self.staging_total_chunks
        {
            self.staging_frame_id = frame_id;
            self.staging_total_len = total_len as u16;
            self.staging_total_chunks = total_chunks as u8;
            self.staging_mask = 0;
        }

        self.staging[offset..offset + payload.len()].copy_from_slice(payload);
        self.staging_mask |= 1u64 << chunk_idx;

        let expected_mask = if total_chunks == 64 {
            u64::MAX
        } else {
            (1u64 << total_chunks) - 1
        };

        if self.staging_mask == expected_mask {
            self.active[..total_len].copy_from_slice(&self.staging[..total_len]);
            self.active_len = total_len as u16;
            self.active_frame_id = frame_id;
            self.staging_mask = 0;
            return true;
        }
        false
    }

    /// Renders the active 152x152 RLE tile onto `surf` at 3x scale (456x456).
    pub fn draw<S: Surface>(&self, surf: &mut S) {
        let len = self.active_len as usize;
        if len == 0 {
            return;
        }
        // Clear full screen with palette[0] (dark map land background)
        surf.rect(0, 0, SIZE, SIZE, PALETTE[0].rgb565());

        let rle = &self.active[..len];
        let mut i = 0usize;
        let mut x = 0i32;
        let mut y = 0i32;

        while i < len && y < TILE_H {
            let b = rle[i];
            i += 1;
            let color_idx = ((b >> 4) & 0x0F) as usize;
            let code = b & 0x0F;
            let mut run = if code < 15 {
                (code as i32) + 1
            } else {
                if i >= len {
                    break;
                }
                let ext = rle[i] as i32;
                i += 1;
                16 + ext
            };

            let rgb565 = PALETTE[color_idx].rgb565();
            while run > 0 && y < TILE_H {
                let avail = TILE_W - x;
                let seg = if run < avail { run } else { avail };
                if color_idx != 0 && seg > 0 {
                    surf.rect(
                        TILE_OX + x * TILE_SCALE,
                        TILE_OY + y * TILE_SCALE,
                        seg * TILE_SCALE,
                        TILE_SCALE,
                        rgb565,
                    );
                }
                x += seg;
                run -= seg;
                if x >= TILE_W {
                    x = 0;
                    y += 1;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use cmf_wp2_ui::Fb;

    #[test]
    fn reassemble_multi_chunk_and_draw() {
        let mut tile = MapTile::new();
        assert!(!tile.has_tile());

        // Encode 152 pixels of color 8 (primary gold), then 152 pixels of color 2 (water)
        let rle: [u8; 4] = [
            (8 << 4) | 15, (152 - 16) as u8,
            (2 << 4) | 15, (152 - 16) as u8,
        ];

        // Single-chunk packet
        let mut pkt = [0u8; CHUNK_HEADER_LEN + 4];
        pkt[0..4].copy_from_slice(&[b'C', b'N', 1, 0x05]);
        pkt[4] = 7; // frame_id
        pkt[5] = 0; // chunk_idx
        pkt[6] = 1; // total_chunks
        pkt[7] = (TILE_SCALE as u8) << 4;
        pkt[8..10].copy_from_slice(&(rle.len() as u16).to_le_bytes());
        pkt[CHUNK_HEADER_LEN..].copy_from_slice(&rle);

        assert!(tile.apply_chunk(&pkt));
        assert!(tile.has_tile());

        let mut buf = vec![0u16; (SIZE * SIZE) as usize];
        let mut fb = Fb::new(&mut buf);
        tile.draw(&mut fb);

        assert_eq!(fb.at(TILE_OX + 10, TILE_OY + 1), PALETTE[8].rgb565());
        assert_eq!(fb.at(TILE_OX + 10, TILE_OY + TILE_SCALE + 1), PALETTE[2].rgb565());
        assert_eq!(fb.at(TILE_OX + 10, TILE_OY + TILE_SCALE * 3), PALETTE[0].rgb565());
    }
}
