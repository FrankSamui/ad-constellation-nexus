from __future__ import annotations

import hashlib
import shutil
import tempfile
from pathlib import Path
from typing import BinaryIO

import nibabel as nib
import numpy as np
from fastapi import UploadFile

ALLOWED_SUFFIXES = (".nii", ".nii.gz")


def extension(name: str) -> str:
    lowered = name.lower()
    if lowered.endswith(".nii.gz"):
        return ".nii.gz"
    if lowered.endswith(".nii"):
        return ".nii"
    return ""


def validate_name(name: str) -> None:
    if not extension(name):
        raise ValueError("仅支持 .nii 和 .nii.gz 文件")
    if ".." in name or "/" in name or "\\" in name:
        raise ValueError("文件名非法")


def save_upload(upload: UploadFile, directory: Path, role: str) -> Path:
    name = upload.filename or ""
    validate_name(name)
    path = directory / f"{role}{extension(name)}"
    with path.open("wb") as target:
        shutil.copyfileobj(upload.file, target)
    if path.stat().st_size <= 0:
        raise ValueError(f"{role} 文件为空")
    return path


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def inspect_image(path: Path, role: str) -> tuple[dict, nib.spatialimages.SpatialImage]:
    try:
        image = nib.load(str(path))
        shape = tuple(int(value) for value in image.shape)
        affine = np.asarray(image.affine, dtype=float)
        if role in {"original", "gm"} and len(shape) != 3:
            raise ValueError(f"{role} 图像必须是三维 NIfTI")
        valid_deformation_shape = (
            len(shape) == 4 and shape[-1] == 3
        ) or (
            len(shape) == 5 and shape[-2:] == (1, 3)
        )
        if role == "deformation" and not valid_deformation_shape:
            raise ValueError("形变场必须是 (X,Y,Z,3) 或 (X,Y,Z,1,3) NIfTI")
        metadata = {
            "shape": list(shape),
            "dtype": str(image.get_data_dtype()),
            "zooms": [float(value) for value in image.header.get_zooms()],
            "affine": affine.tolist(),
            "orientation": list(nib.aff2axcodes(affine)),
            "sha256": sha256(path),
            "size_bytes": path.stat().st_size,
        }
        return metadata, image
    except Exception as exc:
        raise ValueError(f"无法读取 {role} NIfTI: {exc}") from exc


def validate_paths(original: Path, gm: Path, deformation: Path) -> dict:
    original_meta, original_image = inspect_image(original, "original")
    gm_meta, gm_image = inspect_image(gm, "gm")
    deformation_meta, deformation_image = inspect_image(deformation, "deformation")
    gm_shape = tuple(gm_image.shape[:3])
    deformation_shape = tuple(deformation_image.shape[:3])
    if gm_shape != deformation_shape:
        raise ValueError(f"GM 与形变场空间尺寸不一致: {gm_shape} != {deformation_shape}")
    if not np.allclose(gm_image.affine, deformation_image.affine, atol=1e-4):
        raise ValueError("GM 与形变场仿射矩阵不一致")
    hashes = [original_meta["sha256"], gm_meta["sha256"], deformation_meta["sha256"]]
    if len(set(hashes)) != len(hashes):
        raise ValueError("三个上传文件中存在内容重复")
    return {
        "valid": True,
        "message": "三类 NIfTI 文件完整且可读取",
        "files": {"original": original_meta, "gm": gm_meta, "deformation": deformation_meta},
        "grid": {"gm_deformation_compatible": True},
    }
