from __future__ import annotations

import os
import tempfile
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, File, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware

from .inference_api import (
    ClusterRequest,
    GmOverlayRequest,
    InferenceRequest,
    build_gm_overlay,
    recompute_clusters,
    run_inference,
)
from .model_registry import ModelRegistry
from .nifti_service import save_upload, validate_paths
from .runtime_manager import RuntimeManager
from .progress_store import progress_store

APP_VERSION = "0.0.5.1"
APP_ROOT = Path(__file__).resolve().parents[1]
registry = ModelRegistry(APP_ROOT / "models")
runtime_manager = RuntimeManager(registry)


@asynccontextmanager
async def lifespan(_: FastAPI):
    runtime_manager.refresh()
    yield


app = FastAPI(
    title="AD Constellation Nexus Inference",
    version=APP_VERSION,
    lifespan=lifespan,
)
cors_origins = [value.strip() for value in os.getenv(
    "ADNC_PYTHON_CORS_ORIGINS", "http://localhost:5173,http://127.0.0.1:5173"
).split(",") if value.strip()]
if cors_origins:
    app.add_middleware(
        CORSMiddleware,
        allow_origins=cors_origins,
        allow_methods=["GET", "POST"],
        allow_headers=["Content-Type"],
    )


@app.get("/health")
def health() -> dict:
    discovered = registry.discover()
    diagnostics = runtime_manager.diagnostics()
    return {
        "status": "UP" if not diagnostics["loadErrors"] else "DEGRADED",
        "version": APP_VERSION,
        "discoveredModelCount": len(discovered),
        "discoveryErrors": registry.diagnostics(),
        **diagnostics,
    }


@app.get("/api/v1/models")
def models() -> dict:
    ready = [item.to_dict() for item in runtime_manager.ready_descriptors()]
    return {
        "models": ready,
        "count": len(ready),
        "diagnostics": {
            **runtime_manager.diagnostics(),
            "discoveryErrors": registry.diagnostics(),
        },
    }


@app.post("/api/v1/nifti/validate")
def validate_nifti(
    original: UploadFile = File(...),
    gm: UploadFile = File(...),
    deformation: UploadFile = File(...),
) -> dict:
    try:
        with tempfile.TemporaryDirectory(prefix="adnc-validation-") as directory:
            root = Path(directory)
            original_path = save_upload(original, root, "original")
            gm_path = save_upload(gm, root, "gm")
            deformation_path = save_upload(deformation, root, "deformation")
            return validate_paths(original_path, gm_path, deformation_path)
    except Exception as exc:
        return {"valid": False, "message": str(exc)}


@app.post("/api/v1/clusters")
def clusters(request: ClusterRequest) -> dict:
    try:
        return recompute_clusters(request, registry, runtime_manager)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"聚类刷新失败: {exc}") from exc


@app.post("/api/v1/gm-overlay")
def gm_overlay(request: GmOverlayRequest) -> dict:
    try:
        return build_gm_overlay(request)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"GM 叠加准备失败: {exc}") from exc


@app.get("/api/v1/progress/{task_id}")
def progress(task_id: int) -> dict:
    return progress_store.get(task_id)


@app.post("/api/v1/infer")
def infer(request: InferenceRequest) -> dict:
    try:
        return run_inference(request, registry, runtime_manager)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"分析执行失败: {exc}") from exc
