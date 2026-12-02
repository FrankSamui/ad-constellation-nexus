from __future__ import annotations

from dataclasses import asdict, dataclass
from threading import RLock
from time import time
from typing import Any, Mapping


@dataclass
class ProgressState:
    task_id: int
    progress: int = 0
    message: str = "准备分析"
    updated_at: float = 0.0
    finished: bool = False


class ProgressStore:
    def __init__(self) -> None:
        self._lock = RLock()
        self._states: dict[int, ProgressState] = {}

    def update(self, task_id: int | None, progress: int, message: str, *, finished: bool = False) -> None:
        if task_id is None:
            return
        task_key = int(task_id)
        incoming = max(0, min(100, int(progress)))
        with self._lock:
            previous = self._states.get(task_key)
            effective = incoming if previous is None else max(previous.progress, incoming)
            if previous is not None and incoming < previous.progress:
                effective_message = previous.message
            else:
                effective_message = str(message or (previous.message if previous is not None else "正在分析"))
            state = ProgressState(
                task_id=task_key,
                progress=effective,
                message=effective_message,
                updated_at=time(),
                finished=bool(finished or (previous.finished if previous is not None else False)),
            )
            self._states[task_key] = state
            self._purge_locked()

    def get(self, task_id: int) -> dict:
        with self._lock:
            state = self._states.get(int(task_id))
            return asdict(state) if state is not None else {
                "task_id": int(task_id), "progress": 0, "message": "等待分析", "updated_at": 0.0, "finished": False,
            }

    def clear(self, task_id: int | None) -> None:
        if task_id is None:
            return
        with self._lock:
            self._states.pop(int(task_id), None)

    def _purge_locked(self) -> None:
        cutoff = time() - 24 * 3600
        expired = [key for key, value in self._states.items() if value.updated_at < cutoff]
        for key in expired:
            self._states.pop(key, None)


progress_store = ProgressStore()


def _progress_message(key: str, details: Mapping[str, Any], messages: Mapping[str, str]) -> str:
    message = messages.get(str(key), str(key).replace("_", " "))
    done = details.get("done", details.get("current"))
    total = details.get("total")
    if done is not None and total is not None:
        message = f"{message}（{done}/{total}）"
    return message


def build_progress_callback(task_id: int | None, messages: Mapping[str, str]):
    def report(value: int, key: str, details: Mapping[str, Any] | None = None, **kwargs: Any) -> None:
        metadata: dict[str, Any] = {}
        if isinstance(details, Mapping):
            metadata.update(details)
        metadata.update(kwargs)
        progress_store.update(task_id, value, _progress_message(str(key), metadata, messages))

    return report


def build_scaled_progress_callback(
    task_id: int | None,
    messages: Mapping[str, str],
    *,
    stage_start: int,
    stage_end: int,
    local_min: int,
    local_max: int,
):
    lower = float(local_min)
    upper = float(local_max)

    def report(value: int, key: str, details: Mapping[str, Any] | None = None, **kwargs: Any) -> None:
        metadata: dict[str, Any] = {}
        if isinstance(details, Mapping):
            metadata.update(details)
        metadata.update(kwargs)
        current = float(value)
        if upper <= lower:
            scaled = int(stage_end)
        else:
            ratio = min(max((current - lower) / (upper - lower), 0.0), 1.0)
            scaled = int(round(float(stage_start) + ratio * (float(stage_end) - float(stage_start))))
        progress_store.update(task_id, scaled, _progress_message(str(key), metadata, messages))

    return report
