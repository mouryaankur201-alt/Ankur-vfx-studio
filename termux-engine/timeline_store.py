"""Atomic timeline.json store with diff computation and live broadcast hooks."""

from __future__ import annotations

import asyncio
import json
import os
import threading
from pathlib import Path
from typing import Any, Callable

from config import PROJECTS_DIR, ensure_project_dirs, get_project_dir
from timeline_schema import TimelineProject

BroadcastFn = Callable[[dict[str, Any]], None]

_LOCK = threading.RLock()
_SUBSCRIBERS: list[BroadcastFn] = []
_EVENT_LOOP: asyncio.AbstractEventLoop | None = None


def timeline_lock() -> threading.RLock:
    """Return the shared reentrant lock to serialize read-modify-write timeline edits."""
    return _LOCK


def attach_event_loop(loop: asyncio.AbstractEventLoop) -> None:
    """Attach the FastAPI asyncio event loop for thread-safe WS broadcasting."""
    global _EVENT_LOOP
    _EVENT_LOOP = loop


def register_broadcast_hook(fn: BroadcastFn) -> None:
    """Register a synchronous callback invoked after timeline mutations."""
    with _LOCK:
        if fn not in _SUBSCRIBERS:
            _SUBSCRIBERS.append(fn)


def unregister_broadcast_hook(fn: BroadcastFn) -> None:
    with _LOCK:
        if fn in _SUBSCRIBERS:
            _SUBSCRIBERS.remove(fn)


def emit_event(payload: dict[str, Any]) -> None:
    """Emit a live event to all registered WebSocket broadcast hooks."""
    with _LOCK:
        hooks = list(_SUBSCRIBERS)
    for hook in hooks:
        try:
            hook(payload)
        except Exception:
            # Never crash a media tool due to a disconnected UI client.
            pass


def timeline_path(project_id: str) -> Path:
    return get_project_dir(project_id) / "timeline.json"


def list_projects() -> list[dict[str, Any]]:
    """List all projects containing a valid timeline.json."""
    if not PROJECTS_DIR.is_dir():
        return []
    items: list[dict[str, Any]] = []
    for entry in sorted(PROJECTS_DIR.iterdir()):
        tpath = entry / "timeline.json"
        if not entry.is_dir() or not tpath.is_file():
            continue
        try:
            proj = load_timeline(entry.name)
            items.append(
                {
                    "project_id": proj.project_id,
                    "name": proj.name,
                    "fps": proj.fps,
                    "duration_sec": proj.duration_sec,
                    "updated_at": proj.updated_at,
                    "last_export_path": proj.last_export_path,
                    "counts": {
                        "video": len(proj.tracks.video),
                        "vfx": len(proj.tracks.vfx),
                        "motion_graphics": len(proj.tracks.motion_graphics),
                        "audio": len(proj.tracks.audio),
                        "beats": len(proj.beat_markers),
                    },
                }
            )
        except Exception as exc:
            items.append(
                {
                    "project_id": entry.name,
                    "name": entry.name,
                    "error": str(exc),
                }
            )
    return items


def load_timeline(project_id: str) -> TimelineProject:
    path = timeline_path(project_id)
    if not path.is_file():
        raise FileNotFoundError(f"Project {project_id!r} not found at {path}")
    with _LOCK:
        raw = json.loads(path.read_text(encoding="utf-8"))
    return TimelineProject.model_validate(raw)


def _compute_track_diff(
    before: list[dict[str, Any]], after: list[dict[str, Any]]
) -> dict[str, list[Any]]:
    b_map = {item["id"]: item for item in before if "id" in item}
    a_map = {item["id"]: item for item in after if "id" in item}
    added = [a_map[k] for k in a_map if k not in b_map]
    removed = [k for k in b_map if k not in a_map]
    updated = [
        a_map[k] for k in a_map if k in b_map and a_map[k] != b_map[k]
    ]
    return {"added": added, "removed": removed, "updated": updated}


def compute_diff(
    old_doc: dict[str, Any] | None, new_doc: dict[str, Any]
) -> dict[str, Any]:
    """Compute a concise structural diff between two timeline.json snapshots."""
    if old_doc is None:
        return {"type": "created", "tracks": new_doc.get("tracks", {})}

    diff_tracks: dict[str, Any] = {}
    old_tracks = old_doc.get("tracks", {})
    new_tracks = new_doc.get("tracks", {})
    for track_name in ("video", "vfx", "motion_graphics", "audio"):
        delta = _compute_track_diff(
            old_tracks.get(track_name, []),
            new_tracks.get(track_name, []),
        )
        if delta["added"] or delta["removed"] or delta["updated"]:
            diff_tracks[track_name] = delta

    diff: dict[str, Any] = {"type": "patch", "tracks": diff_tracks}
    if old_doc.get("beat_markers") != new_doc.get("beat_markers"):
        diff["beat_markers_count"] = len(new_doc.get("beat_markers", []))
    if old_doc.get("duration_sec") != new_doc.get("duration_sec"):
        diff["duration_sec"] = new_doc.get("duration_sec")
    if old_doc.get("bpm") != new_doc.get("bpm"):
        diff["bpm"] = new_doc.get("bpm")
    if old_doc.get("last_export_path") != new_doc.get("last_export_path"):
        diff["last_export_path"] = new_doc.get("last_export_path")
    return diff


def save_timeline(
    project: TimelineProject,
    action: str = "update_timeline",
    broadcast: bool = True,
) -> dict[str, Any]:
    """Persist timeline.json atomically and broadcast a live diff event."""
    project.recompute_duration()
    ensure_project_dirs(project.project_id)
    path = timeline_path(project.project_id)

    with _LOCK:
        old_doc: dict[str, Any] | None = None
        if path.is_file():
            try:
                old_doc = json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                old_doc = None

        new_doc = project.model_dump(mode="json")
        tmp_path = path.with_suffix(".json.tmp")
        tmp_path.write_text(
            json.dumps(new_doc, indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        os.replace(tmp_path, path)

    diff = compute_diff(old_doc, new_doc)
    if broadcast:
        emit_event(
            {
                "event": "timeline_update",
                "project_id": project.project_id,
                "action": action,
                "diff": diff,
                "timeline": new_doc,
            }
        )
    return new_doc


def delete_project(project_id: str) -> bool:
    import shutil

    target = get_project_dir(project_id)
    if not target.is_dir():
        return False
    shutil.rmtree(target)
    emit_event({"event": "project_deleted", "project_id": project_id})
    return True
