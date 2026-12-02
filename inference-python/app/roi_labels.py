from __future__ import annotations

from typing import Any


def normalize_roi_label_map(roi_label_map: object) -> dict[int, str]:
    """Normalize the metadata-bearing ROI label structures used by the predecessor application."""
    normalized: dict[int, str] = {}
    if isinstance(roi_label_map, dict):
        labels = roi_label_map.get("labels")
        if isinstance(labels, list):
            for item in labels:
                if not isinstance(item, dict):
                    continue
                roi_id = item.get("roi_id")
                roi_name = item.get("roi_name") or item.get("label") or item.get("name")
                try:
                    roi_int = int(roi_id)
                except Exception:
                    continue
                if roi_name not in {None, ""}:
                    normalized[roi_int] = str(roi_name)
            return normalized
        for key, value in roi_label_map.items():
            if isinstance(value, dict):
                roi_id = value.get("roi_id", key)
                roi_name = value.get("roi_name") or value.get("label") or value.get("name")
            else:
                roi_id = key
                roi_name = value
            try:
                roi_int = int(roi_id)
            except Exception:
                continue
            if roi_name not in {None, ""}:
                normalized[roi_int] = str(roi_name)
    elif isinstance(roi_label_map, list):
        for item in roi_label_map:
            if not isinstance(item, dict):
                continue
            roi_id = item.get("roi_id")
            roi_name = item.get("roi_name") or item.get("label") or item.get("name")
            try:
                roi_int = int(roi_id)
            except Exception:
                continue
            if roi_name not in {None, ""}:
                normalized[roi_int] = str(roi_name)
    return normalized
