from __future__ import annotations

import base64
import gzip
import sys
import time
from pathlib import Path
from types import SimpleNamespace
from typing import Any, Callable

import nibabel as nib
import numpy as np
import pandas as pd
from pydantic import BaseModel, Field

CORE_ROOT = Path(__file__).resolve().parents[1] / "adnc_core"
if str(CORE_ROOT) not in sys.path:
    sys.path.insert(0, str(CORE_ROOT))

from services.case_loader import LoadedCase
from services.cluster_similarity_service import ClusterSimilarityService
from services.explanation_service import ExplanationService
from services.inference_service import InferenceService
from utils.nii_utils import (
    backproject_roi_ids_to_native_masks,
    build_local_support_coords,
    load_deformation_field,
    load_nii_array_and_affine,
    pack_integer_voxel_coords,
    packed_voxel_set_centroid,
    project_atlas_support_to_native_voxel_set,
    unpack_packed_voxel_set,
    validate_atlas_compatibility,
    validate_same_grid,
)
from utils.cluster_combo import combo_key
from visualization.leiden_cluster import LeidenClusterer

from .model_registry import ModelRegistry
from .runtime_manager import RuntimeManager
from .progress_store import build_scaled_progress_callback, progress_store
from .cluster_compatibility import family_edge_weights, predecessor_cluster_nodes, top_rois
from .roi_labels import normalize_roi_label_map


class InferenceRequest(BaseModel):
    task_id: int | None = None
    model_root: str
    model_key: str
    classification_target: str
    original_path: str
    gm_path: str
    deformation_path: str
    features: dict[str, float]
    explanation_repeats: int = Field(default=32, ge=1, le=256)
    explanation_steps: int = Field(default=32, ge=4, le=256)
    cluster_granularity: int = Field(default=2, ge=1, le=5)
    cluster_distance_limit: float = Field(default=8.0)
    min_cluster_nodes: int = Field(default=5, ge=1, le=32)
    max_roi_overlays: int = Field(default=12, ge=0, le=64)


class ClusterRequest(BaseModel):
    model_root: str
    model_key: str
    classification_target: str
    nodes: list[dict[str, Any]]
    edges: list[dict[str, Any]]
    granularity: int = Field(default=2, ge=1, le=5)
    distance_limit: float = Field(default=8.0)
    min_cluster_nodes: int = Field(default=5, ge=1, le=32)


class GmOverlayRequest(BaseModel):
    gm_path: str
    atlas_path: str
    native_payload: dict[str, Any]


def _normalize_distance_limit(value: float) -> float:
    distance = float(value)
    if distance == -1.0:
        return float("inf")
    supported = (1.0, 4.0, 8.0, 12.0, 16.0, 24.0)
    for candidate in supported:
        if abs(distance - candidate) < 1e-6:
            return candidate
    raise ValueError("聚类距离仅支持 1、4、8、12、16、24 或无限制")


def _safe_path(value: str) -> Path:
    path = Path(value).expanduser().resolve()
    if not path.is_file():
        raise FileNotFoundError(f"输入文件不存在: {path}")
    return path


def _loaded_case(request: InferenceRequest) -> LoadedCase:
    original = _safe_path(request.original_path)
    gm = _safe_path(request.gm_path)
    deformation = _safe_path(request.deformation_path)
    native_array, native_affine = load_nii_array_and_affine(str(original))
    gm_array, gm_affine = load_nii_array_and_affine(str(gm))
    y_array, y_affine = load_deformation_field(str(deformation))
    validate_same_grid(gm_array, y_array, gm_affine, y_affine, context="GM image and deformation field")
    native_header = nib.load(str(original)).header
    spacing = tuple(float(value) for value in native_header.get_zooms()[:3])
    return LoadedCase(
        subject=original.name.removesuffix(".gz").removesuffix(".nii"),
        native_path=str(original), gm_path=str(gm), y_path=str(deformation),
        native_array=native_array, gm_array=gm_array, y_array=y_array,
        native_affine=native_affine, gm_affine=gm_affine, y_affine=y_affine,
        excel_row=pd.Series(request.features, dtype=float), native_spacing=spacing,
    )


def build_gm_overlay(request: GmOverlayRequest) -> dict[str, Any]:
    gm_path = _safe_path(request.gm_path)
    atlas_path = _safe_path(request.atlas_path)
    gm_array, gm_affine = load_nii_array_and_affine(str(gm_path))
    atlas_image = nib.load(str(atlas_path))
    atlas_array = atlas_image.get_fdata(dtype=np.float32)
    validate_atlas_compatibility(gm_array, atlas_array, gm_affine, np.asarray(atlas_image.affine, dtype=np.float64))
    loaded_case = SimpleNamespace(gm_path=str(gm_path), gm_affine=gm_affine)
    return _gm_overlay_payload(loaded_case, atlas_image, request.native_payload)


def _tensor_list(value: Any) -> list:
    if value is None:
        return []
    if hasattr(value, "detach"):
        value = value.detach().cpu().numpy()
    return np.asarray(value).tolist()


def _serialize_voxel_set(voxel_set: Any) -> dict[str, Any]:
    return {
        "flat_index": np.asarray(voxel_set.flat_index, dtype=np.int64).tolist(),
        "shape": [int(value) for value in voxel_set.shape[:3]],
        "bbox_min": [int(value) for value in voxel_set.bbox_min[:3]],
        "bbox_max": [int(value) for value in voxel_set.bbox_max[:3]],
    }

def _serialize_display_binary_mask(
    mask: np.ndarray,
    raw_to_display_ornt: np.ndarray,
    source_shape: tuple[int, int, int],
    display_shape: tuple[int, int, int],
) -> dict[str, Any]:
    raw_coords = np.argwhere(np.asarray(mask, dtype=bool))
    raw_voxel_set = pack_integer_voxel_coords(raw_coords, source_shape)
    display_voxel_set = _map_raw_voxel_set_to_canonical(
        raw_voxel_set,
        raw_to_display_ornt,
        source_shape,
        display_shape,
    )
    display_coords = unpack_packed_voxel_set(display_voxel_set)
    if display_coords.size == 0:
        raise ValueError("ROI 显示掩膜为空")

    minimum = display_coords.min(axis=0).astype(np.int64)
    maximum = display_coords.max(axis=0).astype(np.int64)
    cropped_shape = (maximum - minimum + 3).astype(np.int64)
    local_coords = display_coords - minimum + 1
    cropped = np.zeros(tuple(int(value) for value in cropped_shape), dtype=np.uint8)
    cropped[tuple(local_coords.T)] = 1
    compressed = gzip.compress(cropped.tobytes(order="F"), compresslevel=6)
    return {
        "encoding": "gzip-base64-uint8-fortran",
        "shape": [int(value) for value in cropped_shape],
        "originIndex": [int(value - 1) for value in minimum],
        "data": base64.b64encode(compressed).decode("ascii"),
    }


def _map_raw_voxel_set_to_canonical(voxel_set: Any, orientation: np.ndarray, source_shape: tuple[int, int, int], display_shape: tuple[int, int, int]) -> Any:
    coords = unpack_packed_voxel_set(voxel_set)
    if coords.size == 0:
        return pack_integer_voxel_coords(coords, display_shape)
    mapped = np.zeros((coords.shape[0], 3), dtype=np.int64)
    source_dims = np.asarray(source_shape, dtype=np.int64)
    for raw_axis in range(3):
        display_axis = int(orientation[raw_axis, 0])
        direction = int(orientation[raw_axis, 1])
        values = coords[:, raw_axis]
        mapped[:, display_axis] = values if direction == 1 else (source_dims[raw_axis] - 1) - values
    return pack_integer_voxel_coords(mapped, display_shape)


def _clamp_voxel_coord(coord: np.ndarray, shape: tuple[int, int, int]) -> list[int]:
    return [int(max(0, min(int(shape[axis]) - 1, round(float(coord[axis]))))) for axis in range(3)]


def _overlay_alpha_score(item: dict[str, Any]) -> float:
    for key in ("scoreAlpha", "score_alpha", "score", "score_signed"):
        value = item.get(key)
        if value is not None:
            return float(value)
    return 0.0


def _gm_support_fields(
    gm_coord: np.ndarray,
    support: np.ndarray,
    source_shape: tuple[int, int, int],
    display_shape: tuple[int, int, int],
    display_spacing: tuple[float, float, float],
    raw_to_display_ornt: np.ndarray,
) -> dict[str, Any]:
    raw_voxel_set = pack_integer_voxel_coords(support, source_shape)
    display_voxel_set = _map_raw_voxel_set_to_canonical(
        raw_voxel_set,
        raw_to_display_ornt,
        source_shape,
        display_shape,
    )
    display_centroid = packed_voxel_set_centroid(display_voxel_set)
    if display_centroid is None:
        raise ValueError("GM 节点支持区域为空")
    display_coord = _clamp_voxel_coord(display_centroid, display_shape)
    return {
        "gm_coord": [int(value) for value in gm_coord],
        "gm_display_coord": display_coord,
        "gm_display_coord_float": [float(value) for value in display_centroid],
        "gm_display_coord_3d": [
            float((display_centroid[index] + 0.5) * display_spacing[index]) for index in range(3)
        ],
        "gm_display_voxel_count": int(np.asarray(display_voxel_set.flat_index).size),
        "gm_display_voxel_set": _serialize_voxel_set(display_voxel_set),
    }


def _load_and_validate_atlas(loaded_case: LoadedCase, bundle: Any) -> nib.spatialimages.SpatialImage:
    atlas_image = nib.load(bundle.atlas_path)
    atlas_array = atlas_image.get_fdata(dtype=np.float32)
    atlas_affine = np.asarray(atlas_image.affine, dtype=np.float64)
    validate_atlas_compatibility(loaded_case.gm_array, atlas_array, loaded_case.gm_affine, atlas_affine)
    return atlas_image


def _native_overlay_payload(
    loaded_case: LoadedCase,
    inference_result: Any,
    explanation_result: Any,
    max_roi_overlays: int,
    *,
    atlas_image: nib.spatialimages.SpatialImage | None = None,
    progress_callback: Callable[[int, str], None] | None = None,
) -> dict[str, Any]:
    bundle = inference_result.bundle
    atlas_image = atlas_image or _load_and_validate_atlas(loaded_case, bundle)
    atlas_array = atlas_image.get_fdata(dtype=np.float32)

    source_image = nib.load(loaded_case.native_path)
    canonical_image = nib.as_closest_canonical(source_image)
    source_shape = tuple(int(value) for value in source_image.shape[:3])
    display_shape = tuple(int(value) for value in canonical_image.shape[:3])
    display_spacing = tuple(float(value) for value in canonical_image.header.get_zooms()[:3])
    raw_to_display_ornt = np.asarray(
        nib.orientations.ornt_transform(
            nib.orientations.io_orientation(np.asarray(source_image.affine, dtype=np.float64)),
            nib.orientations.io_orientation(np.asarray(canonical_image.affine, dtype=np.float64)),
        ),
        dtype=np.float64,
    )

    gm_source_image = nib.load(loaded_case.gm_path)
    gm_canonical_image = nib.as_closest_canonical(gm_source_image)
    gm_source_shape = tuple(int(value) for value in gm_source_image.shape[:3])
    gm_display_shape = tuple(int(value) for value in gm_canonical_image.shape[:3])
    gm_display_spacing = tuple(float(value) for value in gm_canonical_image.header.get_zooms()[:3])
    gm_raw_to_display_ornt = np.asarray(
        nib.orientations.ornt_transform(
            nib.orientations.io_orientation(np.asarray(gm_source_image.affine, dtype=np.float64)),
            nib.orientations.io_orientation(np.asarray(gm_canonical_image.affine, dtype=np.float64)),
        ),
        dtype=np.float64,
    )

    valid_atlas = np.asarray(atlas_array > 0, dtype=np.uint8)
    source_nodes = list(explanation_result.gat_nodes or [])
    native_nodes: list[dict[str, Any]] = []
    total_nodes = max(1, len(source_nodes))
    if progress_callback is not None:
        progress_callback(68, "投影显著图像节点")
    for node_index, node in enumerate(source_nodes, start=1):
        gm_coord = np.asarray(node.get("coord", [0, 0, 0]), dtype=np.int64).reshape(-1)[:3]
        gm_coord = np.clip(gm_coord, [0, 0, 0], np.asarray(atlas_array.shape[:3], dtype=np.int64) - 1)
        support = build_local_support_coords(gm_coord, atlas_array.shape[:3], radius=1, validity_mask=valid_atlas)
        if support.size == 0:
            support = np.asarray(gm_coord, dtype=np.int64).reshape(1, 3)
        native_voxel_set = project_atlas_support_to_native_voxel_set(
            support, loaded_case.y_array, loaded_case.native_affine, source_shape
        )
        if native_voxel_set.is_empty():
            continue
        display_voxel_set = _map_raw_voxel_set_to_canonical(
            native_voxel_set, raw_to_display_ornt, source_shape, display_shape
        )
        if display_voxel_set.is_empty():
            continue
        native_centroid = packed_voxel_set_centroid(native_voxel_set)
        display_centroid = packed_voxel_set_centroid(display_voxel_set)
        if native_centroid is None or display_centroid is None:
            continue

        mapped = dict(node)
        mapped.update(_gm_support_fields(
            gm_coord,
            support,
            gm_source_shape,
            gm_display_shape,
            gm_display_spacing,
            gm_raw_to_display_ornt,
        ))
        mapped["native_raw_coord_float"] = [float(value) for value in native_centroid]
        mapped["coord"] = _clamp_voxel_coord(display_centroid, display_shape)
        mapped["coord_float"] = [float(value) for value in display_centroid]
        mapped["display_coord"] = list(mapped["coord"])
        mapped["display_coord_float"] = list(mapped["coord_float"])
        mapped["display_coord_3d"] = [
            float((display_centroid[index] + 0.5) * display_spacing[index]) for index in range(3)
        ]
        mapped["atlas_support_size"] = int(support.shape[0])
        mapped["native_voxel_count"] = int(np.asarray(native_voxel_set.flat_index).size)
        mapped["display_voxel_count"] = int(np.asarray(display_voxel_set.flat_index).size)
        mapped["native_voxel_set"] = _serialize_voxel_set(native_voxel_set)
        mapped["display_voxel_set"] = _serialize_voxel_set(display_voxel_set)
        mapped["coordinate_space"] = "RAS_CANONICAL"
        native_nodes.append(mapped)
        if progress_callback is not None:
            value = 68 + int(round(node_index / total_nodes * 6))
            progress_callback(value, f"投影显著图像节点（{node_index}/{len(source_nodes)}）")

    ordered_roi_items = sorted(
        explanation_result.roi_items,
        key=lambda item: abs(float(item.get("score_signed", item.get("score", 0.0)))),
        reverse=True,
    )
    roi_ids = list(dict.fromkeys(
        int(item.get("roi_id", 0))
        for item in ordered_roi_items
        if int(item.get("roi_id", 0)) > 0
    ))

    def report_roi_progress(done: int, total: int, _key: str, params: dict[str, object]) -> None:
        if progress_callback is None:
            return
        ratio = min(max(float(done) / max(float(total), 1.0), 0.0), 1.0)
        value = 74 + int(round(ratio * 12))
        roi_index = params.get("roi_index")
        roi_total = params.get("roi_total")
        suffix = f"（{roi_index}/{roi_total}）" if roi_index is not None and roi_total is not None else ""
        progress_callback(value, f"映射重要脑区到原始空间{suffix}")

    if progress_callback is not None:
        progress_callback(74, "映射重要脑区到原始空间")
    native_masks = backproject_roi_ids_to_native_masks(
        atlas_array=np.asarray(atlas_array, dtype=np.int32),
        roi_ids=roi_ids,
        y_array=loaded_case.y_array,
        native_affine=loaded_case.native_affine,
        native_shape=source_shape,
        progress_callback=report_roi_progress,
    ) if roi_ids else {}

    if progress_callback is not None:
        progress_callback(86, "生成脑区叠加数据")
    display_nonzero_voxels = int(sum(np.count_nonzero(mask) for mask in native_masks.values()))
    selected_roi_items: list[tuple[dict[str, Any], np.ndarray, int]] = []
    for item in ordered_roi_items:
        if len(selected_roi_items) >= max_roi_overlays:
            break
        roi_id = int(item.get("roi_id", 0))
        mask = native_masks.get(roi_id)
        voxel_count = int(np.count_nonzero(mask)) if mask is not None else 0
        if voxel_count <= 0:
            continue
        if display_nonzero_voxels > 0 and voxel_count / float(display_nonzero_voxels) >= 0.12:
            continue
        selected_roi_items.append((item, mask, voxel_count))

    label_volume = np.zeros(source_shape, dtype=np.uint16)
    labels: list[dict[str, Any]] = []
    total_rois = max(1, len(selected_roi_items))
    for overlay_label, (item, mask, voxel_count) in enumerate(selected_roi_items, start=1):
        roi_id = int(item.get("roi_id", 0))
        coords = np.argwhere(mask > 0)
        label_volume[mask > 0] = overlay_label
        labels.append({
            "overlayLabel": overlay_label,
            "roiId": roi_id,
            "name": item.get("name", item.get("roi_name", f"ROI {roi_id}")),
            "score": float(item.get("score_signed", item.get("score", 0.0))),
            "scoreAlpha": float(item.get("score_alpha", 0.0)),
            "voxelCount": voxel_count,
            "centroid": coords.mean(axis=0).tolist(),
            "bounds": [coords.min(axis=0).tolist(), coords.max(axis=0).tolist()],
            "displayMask": _serialize_display_binary_mask(
                mask,
                raw_to_display_ornt,
                source_shape,
                display_shape,
            ),
        })
        if progress_callback is not None:
            value = 86 + int(round(overlay_label / total_rois * 3))
            progress_callback(value, f"生成脑区叠加数据（{overlay_label}/{len(selected_roi_items)}）")
    compressed = gzip.compress(label_volume.tobytes(order="F"), compresslevel=6) if labels else b""
    if progress_callback is not None:
        progress_callback(90, "图像映射完成")
    return {
        "supportVersion": 2,
        "shape": list(source_shape),
        "displayShape": list(display_shape),
        "spacing": list(display_spacing),
        "affine": np.asarray(loaded_case.native_affine, dtype=float).tolist(),
        "orientation": raw_to_display_ornt.tolist(),
        "nodes": native_nodes,
        "roiItems": [{
            "roiId": int(item.get("roi_id", 0)),
            "name": item.get("name", item.get("roi_name", f"ROI {int(item.get('roi_id', 0))}")),
            "score": float(item.get("score_signed", item.get("score", 0.0))),
            "scoreAlpha": float(item.get("score_alpha", 0.0)),
        } for item in ordered_roi_items if int(item.get("roi_id", 0)) > 0],
        "roiLabelVolume": {
            "encoding": "gzip-base64-uint16-le-fortran",
            "data": base64.b64encode(compressed).decode("ascii") if compressed else "",
            "labels": labels,
            "displayNonzeroVoxels": display_nonzero_voxels,
            "alphaMaxAbs": max(
                max((abs(float(item.get("score_alpha", 0.0))) for item in ordered_roi_items), default=0.0),
                1e-6,
            ),
        },
    }


def _gm_overlay_payload(
    loaded_case: LoadedCase,
    atlas_image: nib.spatialimages.SpatialImage,
    native_payload: dict[str, Any],
) -> dict[str, Any]:
    """Prepare ROI labels and exact node support masks on the canonical GM grid."""
    source_image = nib.load(loaded_case.gm_path)
    canonical_image = nib.as_closest_canonical(source_image)
    source_shape = tuple(int(value) for value in source_image.shape[:3])
    display_shape = tuple(int(value) for value in canonical_image.shape[:3])
    display_spacing = tuple(float(value) for value in canonical_image.header.get_zooms()[:3])
    raw_to_display_ornt = np.asarray(
        nib.orientations.ornt_transform(
            nib.orientations.io_orientation(np.asarray(source_image.affine, dtype=np.float64)),
            nib.orientations.io_orientation(np.asarray(canonical_image.affine, dtype=np.float64)),
        ),
        dtype=np.float64,
    )

    atlas_array = np.asarray(atlas_image.get_fdata(dtype=np.float32), dtype=np.int32)
    if tuple(int(value) for value in atlas_array.shape[:3]) != source_shape:
        raise ValueError("GM image and ROI atlas dimensions differ")

    valid_atlas = np.asarray(atlas_array > 0, dtype=np.uint8)
    nodes: list[dict[str, Any]] = []
    for source_node in native_payload.get("nodes", []):
        gm_coord = np.asarray(source_node.get("gm_coord", [0, 0, 0]), dtype=np.int64).reshape(-1)[:3]
        gm_coord = np.clip(gm_coord, [0, 0, 0], np.asarray(source_shape, dtype=np.int64) - 1)
        support = build_local_support_coords(gm_coord, source_shape, radius=1, validity_mask=valid_atlas)
        if support.size == 0:
            support = gm_coord.reshape(1, 3)
        mapped = dict(source_node)
        mapped.update(_gm_support_fields(
            gm_coord,
            support,
            source_shape,
            display_shape,
            display_spacing,
            raw_to_display_ornt,
        ))
        nodes.append(mapped)

    source_items = list(native_payload.get("roiItems", []))
    if not source_items:
        source_items = list(native_payload.get("roiLabelVolume", {}).get("labels", []))
    display_nonzero_voxels = int(np.count_nonzero(atlas_array))
    selected_items: list[tuple[dict[str, Any], np.ndarray, int]] = []
    for item in source_items:
        roi_id = int(item.get("roiId", item.get("roi_id", 0)))
        if roi_id <= 0:
            continue
        mask = atlas_array == roi_id
        voxel_count = int(np.count_nonzero(mask))
        if voxel_count <= 0:
            continue
        if display_nonzero_voxels > 0 and voxel_count / float(display_nonzero_voxels) >= 0.12:
            continue
        selected_items.append((item, mask, voxel_count))
        if len(selected_items) >= 12:
            break

    label_volume = np.zeros(source_shape, dtype=np.uint16)
    labels: list[dict[str, Any]] = []
    for overlay_label, (item, mask, voxel_count) in enumerate(selected_items, start=1):
        roi_id = int(item.get("roiId", item.get("roi_id", 0)))
        coords = np.argwhere(mask)
        label_volume[mask] = overlay_label
        labels.append({
            "overlayLabel": overlay_label,
            "roiId": roi_id,
            "name": item.get("name", item.get("roi_name", f"ROI {roi_id}")),
            "score": float(item.get("score", item.get("score_signed", 0.0))),
            "scoreAlpha": _overlay_alpha_score(item),
            "voxelCount": voxel_count,
            "centroid": coords.mean(axis=0).tolist(),
            "bounds": [coords.min(axis=0).tolist(), coords.max(axis=0).tolist()],
            "displayMask": _serialize_display_binary_mask(
                mask,
                raw_to_display_ornt,
                source_shape,
                display_shape,
            ),
        })

    compressed = gzip.compress(label_volume.tobytes(order="F"), compresslevel=6) if labels else b""
    return {
        "supportVersion": 2,
        "shape": list(source_shape),
        "displayShape": list(display_shape),
        "spacing": list(display_spacing),
        "affine": np.asarray(loaded_case.gm_affine, dtype=float).tolist(),
        "orientation": raw_to_display_ornt.tolist(),
        "nodes": nodes,
        "roiLabelVolume": {
            "encoding": "gzip-base64-uint16-le-fortran",
            "data": base64.b64encode(compressed).decode("ascii") if compressed else "",
            "labels": labels,
            "displayNonzeroVoxels": display_nonzero_voxels,
            "alphaMaxAbs": max(
                max((abs(_overlay_alpha_score(item)) for item in source_items), default=0.0),
                1e-6,
            ),
        },
    }

def _edge_arrays(edges: list[dict[str, Any]]) -> tuple[np.ndarray, np.ndarray]:
    if not edges:
        return np.empty((2, 0), dtype=np.int64), np.empty((0,), dtype=float)
    edge_index = np.asarray(
        [[int(edge.get("source", -1)) for edge in edges], [int(edge.get("target", -1)) for edge in edges]],
        dtype=np.int64,
    )
    edge_weight = np.asarray(
        [float(edge.get("family_weight", edge.get("weight", 0.0))) for edge in edges], dtype=float
    )
    return edge_index, edge_weight




def _json_value(value: Any) -> Any:
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    if isinstance(value, dict):
        return {str(key): _json_value(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [_json_value(item) for item in value]
    if hasattr(value, "detach"):
        value = value.detach().cpu().numpy()
    if isinstance(value, np.ndarray):
        return value.tolist()
    try:
        return np.asarray(value).tolist()
    except Exception:
        return str(value)


def _cluster_payload(
    *,
    nodes: list[dict[str, Any]],
    edges: list[dict[str, Any]],
    model_path: str,
    model_key: str,
    classification_target: str,
    granularity: int,
    distance_limit: float,
    min_cluster_nodes: int = 5,
    roi_label_map: object = None,
    subject: str = "",
    progress_callback: Callable[[int, str], None] | None = None,
) -> dict[str, Any]:
    distance_limit = _normalize_distance_limit(distance_limit)
    min_cluster_nodes = max(1, int(min_cluster_nodes))
    if progress_callback is not None:
        progress_callback(90, "准备星座聚类")
    edge_index, edge_weight = _edge_arrays(edges)
    cluster_nodes = predecessor_cluster_nodes(nodes)
    clusterer = LeidenClusterer(
        distance_limit=distance_limit,
        min_cluster_nodes=1,
        granularity_value=granularity,
    )
    if progress_callback is not None:
        progress_callback(91, "生成基础星座聚类")
    clusters = clusterer.cluster(cluster_nodes, edge_index, edge_weight)

    edge_lookup: dict[tuple[int, int], float] = {}
    for edge in edges:
        source, target = int(edge.get("source", -1)), int(edge.get("target", -1))
        weight = float(edge.get("family_weight", edge.get("weight", 0.0)))
        if source == target or source < 0 or target < 0 or weight <= 0.0:
            continue
        edge_lookup[(source, target)] = weight
        if (target, source) not in edge_lookup:
            edge_lookup[(target, source)] = weight
    undirected: dict[tuple[int, int], float] = {}
    seen_pairs: set[tuple[int, int]] = set()
    for (source, target), weight in edge_lookup.items():
        key = tuple(sorted((source, target)))
        if key[0] == key[1] or key in seen_pairs:
            continue
        seen_pairs.add(key)
        undirected[key] = float(weight)

    records: list[dict[str, Any]] = []
    label_map = normalize_roi_label_map(roi_label_map)
    for index, members in enumerate(clusters, start=1):
        ids = {int(node["node_index"]) for node in members}
        cluster_edges = [
            {"src": source, "dst": target, "family_weight": weight}
            for (source, target), weight in undirected.items()
            if source in ids and target in ids
        ]
        gm_coords = np.asarray([node.get("gm_coord", node.get("coord", [0, 0, 0])) for node in members], dtype=float)
        display_coords = np.asarray([node.get("display_coord", node.get("coord", [0, 0, 0])) for node in members], dtype=float)
        physical_coords = np.asarray([node.get("display_coord_3d", node.get("coord", [0, 0, 0])) for node in members], dtype=float)
        signed = [float(node.get("score_signed", 0.0)) for node in members]
        absolute = [float(node.get("score_abs", abs(node.get("score_signed", 0.0)))) for node in members]
        alpha = [float(node.get("score_alpha", node.get("alpha", 0.0))) for node in members]
        roi_ids = [int(node.get("roi_id", 0)) for node in members]
        dominant = max(set(roi_ids), key=roi_ids.count) if roi_ids else 0
        leading_rois = top_rois(members)
        records.append({
            "subject": subject,
            "cluster_id": index,
            "cluster_index": index,
            "node_count": len(members),
            "nodeIds": sorted(ids),
            "edges": cluster_edges,
            "family_density": float(len(cluster_edges) / max(len(members) * max(len(members) - 1, 1) / 2.0, 1.0)),
            "dominant_roi_id": dominant,
            "dominant_roi_name": label_map.get(dominant, f"ROI {dominant}"),
            "top_rois": leading_rois,
            "top_roi_names": [label_map.get(roi_id, f"ROI {roi_id}") for roi_id in leading_rois],
            "mean_signed_score": float(np.mean(signed)) if signed else 0.0,
            "score_signed_sum": float(np.sum(signed)) if signed else 0.0,
            "score_alpha": float(np.sum(alpha)) if alpha else 0.0,
            "mean_abs_score": float(np.mean(absolute)) if absolute else 0.0,
            "peak_abs_score": float(max(absolute)) if absolute else 0.0,
            "center": gm_coords.mean(axis=0).tolist(),
            "display_center": display_coords.mean(axis=0).tolist(),
            "display_center_3d": physical_coords.mean(axis=0).tolist(),
            "bounds": [physical_coords.min(axis=0).tolist(), physical_coords.max(axis=0).tolist()],
        })

    similarity_root = Path(model_path) / "cluster_similarity"
    combination = combo_key(granularity, distance_limit)
    service = ClusterSimilarityService(str(similarity_root))
    if progress_callback is not None:
        progress_callback(93, "检查聚类相似性资源")
    if service.has_bundle(model_key, combination):
        eligible = [dict(record) for record in records if int(record.get("node_count", 0)) >= min_cluster_nodes]
        if progress_callback is not None and eligible:
            progress_callback(94, "执行聚类相似性分析")
        annotated = service.annotate_clusters(
            model_key, combination, eligible, classification_target=classification_target
        ) if eligible else []
        annotated_by_index = {int(record.get("cluster_index", -1)): dict(record) for record in annotated}
        records = [dict(annotated_by_index.get(int(record.get("cluster_index", -1)), record)) for record in records]
    else:
        records = [{
            **record,
            "similarity_analysis": "unavailable",
            "similarity_message": f"未找到聚类相似性资源 {model_key}/{combination}",
        } for record in records]
    if progress_callback is not None:
        progress_callback(96, "星座聚类准备完成")

    return {
        "clusters": records,
        "clusterConfig": {
            "granularity": int(granularity),
            "distanceLimit": -1.0 if np.isinf(distance_limit) else float(distance_limit),
            "distanceLabel": "∞" if np.isinf(distance_limit) else f"{int(distance_limit)}",
            "distanceSpace": "DISPLAY_VOXEL",
            "minClusterNodes": min_cluster_nodes,
            "comboKey": combination,
        },
    }

def recompute_clusters(request: ClusterRequest, registry: ModelRegistry, runtime_manager: RuntimeManager) -> dict[str, Any]:
    descriptor = registry.require(request.model_root, request.model_key)
    loader = runtime_manager.require(request.model_root, request.model_key)
    bundle = loader.get_bundle()
    payload = _cluster_payload(
        nodes=request.nodes,
        edges=request.edges,
        model_path=bundle.model_path,
        model_key=descriptor.model_key,
        classification_target=request.classification_target,
        granularity=request.granularity,
        distance_limit=request.distance_limit,
        min_cluster_nodes=request.min_cluster_nodes,
        roi_label_map=bundle.roi_label_map,
    )
    return payload


def _visualization_payload(
    loaded_case: LoadedCase,
    inference_result: Any,
    explanation_result: Any,
    granularity: int,
    distance_limit: float,
    min_cluster_nodes: int,
    max_roi_overlays: int,
    *,
    atlas_image: nib.spatialimages.SpatialImage | None = None,
    progress_callback: Callable[[int, str], None] | None = None,
) -> dict[str, Any]:
    bundle = inference_result.bundle
    atlas_image = atlas_image or _load_and_validate_atlas(loaded_case, bundle)
    graph_payload = inference_result.explain_graph_payload or {}
    edge_index_source = graph_payload.get("edge_index")
    if edge_index_source is None:
        edge_index_source = bundle.edge_index
    edge_index = np.asarray(_tensor_list(edge_index_source), dtype=int)
    serial_graph_payload = _json_value({
        key: graph_payload.get(key)
        for key in (
            "graph_encoder_type",
            "base_edge_attr",
            "effective_edge_weight",
            "attention_payload",
            "relation_payload",
        )
    })
    native = _native_overlay_payload(
        loaded_case,
        inference_result,
        explanation_result,
        max_roi_overlays,
        atlas_image=atlas_image,
        progress_callback=progress_callback,
    )
    gm = _gm_overlay_payload(loaded_case, atlas_image, native)
    edge_weight = family_edge_weights(serial_graph_payload, edge_index, native["nodes"])
    mapped_by_id = {int(node["node_index"]): node for node in native["nodes"]}
    significant_ids = set(mapped_by_id)
    edges: list[dict[str, Any]] = []
    if edge_index.ndim == 2 and edge_index.shape[0] == 2:
        for index, (source, target) in enumerate(edge_index.T):
            source_int, target_int = int(source), int(target)
            if source_int not in significant_ids or target_int not in significant_ids:
                continue
            weight = float(edge_weight[index]) if index < len(edge_weight) else 0.0
            edges.append({
                "source": source_int,
                "target": target_int,
                "weight": weight,
                "family_weight": weight,
            })
    cluster_payload = _cluster_payload(
        nodes=native["nodes"],
        edges=edges,
        model_path=bundle.model_path,
        model_key=inference_result.model_key,
        classification_target=inference_result.classification_target,
        granularity=granularity,
        distance_limit=distance_limit,
        min_cluster_nodes=min_cluster_nodes,
        roi_label_map=bundle.roi_label_map,
        subject=loaded_case.subject,
        progress_callback=progress_callback,
    )
    if progress_callback is not None:
        progress_callback(97, "整理可视化结果")
    return {
        "native": native,
        "gm": gm,
        "atlas": {"path": bundle.atlas_path, "roiLabelMap": bundle.roi_label_map},
        "edges": edges,
        **cluster_payload,
    }


PROGRESS_MESSAGES = {
    "progress_loading_model_resources": "加载模型资源",
    "progress_validating_input_data": "检查输入数据",
    "progress_preparing_tabular_features": "准备表格特征",
    "progress_sampling_voxel_nodes": "提取图像特征",
    "progress_building_model_tensors": "构建分析数据",
    "progress_running_classification": "计算预测结果",
    "progress_packaging_outputs": "整理预测结果",
    "progress_computing_tabular_attributions": "分析表格特征贡献",
    "progress_computing_tabular_attributions_count": "分析表格特征贡献",
    "progress_computing_graph_attributions": "分析图像节点贡献",
    "progress_computing_graph_attributions_count": "分析图像节点贡献",
    "progress_evaluating_significance": "评估显著性",
    "progress_aggregating_explanation_outputs": "汇总解释结果",
    "progress_preparing_visualization_payloads": "准备可视化数据",
}


def run_inference(request: InferenceRequest, registry: ModelRegistry, runtime_manager: RuntimeManager) -> dict[str, Any]:
    progress_store.clear(request.task_id)
    progress_store.update(request.task_id, 0, "准备分析")
    try:
        progress_store.update(request.task_id, 1, "读取分析配置")
        descriptor = registry.require(request.model_root, request.model_key)
        required = set(descriptor.feature_requirements)
        missing = sorted(required - set(request.features))
        if missing:
            raise ValueError("缺少模型特征: " + ", ".join(missing))
        non_numeric = [key for key in required if not isinstance(request.features.get(key), (int, float))]
        if non_numeric:
            raise ValueError("模型特征必须为数值: " + ", ".join(non_numeric))

        started = time.perf_counter()
        loader = runtime_manager.require(request.model_root, request.model_key)
        inference_service = InferenceService(loader)
        progress_store.update(request.task_id, 2, "读取 MRI、GM 图像和形变场")
        loaded_case = _loaded_case(request)
        progress_store.update(request.task_id, 6, "输入数据读取完成")

        inference_progress = build_scaled_progress_callback(
            request.task_id,
            PROGRESS_MESSAGES,
            stage_start=6,
            stage_end=24,
            local_min=5,
            local_max=75,
        )
        result = inference_service.run_case(
            loaded_case,
            classification_target=request.classification_target,
            progress_callback=inference_progress,
        )

        progress_store.update(request.task_id, 24, "加载脑区模板")
        atlas_image = _load_and_validate_atlas(loaded_case, result.bundle)
        progress_store.update(request.task_id, 30, "脑区模板检查完成")

        explanation_service = ExplanationService(repeats=request.explanation_repeats, n_steps=request.explanation_steps)
        explanation_progress = build_scaled_progress_callback(
            request.task_id,
            PROGRESS_MESSAGES,
            stage_start=30,
            stage_end=68,
            local_min=78,
            local_max=98,
        )
        explanation = explanation_service.explain(
            result,
            analysis_precision_label={16: "Low", 32: "Medium", 64: "High"}.get(
                request.explanation_repeats,
                f"{request.explanation_repeats}x{request.explanation_steps}",
            ),
            progress_callback=explanation_progress,
        )

        visualization = _visualization_payload(
            loaded_case,
            result,
            explanation,
            request.cluster_granularity,
            request.cluster_distance_limit,
            request.min_cluster_nodes,
            request.max_roi_overlays,
            atlas_image=atlas_image,
            progress_callback=lambda value, message: progress_store.update(request.task_id, value, message),
        )
        progress_store.update(request.task_id, 98, "准备最终结果")
        elapsed_ms = int((time.perf_counter() - started) * 1000)
        response = {
            "taskId": request.task_id,
            "result": {
                "subject": result.subject,
                "probability": result.probability,
                "predictedLabel": result.predicted_label,
                "classificationTarget": result.classification_target,
                "confidence": result.confidence,
                "rawLogits": result.raw_logits,
                "decisionThreshold": result.bundle.threshold,
                "modelKey": result.model_key,
                "featureFrame": result.feature_frame,
                "durationMs": elapsed_ms,
            },
            "explanation": {
                "featureColumns": list(result.bundle.feature_columns),
                "featureItems": explanation.feature_items,
                "tabAlphaDenominator": float(explanation.tab_alpha_denominator),
                "graphAlphaDenominator": float(explanation.graph_alpha_denominator),
                "tabAttributions": _tensor_list(explanation.tab_attributions),
                "tabSignificanceMask": _tensor_list(explanation.tab_significance_mask),
                "roiItems": explanation.roi_items,
                "categoryItems": explanation.category_items,
                "significantNodeCount": explanation.significant_node_count,
                "graphMeanScore": explanation.graph_mean_score,
                "analysisPrecision": explanation.analysis_precision_label,
            },
            "visualization": visualization,
        }
        progress_store.update(request.task_id, 99, "保存分析结果")
        progress_store.update(request.task_id, 100, "分析完成", finished=True)
        return response
    except Exception:
        current = int(progress_store.get(request.task_id or 0).get("progress", 0)) if request.task_id is not None else 0
        progress_store.update(request.task_id, current, "分析失败", finished=True)
        raise

