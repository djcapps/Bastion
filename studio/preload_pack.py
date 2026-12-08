#!/usr/bin/env python3
"""Batch preloader for Bastion's curated medieval character roster.

Drop images (.png/.jpg), 8-view turnaround folders, or .glb 3D meshes into:
  C:\Users\djcap\Projects\Bastion\characters\inbox\
and run this script to bake them into exact DKB2 Braille + DKH2 Hybrid atlases
and automatically register them in android/app/src/main/assets/atlases/roster.json!
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "studio"))
from baker import bake_character  # noqa: E402


def slugify(name: str) -> str:
    s = re.sub(r"[^a-z0-9]+", "_", name.lower()).strip("_")
    return s or "character"


def pretty_name(stem: str) -> str:
    return " ".join(w.capitalize() for w in re.split(r"[_\-\s]+", stem) if w)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inbox", type=Path, default=ROOT / "characters" / "inbox")
    parser.add_argument("--out", type=Path, default=ROOT / "characters" / "baked")
    parser.add_argument("--sync-android", action="store_true", help="Copy baked atlases into android assets/")
    parser.add_argument("--widths", type=int, nargs="+", default=[96, 144])
    parser.add_argument("--steps", type=int, default=240)
    parser.add_argument("--jobs", type=int, default=10)
    parser.add_argument("--magic", type=str, default="auto")
    args = parser.parse_args()

    args.inbox.mkdir(parents=True, exist_ok=True)
    args.out.mkdir(parents=True, exist_ok=True)

    # Always include Dark Crusader as index 0 in the roster
    roster = [
        {
            "id": "dark_crusader",
            "name": "Dark Crusader",
            "magic_preset": "umbral_violet",
            "braille_asset": "atlases/braille_144.dkb",
            "hybrid_asset": "atlases/hybrid_144.dkh",
            "bundled": True,
        }
    ]

    items = sorted(
        [
            p
            for p in args.inbox.iterdir()
            if p.is_dir() or p.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp", ".glb", ".obj")
        ]
    )
    if not items:
        print(f"No character files found in {args.inbox}")
        print("Drop PNG/JPG portraits, .glb 3D models, or 8-view folders into characters/inbox/ and re-run.")
        return

    android_atlases = ROOT / "android" / "app" / "src" / "main" / "assets" / "atlases"
    meshes_dir = ROOT / "characters" / "meshes"
    meshes_dir.mkdir(parents=True, exist_ok=True)
    for item in items:
        base_label = item.stem.split(",")[0].strip()
        cid = slugify(base_label)
        cname = pretty_name(base_label)
        dest = args.out / cid
        source_for_bake = item

        # Automatically lift single 2D portraits to AAA 3D .glb on RTX 5090 via Hunyuan3D-2!
        if item.is_file() and item.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp"):
            glb_path = meshes_dir / f"{cid}.glb"
            if not glb_path.is_file():
                from stage1_3d import generate_hunyuan3d_glb
                print(f"\n=== Stage-1 RTX 5090 Hunyuan3D-2 Mesh+Texture: {cname} ({item.name}) ===", flush=True)
                generate_hunyuan3d_glb(item, glb_path)
            source_for_bake = glb_path

        print(f"\n=== Baking {cname} ({source_for_bake.name}) -> {cid} ===", flush=True)
        res = bake_character(
            char_id=cid,
            name=cname,
            source_path=source_for_bake,
            out_dir=dest,
            magic_preset=args.magic,
            widths=tuple(args.widths),
            steps=args.steps,
            jobs=args.jobs,
        )
        print(f"  Baked {cid} [{res.magic_preset}] in {res.elapsed_sec}s", flush=True)

        w_hi = max(args.widths)
        if args.sync_android:
            c_dir = android_atlases / cid
            c_dir.mkdir(parents=True, exist_ok=True)
            shutil.copy2(dest / f"braille_{w_hi}.dkb", c_dir / f"braille_{w_hi}.dkb")
            shutil.copy2(dest / f"hybrid_{w_hi}.dkh", c_dir / f"hybrid_{w_hi}.dkh")

        roster.append(
            {
                "id": cid,
                "name": cname,
                "magic_preset": res.magic_preset,
                "braille_asset": f"atlases/{cid}/braille_{w_hi}.dkb",
                "hybrid_asset": f"atlases/{cid}/hybrid_{w_hi}.dkh",
                "bundled": True,
            }
        )

    if args.sync_android:
        android_atlases.mkdir(parents=True, exist_ok=True)
        (android_atlases / "roster.json").write_text(json.dumps(roster, indent=2), encoding="utf-8")
        print(f"\nSynced {len(roster)} characters to {android_atlases / 'roster.json'}")


if __name__ == "__main__":
    main()
