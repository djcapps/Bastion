#!/usr/bin/env python3
"""Bastion Studio Exact Baker — preserves the exact Antigravity Dark Crusader DKB2/DKH2 pipeline.

Exact sequence preserved from Antigravity_Dark-Crusader-Fastfetch/tools/bake_all.py:
  - DKB2: Truecolor 2x4 Unicode Braille engraving (8 sub-pixels/cell) + 4-bit live magic channel
  - DKH2: Hybrid Shaded Gothic ASCII (24-sample directional glyph correlation against CascadiaMono
          + dark interior armor fill BG + luminous magic-core bloom BG + 4-bit live magic channel)

Supported inputs:
  1. 3D mesh (.glb / .obj / .ply) -> fast pure-CPU orthographic 240-angle Z-buffered turntable render
  2. 8-view turnaround directory (000_*.png .. 315_*.png) -> DIS optical-flow 360-deg synthesis
  3. Single hero portrait image (.png / .jpg) -> sculptural 2.5D depth-relief turntable (or Stage-1 3D)
"""
from __future__ import annotations

import json
import math
import os
import struct
import time
import zlib
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROWS_PER_COL = 0.625
DEFAULT_WIDTHS = (96, 144)
DEFAULT_STEPS = 240

# Curated structural/gothic ASCII glyphs ONLY (identical to Antigravity Dark Crusader baker)
ASCII_CHARS = ".,:;'`^~_-|!/\\()[]{}<>+*=xvzocskHMN80O@#%$&"
ASCII_BYTES = np.frombuffer(ASCII_CHARS.encode("ascii"), dtype=np.uint8)

# Deterministic 4x4 Bayer ordered dither matrix (zero temporal static during spin)
BAYER4 = (
    np.array(
        [
            [0, 8, 2, 10],
            [12, 4, 14, 6],
            [3, 11, 1, 9],
            [15, 7, 13, 5],
        ],
        dtype=np.float32,
    )
    / 16.0
)

BRAILLE_BITS = np.array(
    [
        [0x01, 0x08],
        [0x02, 0x10],
        [0x04, 0x20],
        [0x40, 0x80],
    ],
    dtype=np.uint8,
)

# Magic aura presets: (outer_glow_rgb, bloom_bg_rgb, core_tint_rgb, hue_detector_name)
MAGIC_PRESETS: dict[str, tuple[tuple[float, float, float], tuple[float, float, float], tuple[float, float, float]]] = {
    "umbral_violet": ((142.0, 124.0, 250.0), (46.0, 36.0, 96.0), (232.0, 224.0, 255.0)),
    "solar_gold":    ((250.0, 196.0, 88.0),  (88.0, 62.0, 20.0), (255.0, 244.0, 206.0)),
    "ember_crimson": ((248.0, 82.0, 74.0),   (94.0, 24.0, 28.0), (255.0, 214.0, 206.0)),
    "arcane_cyan":   ((86.0, 218.0, 250.0),  (22.0, 70.0, 92.0), (218.0, 248.0, 255.0)),
    "blight_emerald":((92.0, 236.0, 140.0),  (24.0, 78.0, 44.0), (216.0, 255.0, 228.0)),
    "frost_ice":     ((148.0, 198.0, 252.0), (32.0, 56.0, 94.0), (234.0, 244.0, 255.0)),
}

RGB_W = np.array([0.30, 0.58, 0.12], dtype=np.float32)
SQRT_RGB_W = np.sqrt(RGB_W)


def build_palette_for_preset(magic_preset: str = "umbral_violet", sample_rgb: np.ndarray | None = None) -> np.ndarray:
    """Build a 256-entry RGB palette preserving exact Dark Crusader ramp structure
    while adapting the magic aura ramp and optional character-specific accents."""
    glow_rgb, _, core_rgb = MAGIC_PRESETS.get(magic_preset, MAGIC_PRESETS["umbral_violet"])
    g_max = max(glow_rgb) / 255.0
    glow_ink = tuple(min(1.42, (c / 255.0) / max(0.35, g_max) * 1.15) for c in glow_rgb)
    mid_ink = tuple(0.55 * a + 0.45 * 1.05 for a in glow_ink)

    # 8 rich chromatic material ramps x 31 tones = 248 + 7 highlight cores + 1 transparent black = 256
    ramps = [
        (0.95, 0.96, 1.03),  # 0: Cold dark steel / pewter
        (1.06, 0.98, 0.94),  # 1: Weathered iron / chainmail
        (1.18, 0.94, 0.72),  # 2: Aged leather / brass / gold trim
        (1.24, 0.56, 0.62),  # 3: Oxblood crimson cloth / ribbons
        (0.76, 1.12, 0.84),  # 4: Moss / emerald / muted forest cloth & patina
        glow_ink,            # 5: Primary magic outer aura
        mid_ink,             # 6: Luminous magic mid-glow
        (0.98, 0.98, 1.06),  # 7: Ice-white highlight / bright steel edge
    ]

    # If a character sample is given, replace ramp 4 with its most vivid non-neutral cloth/armor tint!
    if sample_rgb is not None and len(sample_rgb) > 64:
        f = sample_rgb.astype(np.float32)
        mx = f.max(axis=1)
        mn = f.min(axis=1)
        sat = (mx - mn) / np.maximum(mx, 1.0)
        vivid = f[(mx > 45.0) & (sat > 0.24)]
        if len(vivid) >= 32:
            med = np.median(vivid, axis=0)
            m_norm = med / max(float(med.mean()), 1.0)
            ramps[4] = tuple(float(np.clip(c, 0.45, 1.38)) for c in m_norm)

    colors: list[tuple[int, int, int]] = [(0, 0, 0)]
    for ink in ramps:
        for lv in range(31):
            t = (lv / 30.0) ** 1.18
            base = 14.0 + t * 241.0
            rgb = tuple(int(np.clip(round(base * c), 0, 255)) for c in ink)
            colors.append(rgb)

    # 7 luminous core steps blending glow_rgb -> core_rgb -> pure white
    for k in range(7):
        u = k / 6.0
        if u < 0.7:
            t = u / 0.7
            c = tuple(int(np.clip(round(glow_rgb[i] * (1.0 - t) + core_rgb[i] * t), 0, 255)) for i in range(3))
        else:
            t = (u - 0.7) / 0.3
            c = tuple(int(np.clip(round(core_rgb[i] * (1.0 - t) + 255.0 * t), 0, 255)) for i in range(3))
        colors.append(c)

    assert len(colors) == 256
    return np.array(colors, dtype=np.uint8)


def _find_mono_font() -> str:
    candidates = [
        os.environ.get("BASTION_FONT", ""),
        os.environ.get("CRUSADER_FONT", ""),
        str(Path(__file__).resolve().parent / "CascadiaMono.ttf"),
        str(Path(__file__).resolve().parent.parent / "android" / "app" / "src" / "main" / "assets" / "fonts" / "CascadiaMono.ttf"),
        r"C:\Windows\Fonts\CascadiaMono.ttf",
        r"C:\Windows\Fonts\consola.ttf",
        "/usr/share/fonts/truetype/cascadia/CascadiaMono.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationMono-Regular.ttf",
    ]
    for p in candidates:
        if p and Path(p).is_file():
            return p
    raise FileNotFoundError("No monospace TTF font found for ASCII template rasterization")


_TEMPLATES_CACHE: tuple[np.ndarray, np.ndarray] | None = None


def get_ascii_templates() -> tuple[np.ndarray, np.ndarray]:
    global _TEMPLATES_CACHE
    if _TEMPLATES_CACHE is not None:
        return _TEMPLATES_CACHE
    font = ImageFont.truetype(_find_mono_font(), 44)
    cw = round(font.getlength("M"))
    asc, desc = font.getmetrics()
    ch = cw * 2
    baseline = (ch - asc - desc) // 2 + asc

    stamps = []
    for char in ASCII_CHARS:
        im = Image.new("L", (cw, ch), 0)
        ImageDraw.Draw(im).text((0, baseline), char, font=font, fill=255, anchor="ls")
        stamps.append(np.asarray(im.resize((4, 6), Image.Resampling.BOX), dtype=np.float32).ravel() / 255.0)
    stamps_arr = np.array(stamps, dtype=np.float32)
    density = stamps_arr.mean(axis=1)
    centered = stamps_arr - density[:, None]
    centered /= np.sqrt((centered ** 2).mean(axis=1)[:, None]) + 1e-4
    norm_dens = (density - density.min()) / max(1e-5, (density.max() - density.min()))
    _TEMPLATES_CACHE = (centered.T.copy(), norm_dens.astype(np.float32))
    return _TEMPLATES_CACHE


def quantize_rgb(rgb_flat: np.ndarray, valid_mask: np.ndarray, palette_w: np.ndarray) -> np.ndarray:
    out = np.zeros(len(rgb_flat), dtype=np.uint8)
    if not np.any(valid_mask):
        return out
    pts = rgb_flat[valid_mask].astype(np.float32) * SQRT_RGB_W[None, :]
    pal = palette_w[1:]
    p_sq = (pal * pal).sum(axis=1)[None, :]
    idx = np.empty(len(pts), dtype=np.uint8)
    step = 4096
    for i in range(0, len(pts), step):
        c = pts[i : i + step]
        d = (c * c).sum(axis=1)[:, None] + p_sq - 2.0 * (c @ pal.T)
        idx[i : i + step] = np.argmin(d, axis=1).astype(np.uint8) + 1
    out[valid_mask] = idx
    return out


def detect_magic_mask(rgb: np.ndarray, fg_mask: np.ndarray | None = None) -> np.ndarray:
    """Detect luminous arcane/emissive regions (glowing halo, runes, weapon edges, eyes, flames)
    from high-chroma or incandescent pixels so live magic pulse animates them automatically."""
    f = rgb.astype(np.float32)
    r, g, b = f[:, :, 0], f[:, :, 1], f[:, :, 2]
    mx = np.maximum(np.maximum(r, g), b)
    mn = np.minimum(np.minimum(r, g), b)
    sat = (mx - mn) / np.maximum(mx, 1.0)

    # Bright saturated energy (violet/cyan/gold/crimson flames) OR incandescent specular cores
    energy = np.clip((mx - 115.0) / 110.0, 0.0, 1.0) * np.clip((sat - 0.16) / 0.42, 0.0, 1.0)
    incandescent = np.clip((mx - 205.0) / 50.0, 0.0, 1.0) * 0.72
    mag = np.maximum(energy, incandescent)
    if fg_mask is not None:
        mag *= fg_mask.astype(np.float32)
    # Smooth slightly to eliminate isolated 1px speckles
    mag = cv2.GaussianBlur(mag, (0, 0), 1.0)
    return np.clip(mag, 0.0, 1.0)


def auto_pick_magic_preset(rgb: np.ndarray, magic: np.ndarray) -> str:
    hot = rgb[magic > 0.35]
    if len(hot) < 16:
        return "umbral_violet"
    med = np.median(hot.astype(np.float32), axis=0)
    r, g, b = float(med[0]), float(med[1]), float(med[2])
    if b > r * 1.15 and b > g * 1.15:
        return "arcane_cyan" if g > r * 1.15 else "umbral_violet"
    if r > b * 1.35 and g > b * 1.15:
        return "solar_gold"
    if r > g * 1.35 and r > b * 1.25:
        return "ember_crimson"
    if g > r * 1.20 and g > b * 1.15:
        return "blight_emerald"
    return "umbral_violet"


def enhance_for_terminal(rgb: np.ndarray, magic: np.ndarray, magic_preset: str) -> tuple[np.ndarray, np.ndarray]:
    """Exact Antigravity sculptural unsharp + tone-curve + magic aura enhancer."""
    glow_rgb, _, core_rgb = MAGIC_PRESETS.get(magic_preset, MAGIC_PRESETS["umbral_violet"])
    f = rgb.astype(np.float32)
    blur = cv2.GaussianBlur(f, (0, 0), 1.35)
    f = np.clip(f + 0.62 * (f - blur), 0.0, 255.0)

    mx = f.max(axis=2)
    fg = mx >= 10.0

    lifted = np.where(fg[:, :, None], np.power(np.clip(f / 255.0, 0.0, 1.0), 0.68) * 255.0, 0.0)
    deep_shadow = np.clip((mx - 10.0) / 38.0, 0.0, 1.0)
    lifted *= (0.48 + 0.52 * deep_shadow)[:, :, None]

    # Rich crimson/oxblood accents
    r, g, b = lifted[:, :, 0], lifted[:, :, 1], lifted[:, :, 2]
    ox = np.clip((r - g - 8.0) / 26.0, 0.0, 1.0) * (r > b).astype(np.float32)
    lifted[:, :, 0] = np.clip(r + ox * 42.0, 0.0, 255.0)
    lifted[:, :, 1] = np.clip(g - ox * 9.0, 0.0, 255.0)
    lifted[:, :, 2] = np.clip(b - ox * 4.0, 0.0, 255.0)

    m = np.clip(magic, 0.0, 1.0)
    m_aura = np.clip(np.maximum(m, cv2.GaussianBlur(m, (0, 0), 2.2) * 0.72), 0.0, 1.0)
    core = np.clip((mx - 140.0) / 85.0, 0.0, 1.0) * np.clip(m * 1.4, 0.0, 1.0)

    aura_layer = np.stack([glow_rgb[0] * m_aura, glow_rgb[1] * m_aura, glow_rgb[2] * m_aura], axis=2)
    core_layer = np.stack([core_rgb[0] * core, core_rgb[1] * core, core_rgb[2] * core], axis=2)
    lifted = np.clip(np.maximum(lifted, aura_layer) + core_layer * 0.65, 0.0, 255.0)

    lifted[~fg & (m_aura < 0.14)] = 0.0
    return lifted, m_aura


def encode_braille(
    rgb_f: np.ndarray,
    magic: np.ndarray,
    width: int,
    palette_w: np.ndarray,
    magic_preset: str,
) -> bytes:
    """Exact DKB2 planar Braille 2x4 encoder."""
    _, _, core_rgb = MAGIC_PRESETS.get(magic_preset, MAGIC_PRESETS["umbral_violet"])
    h = round(width * ROWS_PER_COL)
    bw, bh = width * 2, h * 4

    sub_rgb = cv2.resize(rgb_f, (bw, bh), interpolation=cv2.INTER_AREA).astype(np.float32)
    sub_mag = cv2.resize(magic, (bw, bh), interpolation=cv2.INTER_AREA).astype(np.float32)

    lum = (0.28 * sub_rgb[:, :, 0] + 0.56 * sub_rgb[:, :, 1] + 0.16 * sub_rgb[:, :, 2]) / 255.0
    lum_max = sub_rgb.max(axis=2) / 255.0
    val = 0.48 * lum + 0.52 * lum_max

    v_blur = cv2.GaussianBlur(val, (0, 0), 1.0)
    ridge = np.maximum(0.0, val - v_blur)
    dens = np.clip(np.power(np.clip(val, 0.0, 1.0), 0.66) + 0.80 * ridge + 0.32 * sub_mag, 0.0, 1.0)

    bayer = np.tile(BAYER4, (bh // 4 + 1, bw // 2 + 1))[:bh, :bw]
    thresh = 0.06 + 0.58 * bayer

    above_void = (lum_max > 0.055) | (sub_mag > 0.14)
    lit = above_void & ((dens > thresh) | (ridge > 0.11) | (sub_mag > 0.36))

    lit_cells = lit.reshape(h, 4, width, 2).transpose(0, 2, 1, 3)
    bits = (lit_cells.astype(np.uint8) * BRAILLE_BITS[None, None, :, :]).sum(axis=(2, 3), dtype=np.uint8)

    sub_c = sub_rgb.reshape(h, 4, width, 2, 3).transpose(0, 2, 1, 3, 4)
    w_dot = lit_cells.astype(np.float32) * (0.35 + 0.65 * (sub_c.max(axis=4) / 255.0))
    w_sum = w_dot.sum(axis=(2, 3))
    non_empty = bits > 0
    safe_w = np.where(w_sum > 1e-5, w_sum, 1.0)
    cell_rgb = (sub_c * w_dot[:, :, :, :, None]).sum(axis=(2, 3)) / safe_w[:, :, None]

    cell_mag = sub_mag.reshape(h, 4, width, 2).max(axis=(1, 3))
    cell_rgb = np.clip(cell_rgb * 1.50 + 11.0 * non_empty[:, :, None], 0.0, 255.0)
    hi_mag = np.clip((cell_mag - 0.42) / 0.58, 0.0, 1.0)[:, :, None]
    core_arr = np.array(core_rgb, dtype=np.float32)
    cell_rgb = np.clip(cell_rgb * (1.0 - 0.45 * hi_mag) + core_arr * (0.45 * hi_mag), 0.0, 255.0)
    fg_idx = quantize_rgb(cell_rgb.reshape(-1, 3), non_empty.reshape(-1), palette_w).reshape(h, width)

    mag_u8 = np.where(non_empty, np.clip(np.rint(cell_mag * 15.0), 0, 15).astype(np.uint8), 0)
    return zlib.compress(bits.tobytes() + fg_idx.tobytes() + mag_u8.tobytes(), level=6)


def encode_hybrid_ascii(
    rgb_f: np.ndarray,
    magic: np.ndarray,
    width: int,
    palette_w: np.ndarray,
    magic_preset: str,
) -> bytes:
    """Exact DKH2 Hybrid Shaded Gothic ASCII encoder."""
    _, bloom_bg, _ = MAGIC_PRESETS.get(magic_preset, MAGIC_PRESETS["umbral_violet"])
    templates, density = get_ascii_templates()
    h = round(width * ROWS_PER_COL)
    sw, sh = width * 4, h * 6

    sub_rgb = cv2.resize(rgb_f, (sw, sh), interpolation=cv2.INTER_AREA).astype(np.float32)
    sub_mag = cv2.resize(magic, (sw, sh), interpolation=cv2.INTER_AREA).astype(np.float32)

    v = sub_rgb.max(axis=2)
    cells = v.reshape(h, 6, width, 4).transpose(0, 2, 1, 3).reshape(h, width, 24)
    mean = cells.mean(axis=2)
    peak = cells.max(axis=2)
    cover = (cells > 12.0).mean(axis=2)

    raw = cells - mean[:, :, None]
    dev = np.sqrt(np.mean(raw ** 2, axis=2))
    norm = raw / (dev[:, :, None] + 4.0)
    corr = (norm.reshape(-1, 24) @ templates).reshape(h, width, -1) / 24.0

    broad = cv2.GaussianBlur(mean, (0, 0), 1.2)
    ridge = mean - broad
    value = np.maximum(mean * 0.76 + peak * 0.24, mean + np.maximum(0.0, ridge) * 0.44)

    wanted = np.clip(
        0.26 + 0.66 * np.sqrt(np.minimum(value, 165.0) / 165.0) + 0.16 * np.tanh(ridge / 14.0),
        0.10,
        0.99,
    )
    wanted *= np.minimum(0.35 + cover * 0.72, 1.0)

    edge_strength = np.clip(dev / 26.0, 0.20, 1.0)
    score = edge_strength[:, :, None] * corr * 1.18 - 0.76 * np.abs(density[None, None, :] - wanted[:, :, None])
    best = np.argmax(score, axis=2)
    glyphs = ASCII_BYTES[best].copy()

    cell_mag = sub_mag.reshape(h, 6, width, 4).max(axis=(1, 3))
    empty = (cover < 0.08) & (peak < 16.0) & (cell_mag < 0.14)
    glyphs[empty] = 32

    c_rgb = sub_rgb.reshape(h, 6, width, 4, 3).transpose(0, 2, 1, 3, 4).reshape(h, width, 24, 3)
    w_pix = np.clip(cells / 255.0, 0.02, 1.0) ** 1.3
    fg_rgb = (c_rgb * w_pix[:, :, :, None]).sum(axis=2) / w_pix.sum(axis=2)[:, :, None]
    fg_rgb = np.clip(fg_rgb * 1.28 + 6.0 * (~empty)[:, :, None], 0.0, 255.0)

    non_empty = ~empty
    fg_idx = quantize_rgb(fg_rgb.reshape(-1, 3), non_empty.reshape(-1), palette_w).reshape(h, width)

    solid_interior = non_empty & (cover >= 0.70) & (mean >= 18.0) & (cell_mag < 0.30)
    if width >= 96:
        solid_interior = cv2.erode(solid_interior.astype(np.uint8), np.ones((2, 2), np.uint8)).astype(bool)

    magic_bloom = non_empty & (cell_mag >= 0.52) & (peak >= 160.0)
    bg_mask = solid_interior | magic_bloom
    bg_rgb = np.zeros_like(fg_rgb)
    bg_rgb[solid_interior] = np.clip(fg_rgb[solid_interior] * 0.36, 14.0, 78.0)
    bg_rgb[magic_bloom] = np.array(bloom_bg, dtype=np.float32)

    bg_idx = quantize_rgb(bg_rgb.reshape(-1, 3), bg_mask.reshape(-1), palette_w).reshape(h, width)
    mag_u8 = np.where(non_empty, np.clip(np.rint(cell_mag * 15.0), 0, 15).astype(np.uint8), 0)

    return zlib.compress(glyphs.tobytes() + fg_idx.tobytes() + bg_idx.tobytes() + mag_u8.tobytes(), level=6)


def write_atlas(path: Path, magic_hdr: bytes, width: int, palette: np.ndarray, frames: list[bytes]) -> None:
    h = round(width * ROWS_PER_COL)
    header = struct.pack("<4sHHHH", magic_hdr, width, h, len(frames), len(palette))
    pal_bytes = palette.tobytes()
    sizes = struct.pack("<" + "I" * len(frames), *(len(f) for f in frames))
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_bytes(header + pal_bytes + sizes + b"".join(frames))
    tmp.replace(path)


# =============================================================================
# TURNTABLE SYNTHESIZERS (GLB 3D Mesh / 8-View Sheet / Single Portrait Image)
# =============================================================================

def _fit_character_square(rgba_or_rgb: np.ndarray, size: int = 560) -> tuple[np.ndarray, np.ndarray]:
    """Segment foreground cleanly (alpha or dark/uniform background removal) and center inside size x size."""
    if rgba_or_rgb.ndim == 3 and rgba_or_rgb.shape[2] == 4:
        rgb = rgba_or_rgb[:, :, :3].copy()
        alpha = rgba_or_rgb[:, :, 3]
        fg = alpha > 24
    else:
        rgb = rgba_or_rgb[:, :, :3].copy()
        h, w = rgb.shape[:2]
        # Estimate border background color from 4 corners
        corners = np.vstack([
            rgb[:16, :16].reshape(-1, 3),
            rgb[:16, -16:].reshape(-1, 3),
            rgb[-16:, :16].reshape(-1, 3),
            rgb[-16:, -16:].reshape(-1, 3),
        ]).astype(np.float32)
        bg_med = np.median(corners, axis=0)
        dist = np.linalg.norm(rgb.astype(np.float32) - bg_med[None, None, :], axis=2)
        # If dark background, keep anything luminous; if bright/colored studio backdrop, remove near-border color
        if bg_med.max() < 28.0:
            fg = rgb.max(axis=2) > 14
        else:
            fg = dist > 26.0
            # Flood-fill from corners to avoid punching holes inside white/silver armor!
            border_mask = (dist <= 32.0).astype(np.uint8)
            ff_mask = np.zeros((h + 2, w + 2), dtype=np.uint8)
            for seed in [(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)]:
                if border_mask[seed[1], seed[0]]:
                    cv2.floodFill(border_mask, ff_mask, seed, 2)
            fg = border_mask != 2

    # Clean tiny islands & crop tightly around character bounding box
    fg_u8 = cv2.morphologyEx(fg.astype(np.uint8), cv2.MORPH_OPEN, np.ones((3, 3), np.uint8))
    ys, xs = np.where(fg_u8 > 0)
    if len(xs) < 16:
        out_rgb = cv2.resize(rgb, (size, size), interpolation=cv2.INTER_AREA)
        return out_rgb, np.ones((size, size), dtype=bool)

    x0, x1 = int(xs.min()), int(xs.max()) + 1
    y0, y1 = int(ys.min()), int(ys.max()) + 1
    crop_rgb = rgb[y0:y1, x0:x1]
    crop_fg = fg_u8[y0:y1, x0:x1]
    crop_rgb = np.where(crop_fg[:, :, None] > 0, crop_rgb, 0)

    # Fit inside 90% height/width margin so crown/weapons never clip
    ch, cw = crop_rgb.shape[:2]
    scale = min((size * 0.90) / max(cw, 1), (size * 0.92) / max(ch, 1))
    nw, nh = max(1, round(cw * scale)), max(1, round(ch * scale))
    r_rgb = cv2.resize(crop_rgb, (nw, nh), interpolation=cv2.INTER_AREA)
    r_fg = cv2.resize(crop_fg, (nw, nh), interpolation=cv2.INTER_NEAREST) > 0

    canvas = np.zeros((size, size, 3), dtype=np.uint8)
    mask = np.zeros((size, size), dtype=bool)
    ox = (size - nw) // 2
    oy = (size - nh) // 2
    canvas[oy : oy + nh, ox : ox + nw] = r_rgb
    mask[oy : oy + nh, ox : ox + nw] = r_fg
    return canvas, mask


class GlbTurntableRenderer:
    """Headless pure-CPU orthographic Z-buffered 3D mesh renderer (zero OpenGL/EGL dependency!).
    Renders glitch-free 360-degree turnarounds of any .glb/.obj mesh with gothic rim lighting."""

    def __init__(self, mesh_path: Path, size: int = 520) -> None:
        import trimesh

        self.size = size
        loaded = trimesh.load(str(mesh_path), force="mesh")
        if isinstance(loaded, trimesh.Scene):
            loaded = loaded.dump(concatenate=True)
        # Decimate ultra-dense meshes slightly if >45k faces for snappy CPU rendering
        if len(loaded.faces) > 45000:
            try:
                loaded = loaded.simplify_quadric_decimation(face_count=35000)
            except Exception:
                pass

        verts = np.asarray(loaded.vertices, dtype=np.float32)
        faces = np.asarray(loaded.faces, dtype=np.int32)
        # Normalize upright into [-0.44, 0.44] cube centered at origin
        vmin, vmax = verts.min(axis=0), verts.max(axis=0)
        center = (vmin + vmax) * 0.5
        scale = 0.88 / max(float((vmax - vmin).max()), 1e-5)
        self.verts = (verts - center) * scale
        self.faces = faces

        # Extract per-face base RGB color from vertex/material textures or fallback weathered steel
        face_rgb = np.full((len(faces), 3), [132.0, 134.0, 146.0], dtype=np.float32)
        try:
            vis = loaded.visual
            if hasattr(vis, "to_color"):
                vis = vis.to_color()
            if hasattr(vis, "face_colors") and vis.face_colors is not None and len(vis.face_colors) == len(faces):
                face_rgb = vis.face_colors[:, :3].astype(np.float32)
            elif hasattr(vis, "vertex_colors") and vis.vertex_colors is not None and len(vis.vertex_colors) == len(verts):
                vc = vis.vertex_colors[:, :3].astype(np.float32)
                face_rgb = vc[faces].mean(axis=1)
        except Exception:
            pass
        self.face_rgb = face_rgb
        self.face_normals = np.asarray(loaded.face_normals, dtype=np.float32)

    def render(self, angle_deg: float) -> tuple[np.ndarray, np.ndarray]:
        rad = math.radians(angle_deg)
        c, s = math.cos(rad), math.sin(rad)
        rot = np.array([[c, 0.0, s], [0.0, 1.0, 0.0], [-s, 0.0, c]], dtype=np.float32)

        v = self.verts @ rot.T
        n = self.face_normals @ rot.T

        # Backface cull (camera looks along -Z, visible faces have nz > -0.05)
        vis_mask = n[:, 2] > -0.05
        f_vis = self.faces[vis_mask]
        n_vis = n[vis_mask]
        col_vis = self.face_rgb[vis_mask]

        # Painter's sort back-to-front by face centroid Z (fast & rock-solid via cv2.fillConvexPoly)
        tri_v = v[f_vis]  # (M, 3, 3)
        z_mean = tri_v[:, :, 2].mean(axis=1)
        order = np.argsort(z_mean)
        tri_v = tri_v[order]
        n_vis = n_vis[order]
        col_vis = col_vis[order]

        # Gothic key + top rim + fill lighting
        key_dir = np.array([0.42, 0.58, 0.70], dtype=np.float32)
        key_dir /= np.linalg.norm(key_dir)
        rim_dir = np.array([-0.55, 0.65, -0.52], dtype=np.float32)
        rim_dir /= np.linalg.norm(rim_dir)

        diff = np.clip((n_vis * key_dir).sum(axis=1), 0.0, 1.0)
        rim = np.power(np.clip(1.0 - np.abs(n_vis[:, 2]), 0.0, 1.0), 2.2) * np.clip((n_vis * rim_dir).sum(axis=1) + 0.55, 0.0, 1.0)
        lit = 0.24 + 0.76 * diff + 0.34 * rim
        shaded = np.clip(col_vis * lit[:, None], 0.0, 255.0).astype(np.uint8)

        sz = self.size
        img = np.zeros((sz, sz, 3), dtype=np.uint8)
        px = ((tri_v[:, :, 0] + 0.5) * sz).astype(np.int32)
        py = ((0.5 - tri_v[:, :, 1]) * sz).astype(np.int32)
        pts = np.stack([px, py], axis=2)  # (M, 3, 2)

        for i in range(len(pts)):
            cv2.fillConvexPoly(img, pts[i], (int(shaded[i, 0]), int(shaded[i, 1]), int(shaded[i, 2])))

        fg = img.max(axis=2) > 4
        magic = detect_magic_mask(img, fg)
        return img, magic


class MultiViewSynthesizer:
    """DIS optical-flow 360-degree turnaround synthesizer from N evenly-spaced views (e.g. 8 views)."""

    def __init__(self, view_paths: list[Path], size: int = 560) -> None:
        self.size = size
        self.views: list[np.ndarray] = []
        self.masks: list[np.ndarray] = []
        self.magics: list[np.ndarray] = []
        for p in sorted(view_paths):
            im = np.asarray(Image.open(p).convert("RGBA"))
            sq, fg = _fit_character_square(im, size=size)
            self.views.append(sq)
            self.masks.append(fg)
            self.magics.append(detect_magic_mask(sq, fg))

        n = len(self.views)
        if n < 2:
            raise ValueError("MultiViewSynthesizer requires at least 2 turnaround views")
        self.step_deg = 360.0 / n
        dis = cv2.DISOpticalFlow_create(cv2.DISOPTICAL_FLOW_PRESET_MEDIUM)
        self.flows_fwd = []
        self.flows_bwd = []
        grays = [cv2.cvtColor(v, cv2.COLOR_RGB2GRAY) for v in self.views]
        for i in range(n):
            j = (i + 1) % n
            self.flows_fwd.append(dis.calc(grays[i], grays[j], None))
            self.flows_bwd.append(dis.calc(grays[j], grays[i], None))
        yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
        self.xx = xx
        self.yy = yy

    def render(self, angle_deg: float) -> tuple[np.ndarray, np.ndarray]:
        a = angle_deg % 360.0
        n = len(self.views)
        f_idx = a / self.step_deg
        i = int(math.floor(f_idx)) % n
        j = (i + 1) % n
        t = float(f_idx - math.floor(f_idx))
        if t < 1e-4:
            return self.views[i], self.magics[i]

        tf = np.float32(t)
        ot = np.float32(1.0 - t)
        flow_f = self.flows_fwd[i]
        flow_b = self.flows_bwd[i]

        map_ax = (self.xx - tf * flow_f[:, :, 0]).astype(np.float32)
        map_ay = (self.yy - tf * flow_f[:, :, 1]).astype(np.float32)
        map_bx = (self.xx - ot * flow_b[:, :, 0]).astype(np.float32)
        map_by = (self.yy - ot * flow_b[:, :, 1]).astype(np.float32)

        wa = cv2.remap(self.views[i], map_ax, map_ay, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)
        wb = cv2.remap(self.views[j], map_bx, map_by, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)
        ma = cv2.remap(self.magics[i], map_ax, map_ay, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)
        mb = cv2.remap(self.magics[j], map_bx, map_by, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)

        rgb = np.clip(wa.astype(np.float32) * ot + wb.astype(np.float32) * tf, 0.0, 255.0).astype(np.uint8)
        mag = np.clip(ma * ot + mb * tf, 0.0, 1.0)
        return rgb, mag


class SculpturalPortraitRenderer:
    """Fast CPU 2.5D sculptural depth-parallax turntable for a single portrait image
    when no 3D GPU Stage-1 worker or multi-view sheet is available.
    Produces a smooth subtle 3D coin/relief sway & rim-light sweep with zero double-limb artifacts."""

    def __init__(self, image_path: Path, size: int = 560) -> None:
        self.size = size
        im = np.asarray(Image.open(image_path).convert("RGBA"))
        self.rgb, self.fg = _fit_character_square(im, size=size)
        self.magic = detect_magic_mask(self.rgb, self.fg)
        # Estimate smooth cylindrical/distance-transform relief depth for genuine 3D parallax
        dist = cv2.distanceTransform(self.fg.astype(np.uint8), cv2.DIST_L2, 5)
        dist = cv2.GaussianBlur(dist / max(float(dist.max()), 1.0), (0, 0), 9.0)
        lum = cv2.cvtColor(self.rgb, cv2.COLOR_RGB2GRAY).astype(np.float32) / 255.0
        self.depth = np.clip(0.75 * np.sqrt(np.clip(dist, 0.0, 1.0)) + 0.25 * lum, 0.0, 1.0)
        yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
        self.xx = xx
        self.yy = yy

    def render(self, angle_deg: float) -> tuple[np.ndarray, np.ndarray]:
        # Smooth continuous 360-deg pendulum-turntable perspective + traveling specular/magic rim light
        rad = math.radians(angle_deg)
        yaw = math.sin(rad)  # -1 .. +1
        cx = self.size * 0.5
        # Subtle foreshortening + depth-weighted horizontal parallax (gives crisp sculptural volume!)
        scale_x = 1.0 - 0.14 * (yaw * yaw)
        shift_x = yaw * 24.0 * self.depth
        map_x = (cx + (self.xx - cx) / max(scale_x, 0.72) - shift_x).astype(np.float32)
        map_y = self.yy

        warped = cv2.remap(self.rgb, map_x, map_y, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT).astype(np.float32)
        wmag = cv2.remap(self.magic, map_x, map_y, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)
        wfg = cv2.remap(self.fg.astype(np.float32), map_x, map_y, cv2.INTER_NEAREST, borderMode=cv2.BORDER_CONSTANT) > 0.5

        # Traveling gothic rim light sweeping across armor contours with angle
        x_norm = (self.xx - cx) / max(cx, 1.0)
        light_sweep = 0.88 + 0.22 * np.clip(x_norm * yaw + 0.5, 0.0, 1.0)
        warped = np.clip(warped * light_sweep[:, :, None], 0.0, 255.0)
        warped[~wfg] = 0.0
        return warped.astype(np.uint8), np.where(wfg, wmag, 0.0)


@dataclass
class BakeResult:
    char_id: str
    name: str
    magic_preset: str
    widths: list[int]
    steps: int
    elapsed_sec: float
    files: dict[str, str]


def bake_character(
    char_id: str,
    name: str,
    source_path: Path,
    out_dir: Path,
    magic_preset: str = "auto",
    widths: tuple[int, ...] = DEFAULT_WIDTHS,
    steps: int = DEFAULT_STEPS,
    jobs: int = 8,
    progress_cb: Callable[[int, str], None] | None = None,
) -> BakeResult:
    """Bake any character input (.glb/.obj, multi-view folder, or single portrait image)
    into Bastion's exact DKB2 Braille 2x4 + DKH2 Hybrid Shaded ASCII atlases + preview PNG."""
    cv2.setNumThreads(1)
    t0 = time.monotonic()
    out_dir.mkdir(parents=True, exist_ok=True)

    if progress_cb:
        progress_cb(5, "loading_source")

    if source_path.is_dir():
        views = sorted([p for p in source_path.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp")])
        if len(views) >= 2:
            renderer = MultiViewSynthesizer(views)
            source_kind = f"multiview_{len(views)}"
        elif len(views) == 1:
            renderer = SculpturalPortraitRenderer(views[0])
            source_kind = "portrait_2.5d"
        else:
            raise FileNotFoundError(f"No images found in {source_path}")
    elif source_path.suffix.lower() in (".glb", ".gltf", ".obj", ".ply"):
        try:
            from render3d import ModernGlTurntableRenderer
            renderer = ModernGlTurntableRenderer(source_path, size=640)
            source_kind = "glb_3d_gl"
        except Exception:
            renderer = GlbTurntableRenderer(source_path)
            source_kind = "glb_3d_cpu"
    else:
        renderer = SculpturalPortraitRenderer(source_path)
        source_kind = "portrait_2.5d"

    # Sample hero angle for palette & auto magic-hue selection
    hero_rgb, hero_mag = renderer.render(22.5)
    resolved_preset = auto_pick_magic_preset(hero_rgb, hero_mag) if magic_preset == "auto" else magic_preset
    if resolved_preset not in MAGIC_PRESETS:
        resolved_preset = "umbral_violet"

    fg_pixels = hero_rgb[hero_rgb.max(axis=2) > 16]
    palette = build_palette_for_preset(resolved_preset, sample_rgb=fg_pixels)
    palette_w = palette.astype(np.float32) * SQRT_RGB_W[None, :]

    # Save crisp preview thumbnail
    preview_path = out_dir / "preview.png"
    Image.fromarray(hero_rgb).resize((384, 384), Image.Resampling.LANCZOS).save(preview_path)

    # Ensure ASCII templates are initialized before parallel pool
    get_ascii_templates()

    # OpenGL contexts (ModernGL) are thread-local: pre-render frames cleanly on main thread (~1s on GPU),
    # then fan out CPU DKB2/DKH2 encoding across all threads!
    pre_rendered: list[tuple[np.ndarray, np.ndarray]] | None = None
    if source_kind == "glb_3d_gl":
        if progress_cb:
            progress_cb(12, "rendering_3d_turntable")
        pre_rendered = [renderer.render(n * 360.0 / steps) for n in range(steps)]
        if hasattr(renderer, "close"):
            renderer.close()

    def bake_step(n: int):
        if pre_rendered is not None:
            rgb, magic = pre_rendered[n]
        else:
            angle = n * 360.0 / steps
            rgb, magic = renderer.render(angle)
        rgb_f, m = enhance_for_terminal(rgb, magic, resolved_preset)
        b_list = [encode_braille(rgb_f, m, w, palette_w, resolved_preset) for w in widths]
        h_list = [encode_hybrid_ascii(rgb_f, m, w, palette_w, resolved_preset) for w in widths]
        return b_list, h_list

    braille_streams = [[] for _ in widths]
    hybrid_streams = [[] for _ in widths]

    if progress_cb:
        progress_cb(12, "baking_frames")

    with ThreadPoolExecutor(max_workers=max(1, jobs)) as pool:
        for n, (b_res, h_res) in enumerate(pool.map(bake_step, range(steps))):
            for idx in range(len(widths)):
                braille_streams[idx].append(b_res[idx])
                hybrid_streams[idx].append(h_res[idx])
            if progress_cb and (n % 20 == 0 or n == steps - 1):
                pct = 12 + int(82 * (n + 1) / steps)
                progress_cb(pct, f"baking_{n + 1}_of_{steps}")

    files: dict[str, str] = {"preview": "preview.png"}
    for idx, w in enumerate(widths):
        bp = out_dir / f"braille_{w}.dkb"
        hp = out_dir / f"hybrid_{w}.dkh"
        write_atlas(bp, b"DKB2", w, palette, braille_streams[idx])
        write_atlas(hp, b"DKH2", w, palette, hybrid_streams[idx])
        files[f"braille_{w}"] = bp.name
        files[f"hybrid_{w}"] = hp.name

    elapsed = round(time.monotonic() - t0, 2)
    manifest = {
        "id": char_id,
        "name": name,
        "magic_preset": resolved_preset,
        "source_kind": source_kind,
        "widths": list(widths),
        "steps": steps,
        "elapsed_sec": elapsed,
        "files": files,
    }
    (out_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    if progress_cb:
        progress_cb(100, "ready")

    return BakeResult(
        char_id=char_id,
        name=name,
        magic_preset=resolved_preset,
        widths=list(widths),
        steps=steps,
        elapsed_sec=elapsed,
        files=files,
    )
