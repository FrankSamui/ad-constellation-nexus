from __future__ import annotations

import base64
import gzip
import io
from pathlib import Path
from typing import Any

import nibabel as nib
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from pydantic import BaseModel, Field


class ReportRenderRequest(BaseModel):
    original_path: str
    visualization: dict[str, Any]
    width: int = Field(default=1200, ge=640, le=2400)
    height: int = Field(default=900, ge=480, le=1800)


def _safe_original_path(value: str) -> Path:
    path = Path(value).expanduser().resolve()
    if not path.is_file():
        raise FileNotFoundError(f"原始 MRI 文件不存在: {path}")
    return path


def _normalize_volume(array: np.ndarray) -> np.ndarray:
    values = np.asarray(array, dtype=np.float32)
    finite = values[np.isfinite(values)]
    effective = finite[finite != 0]
    sample = effective if effective.size else finite
    if sample.size == 0:
        return np.zeros(values.shape, dtype=np.uint8)
    lower, upper = np.percentile(sample, [1.0, 99.0])
    if not np.isfinite(lower) or not np.isfinite(upper) or upper <= lower:
        lower = float(np.min(sample))
        upper = float(np.max(sample))
    if upper <= lower:
        return np.zeros(values.shape, dtype=np.uint8)
    normalized = (np.clip(values, lower, upper) - lower) / (upper - lower)
    return np.rint(np.clip(normalized, 0.0, 1.0) * 255.0).astype(np.uint8)


_REPORT_CONTRAST = 40.0
_REPORT_OPACITY_POINTS = np.asarray((
    (0.0, 0.0),
    (50.0, 0.0),
    (95.0, 0.008),
    (145.0, 0.035),
    (205.0, 0.09),
    (255.0, 0.16),
), dtype=np.float32)


def _contrast_lut(contrast: float = _REPORT_CONTRAST) -> np.ndarray:
    value = float(max(-100.0, min(100.0, contrast)))
    factor = (259.0 * (value + 255.0)) / (255.0 * (259.0 - value))
    source = np.arange(256, dtype=np.float32)
    return np.rint(np.clip(factor * (source - 128.0) + 128.0, 0.0, 255.0)).astype(np.uint8)


def _volume_projection(
    volume: np.ndarray,
    axis: int,
    spacing: tuple[float, float, float],
) -> np.ndarray:
    """Render one orthographic volume view with calibrated alpha compositing.

    A maximum-intensity projection turns most MRI rays into white pixels and does
    not resemble the predecessor's shaded volume actor.  This renderer follows
    the same grayscale transfer-function shape while compositing samples from
    the camera toward the volume.  A depth-derived headlight adds restrained
    surface relief without requiring an active VTK or browser scene.
    """
    source = np.asarray(volume, dtype=np.uint8)
    view = np.moveaxis(source, int(axis), 0)[::-1]
    contrast_lut = _contrast_lut()
    opacity_lut = np.interp(
        np.arange(256, dtype=np.float32),
        _REPORT_OPACITY_POINTS[:, 0],
        _REPORT_OPACITY_POINTS[:, 1],
    )
    safe_spacing = tuple(float(value) if np.isfinite(value) and value > 0 else 1.0 for value in spacing)
    reference_spacing = max(1e-6, min(safe_spacing))
    depth_ratio = safe_spacing[int(axis)] / reference_spacing
    opacity_lut = 1.0 - np.power(1.0 - np.clip(opacity_lut * 0.72, 0.0, 0.98), depth_ratio)

    plane_shape = view.shape[1:]
    accumulated = np.zeros(plane_shape, dtype=np.float32)
    transmittance = np.ones(plane_shape, dtype=np.float32)
    weighted_depth = np.zeros(plane_shape, dtype=np.float32)
    accumulated_weight = np.zeros(plane_shape, dtype=np.float32)

    for depth_index in range(view.shape[0]):
        current = contrast_lut[view[depth_index]]
        alpha = opacity_lut[current]
        weight = transmittance * alpha
        accumulated += weight * (current.astype(np.float32) / 255.0)
        weighted_depth += weight * float(depth_index)
        accumulated_weight += weight
        transmittance *= 1.0 - alpha
        if depth_index > 8 and float(np.max(transmittance)) < 0.002:
            break

    opacity = 1.0 - transmittance
    depth_map = np.zeros(plane_shape, dtype=np.float32)
    visible = accumulated_weight > 1e-5
    depth_map[visible] = weighted_depth[visible] / accumulated_weight[visible]
    if np.any(visible):
        fill_depth = float(np.max(depth_map[visible]))
        depth_for_gradient = np.where(visible, depth_map, fill_depth)
        gradient_y, gradient_x = np.gradient(depth_for_gradient)
        normal_x = -gradient_x * 0.18
        normal_y = -gradient_y * 0.18
        normal_z = np.ones(plane_shape, dtype=np.float32)
        normal_length = np.sqrt(normal_x * normal_x + normal_y * normal_y + normal_z * normal_z)
        light = np.asarray((-0.32, -0.24, 0.916), dtype=np.float32)
        light /= np.linalg.norm(light)
        diffuse = np.clip(
            (normal_x * light[0] + normal_y * light[1] + normal_z * light[2]) / normal_length,
            0.0,
            1.0,
        )
        shade = 0.42 + 0.58 * diffuse
    else:
        shade = np.ones(plane_shape, dtype=np.float32)

    rendered = np.clip(accumulated * shade * (0.86 + 0.14 * opacity), 0.0, 1.0)
    projected = np.rint(rendered * 255.0).astype(np.uint8)
    return np.flipud(projected.T)


def _image_spacing(image: Any) -> tuple[float, float, float]:
    try:
        zooms = tuple(float(value) for value in image.header.get_zooms()[:3])
    except Exception:
        zooms = ()
    if len(zooms) != 3 or any(not np.isfinite(value) or value <= 0 for value in zooms):
        try:
            affine = np.asarray(image.affine, dtype=np.float64)
            zooms = tuple(float(value) for value in np.sqrt(np.sum(affine[:3, :3] ** 2, axis=0)))
        except Exception:
            zooms = (1.0, 1.0, 1.0)
    return tuple(value if np.isfinite(value) and value > 0 else 1.0 for value in zooms)

def _decode_display_mask(
    mask_payload: dict[str, Any],
    display_shape: tuple[int, int, int],
) -> tuple[np.ndarray, tuple[int, int, int]] | None:
    data = str(mask_payload.get("data") or "")
    shape = tuple(int(value) for value in mask_payload.get("shape", [])[:3])
    origin = tuple(int(value) for value in mask_payload.get("originIndex", [])[:3])
    if not data or len(shape) != 3 or len(origin) != 3 or any(value <= 0 for value in shape):
        return None
    raw = gzip.decompress(base64.b64decode(data))
    cropped = np.frombuffer(raw, dtype=np.uint8)
    if cropped.size != int(np.prod(shape)):
        return None
    cropped = cropped.reshape(shape, order="F") > 0
    source_slices = []
    clipped_origin = []
    for axis in range(3):
        start = max(0, origin[axis])
        stop = min(display_shape[axis], origin[axis] + shape[axis])
        if stop <= start:
            return None
        clipped_origin.append(start)
        source_slices.append(slice(start - origin[axis], stop - origin[axis]))
    clipped = cropped[tuple(source_slices)]
    return clipped, tuple(clipped_origin)

def _decode_label_volume(native_payload: dict[str, Any], display_shape: tuple[int, int, int]) -> np.ndarray | None:
    volume_payload = native_payload.get("roiLabelVolume") or {}
    data = str(volume_payload.get("data") or "")
    source_shape = tuple(int(value) for value in native_payload.get("shape", [])[:3])
    if not data or len(source_shape) != 3:
        return None
    raw = gzip.decompress(base64.b64decode(data))
    values = np.frombuffer(raw, dtype="<u2")
    if values.size != int(np.prod(source_shape)):
        return None
    raw_volume = values.reshape(source_shape, order="F")
    orientation = np.asarray(native_payload.get("orientation", []), dtype=np.float64)
    if orientation.shape == (3, 2):
        display = nib.orientations.apply_orientation(raw_volume, orientation)
    else:
        display = raw_volume
    if tuple(display.shape[:3]) != display_shape:
        return None
    return np.asarray(display, dtype=np.uint16)


def _roi_masks(
    native_payload: dict[str, Any],
    display_shape: tuple[int, int, int],
) -> list[tuple[np.ndarray, tuple[int, int, int], float]]:
    labels = list((native_payload.get("roiLabelVolume") or {}).get("labels") or [])
    decoded_label_volume: np.ndarray | None = None
    result: list[tuple[np.ndarray, tuple[int, int, int], float]] = []
    for item in labels:
        score = float(item.get("scoreAlpha", item.get("score_alpha", 0.0)) or 0.0)
        decoded = _decode_display_mask(item.get("displayMask") or {}, display_shape)
        if decoded is None:
            if decoded_label_volume is None:
                decoded_label_volume = _decode_label_volume(native_payload, display_shape)
            overlay_label = int(item.get("overlayLabel", 0) or 0)
            if decoded_label_volume is not None and overlay_label > 0:
                coords = np.argwhere(decoded_label_volume == overlay_label)
                if coords.size:
                    minimum = coords.min(axis=0).astype(np.int64)
                    maximum = coords.max(axis=0).astype(np.int64) + 1
                    slices = tuple(slice(int(minimum[axis]), int(maximum[axis])) for axis in range(3))
                    decoded = (decoded_label_volume[slices] == overlay_label, tuple(int(value) for value in minimum))
        if decoded is not None and np.any(decoded[0]):
            result.append((decoded[0], decoded[1], max(-1.0, min(1.0, score))))
    return result

def _cluster_color(cluster: dict[str, Any]) -> tuple[int, int, int]:
    score = float(cluster.get("score_alpha", 0.0) or 0.0)
    return (226, 67, 58) if score >= 0 else (54, 119, 213)


def _cluster_coords(cluster: dict[str, Any], display_shape: tuple[int, int, int]) -> np.ndarray:
    flat_indices: list[np.ndarray] = []
    for node in cluster.get("nodes") or []:
        payload = node.get("display_voxel_set") or {}
        flat = np.asarray(payload.get("flat_index") or [], dtype=np.int64).reshape(-1)
        shape = tuple(int(value) for value in (payload.get("shape") or [])[:3])
        if flat.size and shape == display_shape:
            flat_indices.append(flat)
    if flat_indices:
        flat = np.unique(np.concatenate(flat_indices))
        valid = (flat >= 0) & (flat < int(np.prod(display_shape)))
        flat = flat[valid]
        if flat.size:
            return np.column_stack(np.unravel_index(flat, display_shape)).astype(np.int64)
    points = []
    for node in cluster.get("nodes") or []:
        coord = node.get("display_coord") or node.get("coord")
        if isinstance(coord, (list, tuple)) and len(coord) >= 3:
            points.append([int(round(float(coord[index]))) for index in range(3)])
    return np.asarray(points, dtype=np.int64).reshape(-1, 3) if points else np.zeros((0, 3), dtype=np.int64)


def _view_plane_geometry(
    display_shape: tuple[int, int, int],
    spacing: tuple[float, float, float],
    axis: int,
) -> tuple[int, int, float, float]:
    if axis == 2:
        plane_width, plane_height = display_shape[0], display_shape[1]
        physical_width = plane_width * spacing[0]
        physical_height = plane_height * spacing[1]
    elif axis == 1:
        plane_width, plane_height = display_shape[0], display_shape[2]
        physical_width = plane_width * spacing[0]
        physical_height = plane_height * spacing[2]
    else:
        plane_width, plane_height = display_shape[1], display_shape[2]
        physical_width = plane_width * spacing[1]
        physical_height = plane_height * spacing[2]
    return plane_width, plane_height, float(physical_width), float(physical_height)


def _mask_projection(
    mask: np.ndarray,
    origin: tuple[int, int, int],
    display_shape: tuple[int, int, int],
    axis: int,
) -> np.ndarray:
    if axis == 2:
        plane = np.zeros((display_shape[0], display_shape[1]), dtype=bool)
        local = np.any(mask, axis=2)
        plane[origin[0]:origin[0] + local.shape[0], origin[1]:origin[1] + local.shape[1]] |= local
    elif axis == 1:
        plane = np.zeros((display_shape[0], display_shape[2]), dtype=bool)
        local = np.any(mask, axis=1)
        plane[origin[0]:origin[0] + local.shape[0], origin[2]:origin[2] + local.shape[1]] |= local
    else:
        plane = np.zeros((display_shape[1], display_shape[2]), dtype=bool)
        local = np.any(mask, axis=0)
        plane[origin[1]:origin[1] + local.shape[0], origin[2]:origin[2] + local.shape[1]] |= local
    return np.flipud(plane.T)

def _coords_projection_mask(
    coords: np.ndarray,
    display_shape: tuple[int, int, int],
    axis: int,
) -> np.ndarray:
    if axis == 2:
        plane = np.zeros((display_shape[0], display_shape[1]), dtype=bool)
        valid = (coords[:, 0] >= 0) & (coords[:, 0] < display_shape[0]) & (coords[:, 1] >= 0) & (coords[:, 1] < display_shape[1])
        plane[coords[valid, 0], coords[valid, 1]] = True
    elif axis == 1:
        plane = np.zeros((display_shape[0], display_shape[2]), dtype=bool)
        valid = (coords[:, 0] >= 0) & (coords[:, 0] < display_shape[0]) & (coords[:, 2] >= 0) & (coords[:, 2] < display_shape[2])
        plane[coords[valid, 0], coords[valid, 2]] = True
    else:
        plane = np.zeros((display_shape[1], display_shape[2]), dtype=bool)
        valid = (coords[:, 1] >= 0) & (coords[:, 1] < display_shape[1]) & (coords[:, 2] >= 0) & (coords[:, 2] < display_shape[2])
        plane[coords[valid, 1], coords[valid, 2]] = True
    return np.flipud(plane.T)


def _point_to_plane(coord: np.ndarray, display_shape: tuple[int, int, int], axis: int) -> tuple[float, float]:
    x, y, z = (float(coord[index]) for index in range(3))
    if axis == 2:
        return x, (display_shape[1] - 1) - y
    if axis == 1:
        return x, (display_shape[2] - 1) - z
    return y, (display_shape[2] - 1) - z


def _fit_rect(source_width: float, source_height: float, target_width: int, target_height: int) -> tuple[int, int, int, int]:
    scale = min(target_width / max(float(source_width), 1e-6), target_height / max(float(source_height), 1e-6))
    width = max(1, int(round(float(source_width) * scale)))
    height = max(1, int(round(float(source_height) * scale)))
    left = (target_width - width) // 2
    top = (target_height - height) // 2
    return left, top, width, height


def _font(size: int) -> ImageFont.ImageFont:
    candidates = (
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    )
    for candidate in candidates:
        if Path(candidate).is_file():
            try:
                return ImageFont.truetype(candidate, size=size)
            except Exception:
                continue
    return ImageFont.load_default()


def _render_view(
    volume: np.ndarray,
    roi_masks: list[tuple[np.ndarray, tuple[int, int, int], float]],
    cluster_layers: list[tuple[dict[str, Any], np.ndarray]],
    axis: int,
    title: str,
    width: int,
    height: int,
    spacing: tuple[float, float, float] = (1.0, 1.0, 1.0),
) -> str:
    display_shape = tuple(int(value) for value in volume.shape[:3])
    plane_width, plane_height, physical_width, physical_height = _view_plane_geometry(display_shape, spacing, axis)
    projection = _volume_projection(volume, axis, spacing)
    canvas = Image.new("RGB", (width, height), (8, 15, 22))
    title_height = 58
    footer_height = 28
    left, top, draw_width, draw_height = _fit_rect(
        physical_width, physical_height, width - 34, height - title_height - footer_height - 20,
    )
    top += title_height
    base = Image.fromarray(projection, mode="L").convert("RGB").resize((draw_width, draw_height), Image.Resampling.BILINEAR)
    canvas.paste(base, (left, top))

    roi_maximum = max((abs(value) for _, _, value in roi_masks), default=0.02)
    for mask, origin, score in roi_masks:
        plane_mask = _mask_projection(mask, origin, display_shape, axis)
        mask_image = Image.fromarray((plane_mask * 255).astype(np.uint8), mode="L").resize(
            (draw_width, draw_height), Image.Resampling.NEAREST,
        )
        color = (219, 65, 55) if score >= 0 else (52, 111, 205)
        magnitude = min(1.0, abs(score) / max(0.02, roi_maximum))
        alpha = int(round(48 + 82 * magnitude))
        overlay = Image.new("RGBA", (draw_width, draw_height), (*color, 0))
        overlay.putalpha(mask_image.point(lambda value: alpha if value else 0))
        canvas.paste(overlay, (left, top), overlay)

    draw = ImageDraw.Draw(canvas, "RGBA")
    scale_x = draw_width / max(plane_width, 1)
    scale_y = draw_height / max(plane_height, 1)
    primitive_scale = max(0.5, min(scale_x, scale_y))
    for cluster, coords in cluster_layers:
        if coords.size == 0:
            continue
        color = _cluster_color(cluster)
        support_mask = _coords_projection_mask(coords, display_shape, axis)
        support_image = Image.fromarray((support_mask * 255).astype(np.uint8), mode="L").resize(
            (draw_width, draw_height), Image.Resampling.NEAREST,
        )
        support_overlay = Image.new("RGBA", (draw_width, draw_height), (*color, 0))
        support_overlay.putalpha(support_image.point(lambda value: 112 if value else 0))
        canvas.paste(support_overlay, (left, top), support_overlay)
        draw = ImageDraw.Draw(canvas, "RGBA")

        node_by_id: dict[int, tuple[float, float]] = {}
        for node in cluster.get("nodes") or []:
            coord = node.get("display_coord") or node.get("coord")
            if not isinstance(coord, (list, tuple)) or len(coord) < 3:
                continue
            u, v = _point_to_plane(np.asarray(coord, dtype=np.float64), display_shape, axis)
            point = (left + (u + 0.5) * scale_x, top + (v + 0.5) * scale_y)
            node_by_id[int(node.get("node_index", len(node_by_id)))] = point
        edge_width = max(1, int(round(primitive_scale)))
        for edge in cluster.get("edges") or []:
            source = node_by_id.get(int(edge.get("src", edge.get("source", -1))))
            target = node_by_id.get(int(edge.get("dst", edge.get("target", -1))))
            if source and target:
                draw.line((source, target), fill=(*color, 190), width=edge_width)
        for point in node_by_id.values():
            radius = max(2.0, min(7.0, 2.4 * primitive_scale))
            draw.ellipse((point[0] - radius, point[1] - radius, point[0] + radius, point[1] + radius), fill=(*color, 238))

    draw.rectangle((left, top, left + draw_width, top + draw_height), outline=(120, 141, 158, 210), width=1)
    draw.text((20, 16), title, font=_font(26), fill=(235, 241, 246, 255))
    draw.text((20, height - 22), "AD Constellation | Server-side report rendering", font=_font(13), fill=(135, 154, 170, 255))

    buffer = io.BytesIO()
    canvas.save(buffer, format="PNG", optimize=True)
    return "data:image/png;base64," + base64.b64encode(buffer.getvalue()).decode("ascii")

def render_report_views(request: ReportRenderRequest) -> dict[str, str]:
    original_path = _safe_original_path(request.original_path)
    image = nib.as_closest_canonical(nib.load(str(original_path)))
    spacing = _image_spacing(image)
    array = image.get_fdata(dtype=np.float32, caching="unchanged")
    if array.ndim != 3:
        raise ValueError(f"报告渲染只支持三维 MRI，当前维度为 {array.ndim}")
    volume = _normalize_volume(array)
    del array
    visualization = request.visualization or {}
    native_payload = visualization.get("native") or {}
    clusters = list(visualization.get("clusters") or [])
    display_shape = tuple(int(value) for value in volume.shape[:3])
    roi_masks = _roi_masks(native_payload, display_shape)
    cluster_layers = [(cluster, _cluster_coords(cluster, display_shape)) for cluster in clusters]
    return {
        "axialScreenshot": _render_view(volume, roi_masks, cluster_layers, 2, "Axial", request.width, request.height, spacing),
        "coronalScreenshot": _render_view(volume, roi_masks, cluster_layers, 1, "Coronal", request.width, request.height, spacing),
        "sagittalScreenshot": _render_view(volume, roi_masks, cluster_layers, 0, "Sagittal", request.width, request.height, spacing),
    }
