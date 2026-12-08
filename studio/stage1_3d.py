#!/usr/bin/env python3
"""Bastion Studio Stage-1 RTX 5090 Image-to-3D Generator.

Default engine: **Tencent Hunyuan3D-2** (380-res DiT sculptural mesh + FloaterRemover +
2048x2048 multi-view UV PBR texture painting via our zero-compile ModernGL rasterizer).
Produces crisp detached cloaks, smooth cloth folds, razor-sharp weapons, and consistent 360° textures.
"""
from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

import torch
import trimesh
from PIL import Image

STUDIO_DIR = Path(__file__).resolve().parent
HY3D_DIR = STUDIO_DIR / "third_party" / "Hunyuan3D-2"


def _ensure_rgba(image_path: Path) -> Image.Image:
    im = Image.open(image_path).convert("RGBA")
    import numpy as np
    alpha = np.asarray(im)[:, :, 3]
    if (alpha < 20).mean() < 0.04:
        import rembg
        im = rembg.remove(im).convert("RGBA")
    return im


def generate_hunyuan3d_glb(
    image_path: Path,
    out_glb: Path,
    steps: int = 40,
    octree_resolution: int = 380,
    max_faces: int = 45000,
) -> Path:
    # Ensure studio/ is FIRST on sys.path so our ModernGL custom_rasterizer shim is imported
    if str(STUDIO_DIR) not in sys.path:
        sys.path.insert(0, str(STUDIO_DIR))
    if str(HY3D_DIR) not in sys.path:
        sys.path.insert(1, str(HY3D_DIR))

    from hy3dgen.shapegen import (
        DegenerateFaceRemover,
        FaceReducer,
        FloaterRemover,
        Hunyuan3DDiTFlowMatchingPipeline,
    )
    from hy3dgen.texgen import Hunyuan3DPaintPipeline

    t0 = time.monotonic()
    im = _ensure_rgba(image_path)

    shape_pipe = Hunyuan3DDiTFlowMatchingPipeline.from_pretrained(
        "tencent/Hunyuan3D-2",
        subfolder="hunyuan3d-dit-v2-0",
        variant="fp16",
    )
    mesh = shape_pipe(
        image=im,
        num_inference_steps=steps,
        octree_resolution=octree_resolution,
        num_chunks=20000,
        generator=torch.manual_seed(42),
        output_type="trimesh",
    )[0]
    del shape_pipe
    torch.cuda.empty_cache()

    # Clean floating scraps & optimize topology for razor-sharp 2048px xatlas UV unwrap
    mesh = FloaterRemover()(mesh)
    mesh = DegenerateFaceRemover()(mesh)
    mesh = FaceReducer()(mesh, max_facenum=max_faces)

    # Second-pass floater prune after decimation (removes disconnected tattered cloth slivers)
    parts = sorted(mesh.split(only_watertight=False), key=lambda p: len(p.faces), reverse=True)
    if len(parts) > 1:
        min_faces = max(1000, int(len(mesh.faces) * 0.025))
        kept = [p for i, p in enumerate(parts) if i == 0 or len(p.faces) >= min_faces]
        mesh = trimesh.util.concatenate(kept) if len(kept) > 1 else kept[0]

    paint_pipe = Hunyuan3DPaintPipeline.from_pretrained(
        "tencent/Hunyuan3D-2",
        subfolder="hunyuan3d-paint-v2-0-turbo",
    )
    textured: trimesh.Trimesh = paint_pipe(mesh, image=im)
    del paint_pipe
    torch.cuda.empty_cache()

    out_glb.parent.mkdir(parents=True, exist_ok=True)
    textured.export(str(out_glb))
    print(
        f"Hunyuan3D-2 -> {out_glb.name} ({len(textured.vertices)} verts, {len(textured.faces)} faces) "
        f"in {time.monotonic() - t0:.1f}s",
        flush=True,
    )
    return out_glb


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--steps", type=int, default=40)
    parser.add_argument("--resolution", type=int, default=380)
    parser.add_argument("--max-faces", type=int, default=45000)
    args = parser.parse_args()

    generate_hunyuan3d_glb(
        args.image,
        args.out,
        steps=args.steps,
        octree_resolution=args.resolution,
        max_faces=args.max_faces,
    )


if __name__ == "__main__":
    main()
