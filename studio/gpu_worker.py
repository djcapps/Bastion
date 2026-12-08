#!/usr/bin/env python3
"""Bastion Studio Stage-1 GPU Worker (runs on DJ-WKS2 RTX 5090 + RTX 4090 when awake).

Heartbeats to the Mini-Rack Bastion Studio VM every 15s and executes pluggable Stage-1
image/prompt -> 3D .glb turnaround generation using your local GPU (Hunyuan3D-2 / TripoSR /
TRELLIS / ComfyUI via BASTION_STAGE1_CMD) or falls back gracefully.
"""
from __future__ import annotations

import asyncio
import os
import shlex
import socket
import subprocess
import tempfile
from pathlib import Path

import httpx
from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from fastapi.responses import Response

STUDIO_URL = os.environ.get("BASTION_STUDIO_URL", "http://100.80.9.20:9843").rstrip("/")
WORKER_PORT = int(os.environ.get("BASTION_WORKER_PORT", "9844"))
ADVERTISE_HOST = os.environ.get("BASTION_WORKER_HOST", "100.99.120.97")
STAGE1_CMD = os.environ.get("BASTION_STAGE1_CMD", "").strip()
# Example BASTION_STAGE1_CMD for local Hunyuan3D-2 / TripoSR / TRELLIS script:
#   python C:\AI\hunyuan3d_cli.py --image "{image}" --prompt "{prompt}" --out "{out_glb}"

app = FastAPI(title="Bastion Studio GPU Worker", version="0.1.0")


def query_nvidia_gpus() -> tuple[list[str], int]:
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "--query-gpu=name,memory.free",
                "--format=csv,noheader,nounits",
            ],
            text=True,
            timeout=3,
        )
        names = []
        max_free = 0
        for line in out.strip().splitlines():
            parts = [p.strip() for p in line.split(",")]
            if len(parts) >= 2:
                names.append(parts[0].replace("NVIDIA GeForce ", ""))
                max_free = max(max_free, int(float(parts[1])))
        return names, max_free
    except Exception:
        return [], 0


@app.on_event("startup")
async def start_heartbeat() -> None:
    async def loop() -> None:
        host = socket.gethostname()
        wid = f"{host.lower()}-{WORKER_PORT}"
        async with httpx.AsyncClient(timeout=4.0) as client:
            while True:
                gpus, free_mb = query_nvidia_gpus()
                payload = {
                    "worker_id": wid,
                    "host_name": host,
                    "endpoint_url": f"http://{ADVERTISE_HOST}:{WORKER_PORT}",
                    "gpus": gpus,
                    "vram_free_mb": free_mb,
                    "capabilities": ["image_to_3d", "prompt_to_3d"] if STAGE1_CMD else ["passthrough"],
                }
                try:
                    await client.post(f"{STUDIO_URL}/v1/worker/heartbeat", json=payload)
                except Exception:
                    pass
                await asyncio.sleep(15)

    asyncio.create_task(loop())


@app.get("/health")
async def worker_health() -> dict:
    gpus, free_mb = query_nvidia_gpus()
    return {
        "status": "ok",
        "host": socket.gethostname(),
        "gpus": gpus,
        "vram_free_mb": free_mb,
        "stage1_configured": bool(STAGE1_CMD),
    }


@app.post("/stage1")
async def run_stage1(
    prompt: str = Form(""),
    image: UploadFile | None = File(None),
) -> Response:
    if not STAGE1_CMD:
        # Cleanly signal mini-rack VM to fall back to CPU sculptural baker or external API
        raise HTTPException(status_code=503, detail="No local BASTION_STAGE1_CMD configured on GPU worker")

    with tempfile.TemporaryDirectory(prefix="bastion_gpu_") as td:
        tdir = Path(td)
        img_path = ""
        if image is not None and image.filename:
            ext = Path(image.filename).suffix.lower() or ".png"
            p = tdir / f"input{ext}"
            p.write_bytes(await image.read())
            img_path = str(p)

        out_glb = tdir / "model.glb"
        cmd_str = STAGE1_CMD.format(image=img_path, prompt=prompt, out_glb=str(out_glb))
        proc = subprocess.run(shlex.split(cmd_str, posix=os.name != "nt"), capture_output=True, text=True, timeout=160)
        if proc.returncode != 0 or not out_glb.is_file():
            raise HTTPException(status_code=500, detail=f"Stage-1 failed: {proc.stderr[-300:]}")
        return Response(content=out_glb.read_bytes(), media_type="model/gltf-binary")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="0.0.0.0", port=WORKER_PORT)
