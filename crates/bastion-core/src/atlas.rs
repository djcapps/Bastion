use anyhow::{bail, Result};
use flate2::read::ZlibDecoder;
use std::collections::HashMap;
use std::io::Read;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AtlasMode {
    Braille,
    Hybrid,
}

/// Decoded, memory-resident DKB2 (Braille 2x4) or DKH2 (Hybrid Shaded Gothic ASCII) atlas.
/// Byte-for-byte compatible with Antigravity_Dark-Crusader-Fastfetch and bastion-studio.
pub struct Atlas {
    pub mode: AtlasMode,
    pub width: usize,
    pub height: usize,
    pub frame_count: usize,
    pub palette: Vec<(u8, u8, u8)>,
    /// 9 quantized live magic-pulse color tiers (0..9) -> ARGB 0xFFRRGGBB per palette index.
    pub pulse_argb: Vec<Vec<u32>>,
    pub fg_argb: Vec<u32>,
    pub bg_argb: Vec<u32>,
    raw: Vec<u8>,
    offsets: Vec<usize>,
    /// Small LRU cache of decompressed frame planes so 60-120fps pulse animation is near-zero CPU.
    cache: HashMap<usize, Vec<u8>>,
}

/// Flat packed render output ready for 120Hz Android Canvas draw calls with zero per-cell JNI overhead.
pub struct RenderedAtlasFrame {
    pub cols: usize,
    pub rows: usize,
    /// UTF-16 code units (0x2800..0x28FF for Braille, ASCII 32..126 for Hybrid).
    pub glyphs: Vec<u16>,
    /// Foreground ARGB (0xFFRRGGBB, or 0 for empty).
    pub fg: Vec<u32>,
    /// Background ARGB (0xFFRRGGBB, or 0 for pure black transparent).
    pub bg: Vec<u32>,
}

impl Atlas {
    pub fn from_bytes(data: Vec<u8>) -> Result<Self> {
        if data.len() < 12 {
            bail!("Atlas too short ({} bytes)", data.len());
        }
        let mode = match &data[0..4] {
            b"DKB2" => AtlasMode::Braille,
            b"DKH2" => AtlasMode::Hybrid,
            other => bail!("Unsupported atlas magic: {:?}", other),
        };
        let width = u16::from_le_bytes([data[4], data[5]]) as usize;
        let height = u16::from_le_bytes([data[6], data[7]]) as usize;
        let frame_count = u16::from_le_bytes([data[8], data[9]]) as usize;
        let colors = u16::from_le_bytes([data[10], data[11]]) as usize;

        let mut pos = 12usize;
        if data.len() < pos + colors * 3 + frame_count * 4 {
            bail!("Atlas header truncated");
        }

        let mut palette = Vec::with_capacity(colors);
        let mut fg_argb = Vec::with_capacity(colors);
        let mut bg_argb = Vec::with_capacity(colors);
        for i in 0..colors {
            let r = data[pos + 3 * i];
            let g = data[pos + 3 * i + 1];
            let b = data[pos + 3 * i + 2];
            palette.push((r, g, b));
            let argb = 0xFF00_0000u32 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
            fg_argb.push(argb);
            bg_argb.push(if i == 0 { 0 } else { argb });
        }
        pos += colors * 3;

        // Exact 9-tier violet-white live magic pulse LUT matching knight_engine.py
        let mut pulse_argb = Vec::with_capacity(9);
        for tier in 0..9 {
            let delta = (tier as f32 - 4.0) / 4.0;
            let mut row = Vec::with_capacity(colors);
            for &(r, g, b) in &palette {
                let (rf, gf, bf) = (r as f32, g as f32, b as f32);
                let (nr, ng, nb) = if delta >= 0.0 {
                    (
                        (rf + (246.0 - rf) * 0.42 * delta).round().clamp(0.0, 255.0) as u32,
                        (gf + (242.0 - gf) * 0.36 * delta).round().clamp(0.0, 255.0) as u32,
                        (bf + (255.0 - bf) * 0.48 * delta).round().clamp(0.0, 255.0) as u32,
                    )
                } else {
                    let s = 1.0 + 0.24 * delta;
                    (
                        (rf * s * 0.92).round().clamp(0.0, 255.0) as u32,
                        (gf * s * 0.86).round().clamp(0.0, 255.0) as u32,
                        (bf * (0.86 + 0.14 * (1.0 + delta))).round().clamp(0.0, 255.0) as u32,
                    )
                };
                row.push(0xFF00_0000u32 | (nr << 16) | (ng << 8) | nb);
            }
            pulse_argb.push(row);
        }

        let mut offsets = Vec::with_capacity(frame_count + 1);
        let sizes_start = pos;
        pos += frame_count * 4;
        offsets.push(pos);
        for i in 0..frame_count {
            let sz = u32::from_le_bytes([
                data[sizes_start + 4 * i],
                data[sizes_start + 4 * i + 1],
                data[sizes_start + 4 * i + 2],
                data[sizes_start + 4 * i + 3],
            ]) as usize;
            pos += sz;
            offsets.push(pos);
        }
        if pos != data.len() {
            bail!(
                "Incomplete atlas data: expected {} bytes, got {}",
                pos,
                data.len()
            );
        }

        Ok(Self {
            mode,
            width,
            height,
            frame_count,
            palette,
            pulse_argb,
            fg_argb,
            bg_argb,
            raw: data,
            offsets,
            cache: HashMap::new(),
        })
    }

    fn frame_planes(&mut self, idx: usize) -> Result<&[u8]> {
        if !self.cache.contains_key(&idx) {
            if self.cache.len() >= 8 {
                self.cache.clear();
            }
            let start = self.offsets[idx];
            let end = self.offsets[idx + 1];
            let mut decoder = ZlibDecoder::new(&self.raw[start..end]);
            let expected_planes = match self.mode {
                AtlasMode::Braille => 3,
                AtlasMode::Hybrid => 4,
            };
            let mut buf = Vec::with_capacity(self.width * self.height * expected_planes);
            decoder.read_to_end(&mut buf)?;
            self.cache.insert(idx, buf);
        }
        Ok(self.cache.get(&idx).unwrap().as_slice())
    }

    /// Render the frame at `angle_deg` into a flat `(cols, rows)` cell buffer with live magic pulse.
    pub fn render_grid(
        &mut self,
        angle_deg: f32,
        target_cols: usize,
        target_rows: usize,
        pulse_time: Option<f32>,
    ) -> Result<RenderedAtlasFrame> {
        let w = target_cols.max(1);
        let h = target_rows.max(1);
        let norm_angle = angle_deg.rem_euclid(360.0);
        let idx = ((norm_angle * self.frame_count as f32 / 360.0).round() as usize)
            % self.frame_count;

        let src_w = self.width;
        let src_h = self.height;
        let size = src_w * src_h;
        let mode = self.mode;

        let xs: Vec<usize> = (0..w)
            .map(|i| (((i as f32 + 0.5) * src_w as f32 / w as f32) as usize).min(src_w - 1))
            .collect();
        let ys: Vec<usize> = (0..h)
            .map(|i| (((i as f32 + 0.5) * src_h as f32 / h as f32) as usize).min(src_h - 1))
            .collect();

        let do_pulse = pulse_time.is_some();
        let (sin_y, cos_x) = if let Some(pt) = pulse_time {
            let t_main = pt * 3.1;
            let t_spark = pt * 7.4;
            (
                (0..src_h).map(|y| (t_main + y as f32 * 0.14).sin()).collect::<Vec<_>>(),
                (0..src_w).map(|x| (t_spark + x as f32 * 0.21).cos()).collect::<Vec<_>>(),
            )
        } else {
            (Vec::new(), Vec::new())
        };

        // Ensure frame is cached before borrowing slices alongside LUTs
        self.frame_planes(idx)?;
        let raw = self.cache.get(&idx).unwrap();
        let fg_lut = &self.fg_argb;
        let bg_lut = &self.bg_argb;
        let pulse_lut = &self.pulse_argb;

        let total = w * h;
        let mut glyphs = vec![32u16; total];
        let mut fg = vec![0u32; total];
        let mut bg = vec![0u32; total];

        match mode {
            AtlasMode::Braille => {
                let bits_plane = &raw[0..size];
                let fg_plane = &raw[size..2 * size];
                let mag_plane = &raw[2 * size..3 * size];

                for (dy, &sy) in ys.iter().enumerate() {
                    let row_src = sy * src_w;
                    let row_dst = dy * w;
                    let sin_val = if do_pulse { sin_y[sy] } else { 0.0 };
                    for (dx, &sx) in xs.iter().enumerate() {
                        let bits = bits_plane[row_src + sx];
                        if bits == 0 {
                            continue;
                        }
                        let fidx = fg_plane[row_src + sx] as usize;
                        let mval = mag_plane[row_src + sx];
                        let color = if do_pulse && mval >= 2 {
                            let wave = 0.65 * sin_val + 0.35 * cos_x[sx];
                            let tier = (4.0 + (wave * 4.0 * (mval as f32 / 15.0)).round())
                                .clamp(0.0, 8.0) as usize;
                            pulse_lut[tier][fidx]
                        } else {
                            fg_lut[fidx]
                        };
                        glyphs[row_dst + dx] = 0x2800u16 + bits as u16;
                        fg[row_dst + dx] = color;
                    }
                }
            }
            AtlasMode::Hybrid => {
                let g_plane = &raw[0..size];
                let f_plane = &raw[size..2 * size];
                let bg_plane = &raw[2 * size..3 * size];
                let m_plane = &raw[3 * size..4 * size];

                for (dy, &sy) in ys.iter().enumerate() {
                    let row_src = sy * src_w;
                    let row_dst = dy * w;
                    let sin_val = if do_pulse { sin_y[sy] } else { 0.0 };
                    for (dx, &sx) in xs.iter().enumerate() {
                        let ch = g_plane[row_src + sx];
                        if ch == 32 {
                            continue;
                        }
                        let fidx = f_plane[row_src + sx] as usize;
                        let bidx = bg_plane[row_src + sx] as usize;
                        let mval = m_plane[row_src + sx];
                        let color = if do_pulse && mval >= 2 {
                            let wave = 0.65 * sin_val + 0.35 * cos_x[sx];
                            let tier = (4.0 + (wave * 4.0 * (mval as f32 / 15.0)).round())
                                .clamp(0.0, 8.0) as usize;
                            pulse_lut[tier][fidx]
                        } else {
                            fg_lut[fidx]
                        };
                        glyphs[row_dst + dx] = ch as u16;
                        fg[row_dst + dx] = color;
                        bg[row_dst + dx] = bg_lut[bidx];
                    }
                }
            }
        }

        Ok(RenderedAtlasFrame {
            cols: w,
            rows: h,
            glyphs,
            fg,
            bg,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loads_real_dark_crusader_atlases_if_present() {
        let base = std::path::Path::new(r"C:\Users\djcap\Projects\Antigravity_Dark-Crusader-Fastfetch\assets");
        let dkb = base.join("braille_96.dkb");
        let dkh = base.join("hybrid_96.dkh");
        if dkb.exists() {
            let mut a = Atlas::from_bytes(std::fs::read(&dkb).unwrap()).unwrap();
            assert_eq!(a.mode, AtlasMode::Braille);
            assert_eq!(a.frame_count, 240);
            let f = a.render_grid(22.5, 96, 60, Some(1.25)).unwrap();
            assert_eq!(f.glyphs.len(), 96 * 60);
            assert!(f.glyphs.iter().any(|&g| g >= 0x2801));
        }
        if dkh.exists() {
            let mut a = Atlas::from_bytes(std::fs::read(&dkh).unwrap()).unwrap();
            assert_eq!(a.mode, AtlasMode::Hybrid);
            let f = a.render_grid(180.0, 96, 60, Some(0.75)).unwrap();
            assert!(f.fg.iter().any(|&c| c != 0));
        }
    }
}
