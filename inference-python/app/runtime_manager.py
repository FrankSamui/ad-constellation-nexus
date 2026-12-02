from __future__ import annotations

import sys
import threading
from pathlib import Path

CORE_ROOT = Path(__file__).resolve().parents[1] / "adnc_core"
if str(CORE_ROOT) not in sys.path:
    sys.path.insert(0, str(CORE_ROOT))

from model_runtime.runtime_bundle import RuntimeBundleLoader

from .model_registry import ModelDescriptor, ModelRegistry


class RuntimeManager:
    """Preload and retain validated model runtimes for all discovered models."""

    def __init__(self, registry: ModelRegistry) -> None:
        self.registry = registry
        self._loaders: dict[tuple[str, str], RuntimeBundleLoader] = {}
        self._errors: dict[tuple[str, str], str] = {}
        self._lock = threading.RLock()

    @staticmethod
    def _key(model_root: str, model_key: str) -> tuple[str, str]:
        return str(model_root), str(model_key)

    def refresh(self) -> None:
        descriptors = self.registry.discover()
        discovered_keys = {self._key(item.model_root, item.model_key) for item in descriptors}
        with self._lock:
            for key in list(self._loaders):
                if key not in discovered_keys:
                    self._loaders.pop(key, None)
            for key in list(self._errors):
                if key not in discovered_keys:
                    self._errors.pop(key, None)
            for descriptor in descriptors:
                key = self._key(descriptor.model_root, descriptor.model_key)
                if key in self._loaders:
                    continue
                try:
                    loader = RuntimeBundleLoader(
                        str(self.registry.root_path(descriptor.model_root)),
                        descriptor.model_key,
                    )
                    loader.get_bundle()
                    self._loaders[key] = loader
                    self._errors.pop(key, None)
                except Exception as exc:
                    self._loaders.pop(key, None)
                    self._errors[key] = str(exc)

    def require(self, model_root: str, model_key: str) -> RuntimeBundleLoader:
        key = self._key(model_root, model_key)
        with self._lock:
            loader = self._loaders.get(key)
        if loader is None:
            self.refresh()
            with self._lock:
                loader = self._loaders.get(key)
                error = self._errors.get(key)
            if loader is None:
                detail = error or "模型未被发现"
                raise RuntimeError(f"模型运行时不可用: {model_root}/{model_key}: {detail}")
        return loader

    def ready_descriptors(self) -> list[ModelDescriptor]:
        self.refresh()
        with self._lock:
            ready = set(self._loaders)
        return [
            descriptor
            for descriptor in self.registry.discover()
            if self._key(descriptor.model_root, descriptor.model_key) in ready
        ]

    def diagnostics(self) -> dict:
        with self._lock:
            errors = {
                f"{model_root}:{model_key}": message
                for (model_root, model_key), message in self._errors.items()
            }
            loaded = [f"{model_root}:{model_key}" for model_root, model_key in self._loaders]
        return {
            "loadedCount": len(loaded),
            "loadedModels": sorted(loaded),
            "loadErrors": errors,
        }
