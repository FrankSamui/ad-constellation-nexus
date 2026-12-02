from __future__ import annotations

import json
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

from adnc_core.utils.classification_targets import normalize_classification_target

REQUIRED_FILES = {
    "best_model.pt",
    "model_config.json",
    "feature_columns.json",
    "tab_scaler.pkl",
    "voxel_scaler.pkl",
    "node_coords.npy",
    "node_roi_ids.npy",
    "edge_index.pt",
    "edge_attr.pt",
    "decision_threshold.json",
    "roi_feature_map.json",
    "roi_label_map.json",
    "rlpba40.nii",
}


@dataclass(frozen=True)
class ModelDescriptor:
    code: str
    name: str
    version: str
    model_root: str
    model_key: str
    prediction_target: str
    feature_requirements: list[str]
    expected_nii_shape: list[int]
    decision_threshold: float
    description: str

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


class ModelRegistry:
    def __init__(self, models_root: Path) -> None:
        self.models_root = models_root.resolve()
        self._errors: dict[str, str] = {}

    @staticmethod
    def _read_json(path: Path) -> dict[str, Any]:
        payload = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(payload, dict):
            raise ValueError(f"JSON 文件必须包含对象: {path}")
        return payload

    @staticmethod
    def _default_target(folder_name: str) -> str:
        known = {"pmci_smci": "pMCI/sMCI", "ad_mci": "AD/MCI", "ad_mci_csf": "AD/MCI"}
        return known.get(folder_name.casefold(), folder_name.replace("_", "/"))

    @staticmethod
    def _feature_columns(payload: dict[str, Any], path: Path) -> list[str]:
        values = payload.get("feature_columns")
        if not isinstance(values, list) or not values:
            raise ValueError(f"feature_columns.json 缺少非空 feature_columns: {path}")
        result = [str(value).strip() for value in values]
        if any(not value for value in result):
            raise ValueError(f"feature_columns.json 包含空字段名: {path}")
        return result

    @staticmethod
    def _expected_shape(payload: dict[str, Any], path: Path) -> list[int]:
        values = payload.get("expected_nii_shape")
        if not isinstance(values, (list, tuple)) or len(values) != 3:
            raise ValueError(f"model_config.json 缺少三维 expected_nii_shape: {path}")
        shape = [int(value) for value in values]
        if any(value <= 0 for value in shape):
            raise ValueError(f"expected_nii_shape 必须为正整数: {path}")
        return shape

    def discover(self) -> list[ModelDescriptor]:
        descriptors: list[ModelDescriptor] = []
        errors: dict[str, str] = {}
        if not self.models_root.is_dir():
            self._errors = errors
            return descriptors
        for root in sorted(item for item in self.models_root.iterdir() if item.is_dir()):
            classifier_root = root / "classifier"
            cluster_root = root / "cluster_similarity"
            if not classifier_root.is_dir() or not cluster_root.is_dir():
                errors[root.name] = "缺少 classifier 或 cluster_similarity 目录"
                continue
            try:
                manifest = self._read_json(root / "manifest.json") if (root / "manifest.json").exists() else {}
            except Exception as exc:
                errors[root.name] = str(exc)
                continue
            try:
                prediction_target = normalize_classification_target(
                    manifest.get("prediction_target") or self._default_target(root.name)
                )
            except ValueError as exc:
                errors[root.name] = str(exc)
                continue
            manifest_name = str(manifest.get("name") or "").strip()
            if manifest_name:
                try:
                    root_name = prediction_target if normalize_classification_target(manifest_name) == prediction_target else manifest_name
                except ValueError:
                    root_name = manifest_name
            else:
                root_name = prediction_target
            root_version = str(manifest.get("version") or "1.0")
            description = str(manifest.get("description") or "")
            for model_dir in sorted(item for item in classifier_root.iterdir() if item.is_dir()):
                identity = f"{root.name}:{model_dir.name}"
                try:
                    available = {item.name for item in model_dir.iterdir()}
                    missing = sorted(REQUIRED_FILES - available)
                    if missing:
                        raise FileNotFoundError("缺少文件: " + ", ".join(missing))
                    feature_payload = self._read_json(model_dir / "feature_columns.json")
                    config = self._read_json(model_dir / "model_config.json")
                    threshold_payload = self._read_json(model_dir / "decision_threshold.json")
                    threshold = float(threshold_payload.get("threshold"))
                    if not 0.0 < threshold < 1.0:
                        raise ValueError("决策阈值必须位于 (0,1)")
                    descriptors.append(
                        ModelDescriptor(
                            code=identity,
                            name=f"{root_name} - {model_dir.name}",
                            version=str(config.get("model_version") or root_version),
                            model_root=root.name,
                            model_key=model_dir.name,
                            prediction_target=prediction_target,
                            feature_requirements=self._feature_columns(feature_payload, model_dir),
                            expected_nii_shape=self._expected_shape(config, model_dir),
                            decision_threshold=threshold,
                            description=description,
                        )
                    )
                except Exception as exc:
                    errors[identity] = str(exc)
        self._errors = errors
        return descriptors

    def diagnostics(self) -> dict[str, str]:
        return dict(self._errors)

    def require(self, model_root: str, model_key: str) -> ModelDescriptor:
        for descriptor in self.discover():
            if descriptor.model_root == model_root and descriptor.model_key == model_key:
                return descriptor
        detail = self._errors.get(f"{model_root}:{model_key}")
        suffix = f": {detail}" if detail else ""
        raise FileNotFoundError(f"模型不存在或资源不完整: {model_root}/{model_key}{suffix}")

    def root_path(self, model_root: str) -> Path:
        path = (self.models_root / model_root).resolve()
        if not path.is_relative_to(self.models_root):
            raise ValueError("模型路径非法")
        return path
