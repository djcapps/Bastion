"""Bake text treatments from the polygon paths in the Bastion brand masters."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from PIL import Image, ImageChops, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
LOGOS = ROOT / "Brand/Bastion Brand Kit/Bastion Brand Kit/assets/Logos"
DEST = ROOT / "android/app/src/main/assets/marks"
DOTS = ((1, 8), (2, 16), (4, 32), (64, 128))


def coverage(source, cols, rows):
    svg = ET.parse(source).getroot()
    _, _, width, height = map(float, svg.attrib["viewBox"].split())
    size = (cols * 16, rows * 32)
    image = Image.new("L", size)
    for path in svg.findall("{*}path"):
        mask = Image.new("1", size)
        for polygon in re.findall(r"M(.*?)Z", path.attrib["d"]):
            points = [(float(x) / width * size[0], float(y) / height * size[1])
                      for x, y in re.findall(r"([\d.-]+),([\d.-]+)", polygon)]
            ring = Image.new("1", size)
            ImageDraw.Draw(ring).polygon(points, fill=1)
            mask = ImageChops.logical_xor(mask, ring)
        ink = 255 if path.attrib["fill"] == "#F2F1F8" else 128
        image.paste(ink, mask=mask)
    return image


def bake(name, cols, rows):
    mask = coverage(LOGOS / f"bastion-{name}.svg", cols, rows)
    cells = mask.resize((cols, rows), Image.Resampling.BOX)
    samples = mask.resize((cols * 2, rows * 4), Image.Resampling.BOX)
    hybrid, braille = [], []
    shades = " .:-=+*#%@▓"
    for row in range(rows):
        hybrid.append("".join(shades[round(cells.getpixel((col, row)) / 255 * (len(shades) - 1))]
                              for col in range(cols)))
        line = []
        for col in range(cols):
            bits = sum(DOTS[y][x] for y in range(4) for x in range(2)
                       if samples.getpixel((col * 2 + x, row * 4 + y)) >= 155)
            line.append(chr(0x2800 + bits) if bits else " ")
        braille.append("".join(line))
    DEST.mkdir(parents=True, exist_ok=True)
    for style, lines in (("hybrid", hybrid), ("braille", braille)):
        (DEST / f"{name}_{style}.txt").write_text(
            "\n".join(line.rstrip() for line in lines) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    bake("mark", 24, 12)
    bake("wordmark", 100, 8)
