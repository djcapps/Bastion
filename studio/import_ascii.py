#!/usr/bin/env python3
"""Drop-in importer for hand-crafted or Codex-generated ASCII / ANSI / Braille character art.

Supports:
  1. Single-frame plain ASCII or ANSI-colored text file (.txt / .ans)
  2. Multi-frame animation folder (sorted *.txt / *.ans frames — looped smoothly as a 360°/idle cycle)
  3. JSON frame pack ({"frames": ["...", "..."], "palette": ...})

Outputs exact Bastion `DKH2` (Hybrid Shaded ASCII) + `DKB2` (Braille) atlases and optionally
registers the character directly into `android/app/src/main/assets/atlases/roster.json`.

Usage:
  python studio/import_ascii.py --id solar_paladin --name "Solar Paladin" \
      --input characters/codex/solar_paladin/ --magic solar_gold --sync-android
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
import zlib
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "studio"))
from baker import (  # noqa: E402
    MAGIC_PRESETS,
    ROWS_PER_COL,
    SQRT_RGB_W,
    build_palette_for_preset,
    quantize_rgb,
    write_atlas,
)

ANSI_RE = re.compile(r"\x1b\[([0-9;]*)m")


def _parse_ansi_grid(text: str, cols: int, rows: int, default_fg=(226, 228, 234)) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Parse plain or ANSI truecolor/256-color ASCII art into (glyphs, fg_rgb, bg_rgb, is_braille)."""
    raw_lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    # Strip trailing empty lines
    while raw_lines and not raw_lines[-1].strip():
        raw_lines.pop()

    parsed_rows: list[list[tuple[int, tuple[int, int, int], tuple[int, int, int]]]] = []
    max_w = 0
    for line in raw_lines:
        cur_fg = default_fg
        cur_bg = (0, 0, 0)
        row_cells: list[tuple[int, tuple[int, int, int], tuple[int, int, int]]] = []
        pos = 0
        for m in ANSI_RE.finditer(line):
            seg = line[pos : m.start()]
            for ch in seg:
                row_cells.append((ord(ch), cur_fg, cur_bg))
            pos = m.end()
            codes = [int(c) for c in m.group(1).split(";") if c.isdigit()]
            if not codes:
                codes = [0]
            i = 0
            while i < len(codes):
                c = codes[i]
                if c == 0:
                    cur_fg, cur_bg = default_fg, (0, 0, 0)
                elif c == 38 and i + 4 < len(codes) and codes[i + 1] == 2:
                    cur_fg = (codes[i + 2], codes[i + 3], codes[i + 4])
                    i += 4
                elif c == 48 and i + 4 < len(codes) and codes[i + 1] == 2:
                    cur_bg = (codes[i + 2], codes[i + 3], codes[i + 4])
                    i += 4
                elif 30 <= c <= 37:
                    ansi8 = [(30,30,34),(224,96,104),(103,197,135),(242,196,94),(124,158,238),(176,136,248),(96,214,238),(236,238,244)]
                    cur_fg = ansi8[c - 30]
                elif 90 <= c <= 97:
                    ansi8 = [(120,124,132),(255,124,132),(134,228,164),(255,224,128),(156,188,255),(208,176,255),(136,238,255),(255,255,255)]
                    cur_fg = ansi8[c - 90]
                i += 1
        for ch in line[pos:]:
            row_cells.append((ord(ch), cur_fg, cur_bg))
        max_w = max(max_w, len(row_cells))
        parsed_rows.append(row_cells)

    src_h = max(1, len(parsed_rows))
    src_w = max(1, max_w)

    glyphs = np.full((rows, cols), 32, dtype=np.uint8)
    braille = np.zeros((rows, cols), dtype=np.uint8)
    fg_rgb = np.zeros((rows, cols, 3), dtype=np.uint8)
    bg_rgb = np.zeros((rows, cols, 3), dtype=np.uint8)

    # Center source art inside target grid (clamping cleanly if larger)
    off_y = max(0, (rows - src_h) // 2)
    off_x = max(0, (cols - src_w) // 2)

    for sy, rcells in enumerate(parsed_rows):
        ty = off_y + sy
        if ty >= rows:
            break
        for sx, (cp, fg, bg) in enumerate(rcells):
            tx = off_x + sx
            if tx >= cols:
                break
            if 0x2800 <= cp <= 0x28FF:
                bits = cp - 0x2800
                braille[ty, tx] = bits
                glyphs[ty, tx] = ord("#") if bits else 32
                if bits:
                    fg_rgb[ty, tx] = fg
            elif 33 <= cp <= 126:
                glyphs[ty, tx] = cp
                braille[ty, tx] = 0xFF
                fg_rgb[ty, tx] = fg
            if bg != (0, 0, 0):
                bg_rgb[ty, tx] = bg

    return glyphs, braille, fg_rgb, bg_rgb


def load_ascii_frames(input_path: Path) -> list[str]:
    if input_path.is_dir():
        files = sorted(p for p in input_path.iterdir() if p.suffix.lower() in (".txt", ".ans", ".asc"))
        if not files:
            raise FileNotFoundError(f"No .txt/.ans/.asc frame files in {input_path}")
        return [f.read_text(encoding="utf-8", errors="replace") for f in files]
    if input_path.suffix.lower() == ".json":
        obj = json.loads(input_path.read_text(encoding="utf-8"))
        frames = obj.get("frames") if isinstance(obj, dict) else obj
        if not isinstance(frames, list) or not frames:
            raise ValueError("JSON must contain a non-empty 'frames' list of strings")
        return [str(f) for f in frames]
    return [input_path.read_text(encoding="utf-8", errors="replace")]


def import_ascii_character(
    char_id: str,
    name: str,
    input_path: Path,
    out_dir: Path,
    magic_preset: str = "umbral_violet",
    width: int = 144,
    sync_android: bool = False,
) -> None:
    frames_txt = load_ascii_frames(input_path)
    rows = round(width * ROWS_PER_COL)
    if magic_preset not in MAGIC_PRESETS:
        magic_preset = "umbral_violet"

    parsed = [_parse_ansi_grid(txt, width, rows) for txt in frames_txt]
    sample_pixels = np.vstack([fg[fg.max(axis=2) > 20] for _, _, fg, _ in parsed if np.any(fg.max(axis=2) > 20)])
    palette = build_palette_for_preset(magic_preset, sample_rgb=sample_pixels if len(sample_pixels) else None)
    palette_w = palette.astype(np.float32) * SQRT_RGB_W[None, :]

    dkb_frames: list[bytes] = []
    dkh_frames: list[bytes] = []
    for glyphs, braille, fg_rgb, bg_rgb in parsed:
        non_empty = glyphs > 32
        fg_idx = quantize_rgb(fg_rgb.reshape(-1, 3), non_empty.reshape(-1), palette_w).reshape(rows, width)
        bg_mask = bg_rgb.max(axis=2) > 0
        bg_idx = quantize_rgb(bg_rgb.reshape(-1, 3), bg_mask.reshape(-1), palette_w).reshape(rows, width)

        # Luminous highlight cells automatically receive gentle live magic pulse channel!
        luma = fg_rgb.max(axis=2).astype(np.float32)
        mag = np.where(non_empty & (luma > 215.0), np.clip(((luma - 215.0) / 40.0) * 12.0, 0, 15), 0).astype(np.uint8)

        dkb_frames.append(zlib.compress(braille.tobytes() + fg_idx.tobytes() + mag.tobytes(), level=6))
        dkh_frames.append(zlib.compress(glyphs.tobytes() + fg_idx.tobytes() + bg_idx.tobytes() + mag.tobytes(), level=6))

    out_dir.mkdir(parents=True, exist_ok=True)
    bp = out_dir / f"braille_{width}.dkb"
    hp = out_dir / f"hybrid_{width}.dkh"
    write_atlas(bp, b"DKB2", width, palette, dkb_frames)
    write_atlas(hp, b"DKH2", width, palette, dkh_frames)

    manifest = {
        "id": char_id,
        "name": name,
        "magic_preset": magic_preset,
        "source_kind": "ascii_import",
        "widths": [width],
        "steps": len(frames_txt),
        "files": {f"braille_{width}": bp.name, f"hybrid_{width}": hp.name},
    }
    (out_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"Imported {name} ({len(frames_txt)} frame(s), {width}x{rows}) -> {out_dir}")

    if sync_android:
        android_atlases = ROOT / "android" / "app" / "src" / "main" / "assets" / "atlases"
        dst = android_atlases / char_id
        dst.mkdir(parents=True, exist_ok=True)
        shutil.copy2(bp, dst / bp.name)
        shutil.copy2(hp, dst / hp.name)

        roster_path = android_atlases / "roster.json"
        roster = json.loads(roster_path.read_text(encoding="utf-8")) if roster_path.is_file() else []
        roster = [r for r in roster if r.get("id") != char_id]
        roster.append(
            {
                "id": char_id,
                "name": name,
                "magic_preset": magic_preset,
                "braille_asset": f"atlases/{char_id}/{bp.name}",
                "hybrid_asset": f"atlases/{char_id}/{hp.name}",
                "bundled": True,
            }
        )
        roster_path.write_text(json.dumps(roster, indent=2) + "\n", encoding="utf-8")
        print(f"Synced to Android assets + roster.json ({len(roster)} characters total)")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--id", required=True, help="Slug ID, e.g. eclipse_templar")
    p.add_argument("--name", required=True, help="Display name, e.g. 'Eclipse Templar'")
    p.add_argument("--input", type=Path, required=True, help="ASCII/ANSI file, JSON pack, or frame directory")
    p.add_argument("--magic", default="umbral_violet", choices=sorted(MAGIC_PRESETS.keys()))
    p.add_argument("--width", type=int, default=144)
    p.add_argument("--out", type=Path, default=None)
    p.add_argument("--sync-android", action="store_true")
    args = p.parse_args()

    out_dir = args.out or (ROOT / "characters" / "baked" / args.id)
    import_ascii_character(
        char_id=args.id,
        name=args.name,
        input_path=args.input,
        out_dir=out_dir,
        magic_preset=args.magic,
        width=args.width,
        sync_android=args.sync_android,
    )


if __name__ == "__main__":
    main()
