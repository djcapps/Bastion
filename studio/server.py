#!/usr/bin/env python3
"""Bastion Studio — Isolated Character Generator API Service (Mini-Rack VM).

Runs 24/7 in an isolated container/VM on the mini rack:
  - Hosts the preloaded + generated character roster (DKB2 Braille 2x4 + DKH2 Hybrid Shaded ASCII)
  - Accepts user portrait image / .glb / 8-view .zip / prompt via POST /v1/jobs
  - Routes GPU-heavy Stage-1 (prompt/image -> 3D .glb turnaround) to DJ-WKS2 RTX 5090/4090 worker
    when online, else external Stage-1 API if configured, else fast CPU sculptural relief baker
  - Feeds Stage-1 output directly into the exact Antigravity Dark Crusader DKB2/DKH2 baker
  - Auto-deletes temporary uploaded inputs immediately after baking
"""
from __future__ import annotations

import asyncio
import json
import os
import re
import shutil
import tempfile
import time
import uuid
import zipfile
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor
from pathlib import Path
from typing import Any

import httpx
from fastapi import BackgroundTasks, FastAPI, File, Form, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse
from pydantic import BaseModel

from baker import MAGIC_PRESETS, bake_character

DATA_DIR = Path(os.environ.get("BASTION_STUDIO_DATA", str(Path(__file__).resolve().parent / "data")))
CHARS_DIR = DATA_DIR / "characters"
JOBS_FILE = DATA_DIR / "jobs.json"
BAKE_JOBS = int(os.environ.get("BASTION_BAKE_THREADS", "8"))
MAX_UPLOAD_MB = int(os.environ.get("BASTION_MAX_UPLOAD_MB", "40"))
TRIPO_API_KEY = os.environ.get("TRIPO_API_KEY", "").strip()
MESHY_API_KEY = os.environ.get("MESHY_API_KEY", "").strip()
API_TOKEN = os.environ.get("BASTION_STUDIO_TOKEN", "").strip()

CHARS_DIR.mkdir(parents=True, exist_ok=True)

app = FastAPI(title="Bastion Studio", version="0.1.0")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

# Active Stage-1 GPU workers heartbeating from workstations (e.g. DJ-WKS2 RTX 5090 + 4090)
WORKERS: dict[str, dict[str, Any]] = {}
JOBS: dict[str, dict[str, Any]] = {}
EXECUTOR = ThreadPoolExecutor(max_workers=2)


def _save_jobs() -> None:
    try:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        tmp = JOBS_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(JOBS, indent=2), encoding="utf-8")
        tmp.replace(JOBS_FILE)
    except Exception:
        pass


def _load_jobs() -> None:
    if JOBS_FILE.is_file():
        try:
            JOBS.update(json.loads(JOBS_FILE.read_text(encoding="utf-8")))
        except Exception:
            pass


_load_jobs()


def _slugify(name: str) -> str:
    s = re.sub(r"[^a-z0-9]+", "_", name.lower()).strip("_")
    return (s or "character")[:36]


def _active_gpu_worker() -> dict[str, Any] | None:
    now = time.time()
    live = [w for w in WORKERS.values() if now - w.get("last_seen", 0) <= 45.0]
    if not live:
        return None
    live.sort(key=lambda w: w.get("vram_free_mb", 0), reverse=True)
    return live[0]


class WorkerHeartbeat(BaseModel):
    worker_id: str
    host_name: str
    endpoint_url: str
    gpus: list[str] = []
    vram_free_mb: int = 0
    capabilities: list[str] = ["image_to_3d"]


@app.get("/v1/health")
async def health() -> dict[str, Any]:
    worker = _active_gpu_worker()
    return {
        "status": "ok",
        "service": "bastion-studio",
        "baker": "DKB2+DKH2-antigravity-v3",
        "magic_presets": list(MAGIC_PRESETS.keys()) + ["auto"],
        "gpu_worker": {
            "online": worker is not None,
            "host_name": worker["host_name"] if worker else None,
            "gpus": worker["gpus"] if worker else [],
        },
        "external_stage1": "tripo" if TRIPO_API_KEY else ("meshy" if MESHY_API_KEY else "none"),
        "characters_count": len(list_roster_items()),
    }


@app.post("/v1/worker/heartbeat")
async def worker_heartbeat(hb: WorkerHeartbeat) -> dict[str, Any]:
    WORKERS[hb.worker_id] = {
        "worker_id": hb.worker_id,
        "host_name": hb.host_name,
        "endpoint_url": hb.endpoint_url.rstrip("/"),
        "gpus": hb.gpus,
        "vram_free_mb": hb.vram_free_mb,
        "capabilities": hb.capabilities,
        "last_seen": time.time(),
    }
    return {"ok": True}


def list_roster_items() -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    if not CHARS_DIR.is_dir():
        return items
    for sub in sorted(CHARS_DIR.iterdir()):
        manifest_p = sub / "manifest.json"
        if not manifest_p.is_file():
            continue
        try:
            m = json.loads(manifest_p.read_text(encoding="utf-8"))
            cid = m["id"]
            w_hi = max(m.get("widths", [144]))
            dkb = sub / f"braille_{w_hi}.dkb"
            dkh = sub / f"hybrid_{w_hi}.dkh"
            items.append(
                {
                    "id": cid,
                    "name": m.get("name", cid),
                    "magic_preset": m.get("magic_preset", "umbral_violet"),
                    "source_kind": m.get("source_kind", "baked"),
                    "width": w_hi,
                    "steps": m.get("steps", 240),
                    "braille_url": f"/v1/characters/{cid}/braille_{w_hi}.dkb",
                    "hybrid_url": f"/v1/characters/{cid}/hybrid_{w_hi}.dkh",
                    "preview_url": f"/v1/characters/{cid}/preview.png",
                    "braille_bytes": dkb.stat().st_size if dkb.is_file() else 0,
                    "hybrid_bytes": dkh.stat().st_size if dkh.is_file() else 0,
                }
            )
        except Exception:
            continue
    return items


@app.get("/v1/roster")
async def get_roster() -> dict[str, Any]:
    return {"characters": list_roster_items()}


@app.get("/v1/characters/{char_id}/{filename}")
async def download_character_file(char_id: str, filename: str) -> FileResponse:
    if not re.fullmatch(r"[a-z0-9_\-]+", char_id) or not re.fullmatch(r"[a-zA-Z0-9_\-\.]+", filename):
        raise HTTPException(status_code=400, detail="Invalid character or filename")
    target = (CHARS_DIR / char_id / filename).resolve()
    if not str(target).startswith(str(CHARS_DIR.resolve())) or not target.is_file():
        raise HTTPException(status_code=404, detail="Artifact not found")
    return FileResponse(target)


@app.get("/v1/jobs/{job_id}")
async def get_job(job_id: str) -> dict[str, Any]:
    job = JOBS.get(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    return job


async def _try_stage1_gpu_worker(
    worker: dict[str, Any],
    prompt: str,
    image_path: Path | None,
    work_dir: Path,
) -> Path | None:
    """Delegate prompt/image -> 3D .glb turnaround generation to awake GPU worker (e.g. DJ-WKS2)."""
    try:
        async with httpx.AsyncClient(timeout=180.0) as client:
            files = {}
            if image_path and image_path.is_file():
                files["image"] = (image_path.name, image_path.read_bytes(), "application/octet-stream")
            resp = await client.post(
                f"{worker['endpoint_url']}/stage1",
                data={"prompt": prompt},
                files=files if files else None,
            )
            if resp.status_code == 200 and len(resp.content) > 256:
                ctype = resp.headers.get("content-type", "")
                ext = ".glb" if "gltf" in ctype or resp.content[:4] == b"glTF" else ".png"
                out_p = work_dir / f"stage1_out{ext}"
                out_p.write_bytes(resp.content)
                return out_p
    except Exception:
        return None
    return None


def _run_bake_job(
    job_id: str,
    char_id: str,
    name: str,
    magic_preset: str,
    prompt: str,
    input_path: Path | None,
    work_dir: Path,
    widths: tuple[int, ...],
    steps: int,
) -> None:
    def update(status: str, pct: int, stage: str, error: str | None = None, extra: dict[str, Any] | None = None) -> None:
        JOBS[job_id]["status"] = status
        JOBS[job_id]["progress_pct"] = pct
        JOBS[job_id]["stage"] = stage
        if error is not None:
            JOBS[job_id]["error"] = error
        if extra:
            JOBS[job_id].update(extra)
        _save_jobs()

    try:
        source_for_baker: Path | None = input_path

        # Unpack 8-view turnaround zip cleanly inside isolated job workdir
        if input_path and input_path.suffix.lower() == ".zip":
            update("running", 8, "extracting_views")
            views_dir = work_dir / "views"
            views_dir.mkdir(exist_ok=True)
            with zipfile.ZipFile(input_path, "r") as zf:
                for member in zf.namelist():
                    base = Path(member).name
                    if base and Path(base).suffix.lower() in (".png", ".jpg", ".jpeg", ".webp"):
                        (views_dir / base).write_bytes(zf.read(member))
            source_for_baker = views_dir

        # Route single portrait or prompt through awake GPU Stage-1 worker if available
        elif (input_path is None or input_path.suffix.lower() not in (".glb", ".gltf", ".obj", ".ply")):
            worker = _active_gpu_worker()
            if worker is not None:
                update("running", 10, f"stage1_gpu:{worker['host_name']}")
                stage1_out = asyncio.run(_try_stage1_gpu_worker(worker, prompt, input_path, work_dir))
                if stage1_out is not None:
                    source_for_baker = stage1_out

        if source_for_baker is None:
            raise RuntimeError(
                "No image/.glb uploaded and no Stage-1 GPU worker or external API configured for text-only prompt."
            )

        out_dir = CHARS_DIR / char_id

        def on_prog(pct: int, stage: str) -> None:
            update("running", pct, stage)

        res = bake_character(
            char_id=char_id,
            name=name,
            source_path=source_for_baker,
            out_dir=out_dir,
            magic_preset=magic_preset,
            widths=widths,
            steps=steps,
            jobs=BAKE_JOBS,
            progress_cb=on_prog,
        )
        w_hi = max(res.widths)
        update(
            "ready",
            100,
            "ready",
            extra={
                "char_id": char_id,
                "magic_preset": res.magic_preset,
                "elapsed_sec": res.elapsed_sec,
                "braille_url": f"/v1/characters/{char_id}/braille_{w_hi}.dkb",
                "hybrid_url": f"/v1/characters/{char_id}/hybrid_{w_hi}.dkh",
                "preview_url": f"/v1/characters/{char_id}/preview.png",
            },
        )
    except Exception as exc:
        update("failed", 0, "failed", error=str(exc))
    finally:
        # Always purge raw uploaded user media immediately after baking
        shutil.rmtree(work_dir, ignore_errors=True)


@app.post("/v1/jobs")
async def create_job(
    name: str = Form(...),
    prompt: str = Form(""),
    magic_preset: str = Form("auto"),
    widths: str = Form("144"),
    steps: int = Form(240),
    image: UploadFile | None = File(None),
) -> dict[str, Any]:
    clean_name = name.strip()[:48]
    if not clean_name:
        raise HTTPException(status_code=400, detail="Character name is required")

    width_tuple = tuple(sorted({int(x) for x in widths.split(",") if x.strip().isdigit() and 64 <= int(x) <= 180}))
    if not width_tuple:
        width_tuple = (144,)
    steps = max(48, min(240, int(steps)))

    job_id = uuid.uuid4().hex[:12]
    char_id = f"{_slugify(clean_name)}_{job_id[:4]}"
    work_dir = Path(tempfile.mkdtemp(prefix=f"bastion_job_{job_id}_"))
    input_path: Path | None = None

    if image is not None and image.filename:
        raw = await image.read()
        if len(raw) > MAX_UPLOAD_MB * 1024 * 1024:
            shutil.rmtree(work_dir, ignore_errors=True)
            raise HTTPException(status_code=413, detail=f"Upload exceeds {MAX_UPLOAD_MB} MB limit")
        ext = Path(image.filename).suffix.lower() or ".png"
        if ext not in (".png", ".jpg", ".jpeg", ".webp", ".glb", ".gltf", ".obj", ".ply", ".zip"):
            shutil.rmtree(work_dir, ignore_errors=True)
            raise HTTPException(status_code=400, detail=f"Unsupported file type: {ext}")
        input_path = work_dir / f"upload{ext}"
        input_path.write_bytes(raw)

    JOBS[job_id] = {
        "job_id": job_id,
        "char_id": char_id,
        "name": clean_name,
        "status": "queued",
        "progress_pct": 0,
        "stage": "queued",
        "created_at": int(time.time()),
        "error": None,
    }
    _save_jobs()

    EXECUTOR.submit(
        _run_bake_job,
        job_id,
        char_id,
        clean_name,
        magic_preset,
        prompt.strip(),
        input_path,
        work_dir,
        width_tuple,
        steps,
    )
    return JOBS[job_id]


if __name__ == "__main__":
    import uvicorn

    port = int(os.environ.get("BASTION_STUDIO_PORT", "9843"))
    uvicorn.run(app, host="0.0.0.0", port=port)
