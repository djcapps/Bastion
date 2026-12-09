"""Fit a printable Cascadia Mono glyph grid to each frozen OS mark."""

import argparse
import io
import itertools
import json
import os
from pathlib import Path

# These tiny per-cell products are faster and deterministic on a single BLAS worker.
os.environ["OPENBLAS_NUM_THREADS"] = "1"
import numpy as np
import resvg_py
from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageOps


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
FONT = ROOT / "android/app/src/main/assets/fonts/CascadiaMono.ttf"
OUTPUT = ROOT / "android/app/src/main/assets/os-logos"
SIZES = {"compact": (32, 16), "detail": (56, 28)}
# Signed filter radii in the 640-pixel reference. These optical adjustments were
# selected against side-by-side phone-size proofs. Thin strokes need more ink and
# symbols defined by fine internal gaps need a little more negative space.
COMPACT_STROKE = {
    "kali": 5, "centos": 2, "neon": 2, "linux": 2, "raspbian": 2,
    "debian": 2, "endeavouros": -4, "gentoo": -2, "tails": -2,
}
# The alphabet includes straight edges, diagonals, curves, dots and dense stems.
# Its first glyph is the blank cell used for the background and interior cutouts.
ALPHABET = " .,:;'`_-~=^\"|/\\()[]{}<>+*!?iltfrvxczoOCLJTYVIuUXZaehkdqpwmsbnKHSDPFGRA0QB86952#&MW%@"
CELL_W, CELL_H = 12, 24
LANCZOS = Image.Resampling.LANCZOS


def raster_reference(path):
    png = resvg_py.svg_to_bytes(svg_path=str(path), width=640, height=640, skip_system_fonts=True)
    alpha = Image.open(io.BytesIO(png)).convert("RGBA").getchannel("A")
    return alpha.crop(alpha.getbbox())


def compensate_strokes(mask, radius):
    if not radius:
        return mask
    padded = ImageOps.expand(mask, abs(radius) + 1, 0)
    kernel = abs(radius) * 2 + 1
    operation = ImageFilter.MaxFilter if radius > 0 else ImageFilter.MinFilter
    result = padded.filter(operation(kernel))
    return result.crop(result.getbbox())


def glyph_atlas():
    # Match the Android drawText settings, including its independent horizontal scaling.
    height = CELL_H * 4
    font = ImageFont.truetype(str(FONT), round(height * 1.08))
    images = []
    for char in ALPHABET:
        tile = Image.new("L", (round(font.getlength("M")), height))
        ImageDraw.Draw(tile).text((0, round(height * 0.82)), char, 255, font=font, anchor="ls")
        images.append(np.asarray(tile.resize((CELL_W, CELL_H), LANCZOS), dtype=np.float32) / 255)
    return np.stack(images)


def features(tiles):
    """Coarse ink distribution, quadrants, and total density in the same error metric."""
    def pool(rows, cols):
        blocks = tiles.reshape(-1, rows, CELL_H // rows, cols, CELL_W // cols)
        return blocks.mean(axis=(2, 4)).reshape(-1, rows * cols)
    return np.concatenate((pool(6, 4) / np.sqrt(24), pool(2, 2) * 0.55,
                           pool(1, 1) * 1.4), axis=1).astype(np.float32)


def tiles_from_image(image, rows, cols):
    pixels = np.asarray(image, dtype=np.float32) / 255
    return pixels.reshape(rows, CELL_H, cols, CELL_W).transpose(0, 2, 1, 3).reshape(-1, CELL_H, CELL_W)


def rendered_tiles(indices, atlas):
    rows, cols = indices.shape
    pixels = atlas[indices].transpose(0, 2, 1, 3).reshape(rows * CELL_H, cols * CELL_W)
    return Image.fromarray(np.uint8(pixels * 255))


def scaled_reference(reference, grid, phase):
    cols, rows = grid
    size = (cols * CELL_W, rows * CELL_H)
    # Leave half a cell at the sides so an edge can move between glyphs without clipping.
    fitted = ImageOps.contain(reference, (size[0] - CELL_W, size[1] - CELL_W), LANCZOS)
    x = round((size[0] - fitted.width) / 2 + phase[0] * CELL_W)
    y = round((size[1] - fitted.height) / 2 + phase[1] * CELL_H)
    mask = Image.new("L", size)
    mask.paste(fitted, (x, y))
    return mask


def perceptual_thumbnail(image):
    # Fine antialiasing and ink weight at deck size matter more than pixel-perfect glyph edges.
    thumb = image.resize((96, 96), LANCZOS).filter(ImageFilter.GaussianBlur(1.05))
    return np.asarray(thumb, dtype=np.float32) / 255


def fit(reference, limits, atlas, atlas_features):
    glyph_cost = (atlas_features ** 2).sum(axis=1)
    glyph_names = np.array(list(ALPHABET))
    best_error, best_lines = float("inf"), None
    # Optimize grid resolution and sub-cell phase. A narrow stroke sitting on a cell boundary
    # can disappear at one phase and form a continuous diagonal at the next.
    for inset in (0, 2, 4):
        cols, rows = limits[0] - inset, limits[1] - inset // 2
        for phase in itertools.product((-.23, 0., .23), repeat=2):
            mask = scaled_reference(reference, (cols, rows), phase)
            target = tiles_from_image(mask, rows, cols)
            target_features = features(target)
            similarities = target_features @ atlas_features.T
            ref_thumb = perceptual_thumbnail(mask)
            for ink in (.36, .45):
                # Minimize squared distance to measured glyph features. The squared target
                # length is constant for all glyphs and can be dropped from the comparison.
                indices = (glyph_cost - 2 * ink * similarities).argmin(axis=1).reshape(rows, cols)
                drawn = perceptual_thumbnail(rendered_tiles(indices, atlas))
                error = np.mean((drawn - .37 * ref_thumb) ** 2)
                if error < best_error:
                    best_error = error
                    best_lines = ["".join(row).rstrip() for row in glyph_names[indices]]
    while best_lines and not best_lines[0]:
        best_lines.pop(0)
    while best_lines and not best_lines[-1]:
        best_lines.pop()
    if not best_lines:
        raise ValueError("Reference produced an empty mark")
    indent = min(len(line) - len(line.lstrip()) for line in best_lines if line)
    return "\n".join(line[indent:] for line in best_lines) + "\n"


def preview(entries, atlas, output):
    lookup = {char: index for index, char in enumerate(ALPHABET)}
    tile_w, tile_h, columns = 248, 126, 4
    sheet = Image.new("RGB", (tile_w * columns, tile_h * ((len(entries) + columns - 1) // columns)), "#0b0e12")
    pen = ImageDraw.Draw(sheet)
    font = ImageFont.truetype(str(FONT), 14)
    for index, entry in enumerate(entries):
        slug = entry["slug"]
        x, y = index % columns * tile_w, index // columns * tile_h
        ref = raster_reference(HERE / "sources" / (slug + ".svg"))
        lines = (OUTPUT / f"{slug}-compact.txt").read_text(encoding="ascii").splitlines()
        cols = max(map(len, lines))
        ids = np.array([[lookup[c] for c in line.ljust(cols)] for line in lines])
        ascii_mask = rendered_tiles(ids, atlas)
        for mask, left, color in ((ref, x, "#54616d"), (ascii_mask, x + 114, "#f2f4f8")):
            img = ImageOps.contain(mask, (100, 82), LANCZOS)
            xy = (left + (108 - img.width) // 2, y + 6 + (82 - img.height) // 2)
            sheet.paste(color, (*xy, xy[0] + img.width, xy[1] + img.height), img)
        pen.text((x + 8, y + 94), slug, fill="#e0e6ef", font=font)
    sheet.save(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("slugs", nargs="*", help="Generate only the selected assets")
    parser.add_argument("--preview", type=Path, help="Save reference and deck-size comparisons")
    args = parser.parse_args()
    entries = json.loads((HERE / "sources.json").read_text(encoding="utf8"))
    if args.slugs:
        selected = set(args.slugs)
        missing = selected.difference(e["slug"] for e in entries)
        if missing:
            parser.error(f"Unknown marks: {', '.join(sorted(missing))}")
        entries = [e for e in entries if e["slug"] in selected]
    atlas = glyph_atlas()
    atlas_features = features(atlas)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for entry in entries:
        slug = entry["slug"]
        mask = raster_reference(HERE / "sources" / (slug + ".svg"))
        for size, limits in SIZES.items():
            reference = compensate_strokes(mask, COMPACT_STROKE.get(slug, 0)) if size == "compact" else mask
            art = fit(reference, limits, atlas, atlas_features)
            (OUTPUT / f"{slug}-{size}.txt").write_text(art, encoding="ascii", newline="\n")
        print(slug, flush=True)
    if args.preview:
        preview(entries, atlas, args.preview)


if __name__ == "__main__":
    main()
