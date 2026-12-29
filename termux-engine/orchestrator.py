"""FastAPI orchestrator for AntiGem VFX Studio on 127.0.0.1:8765.

Exposes:
- WebSocket /ws/timeline for live timeline.json diffs, render progress, and agent step logs
- REST CRUD for projects, media/export streaming, render triggering, and asset listing
- Unified MCP tool catalog (/api/mcp/tools) & invocation (/api/mcp/call)
- Mounted FastMCP HTTP apps at /mcp/timeline, /mcp/vfx, and /mcp/audio
"""

from __future__ import annotations

import asyncio
import json
import sys
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any, Callable

import uvicorn
from fastapi import (
    BackgroundTasks,
    FastAPI,
    HTTPException,
    Request,
    WebSocket,
    WebSocketDisconnect,
)
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

ENGINE_DIR = Path(__file__).resolve().parent
if str(ENGINE_DIR) not in sys.path:
    sys.path.insert(0, str(ENGINE_DIR))

from agent_swarm import detect_cli_agents, run_cli_agent, run_parallel_swarm
from config import HOST, PORT, STUDIO_ROOT, ensure_project_dirs, ensure_studio_dirs, get_project_dir
from mcp import audio_assets_mcp, timeline_mcp, vfx_design_mcp
from starter_assets import generate_starter_pack
from timeline_schema import TimelineProject
from timeline_store import (
    attach_event_loop,
    delete_project,
    emit_event,
    list_projects,
    load_timeline,
    redo_timeline,
    register_broadcast_hook,
    save_timeline,
    undo_timeline,
    unregister_broadcast_hook,
)

# ---------------- Unified Tool Registry for REST + Agent Loop ----------------

MCP_SERVERS: dict[str, dict[str, Any]] = {
    "timeline": {
        "instance": timeline_mcp.mcp,
        "tools": {
            "create_project": timeline_mcp.create_project_impl,
            "add_clip": timeline_mcp.add_clip_impl,
            "trim_clip": timeline_mcp.trim_clip_impl,
            "split_on_beats": timeline_mcp.split_on_beats_impl,
            "set_speed_ramp": timeline_mcp.set_speed_ramp_impl,
            "add_vfx_layer": timeline_mcp.add_vfx_layer_impl,
            "add_motion_graphic": timeline_mcp.add_motion_graphic_impl,
            "add_audio_track": timeline_mcp.add_audio_track_impl,
            "get_timeline": timeline_mcp.get_timeline_impl,
        },
    },
    "vfx": {
        "instance": vfx_design_mcp.mcp,
        "tools": {
            "apply_speed_ramp": vfx_design_mcp.apply_speed_ramp_impl,
            "apply_pro_vfx": vfx_design_mcp.apply_pro_vfx_impl,
            "render_motion_graphic": lambda **kw: vfx_design_mcp.render_motion_graphic_impl(
                mg_type=kw.pop("type", kw.pop("mg_type", "kinetic_text")), **kw
            ),
            "render_final_mp4": vfx_design_mcp.render_final_mp4_impl,
        },
    },
    "audio": {
        "instance": audio_assets_mcp.mcp,
        "tools": {
            "extract_keyframes": audio_assets_mcp.extract_keyframes_impl,
            "detect_beats": audio_assets_mcp.detect_beats_impl,
            "generate_voiceover": audio_assets_mcp.generate_voiceover_impl,
            "generate_word_captions": audio_assets_mcp.generate_word_captions_impl,
            "list_local_sfx": audio_assets_mcp.list_local_sfx_impl,
        },
    },
}


# ---------------- WebSocket Connection Hub ----------------


class TimelineWsHub:
    def __init__(self) -> None:
        self._clients: set[WebSocket] = set()
        self._loop: asyncio.AbstractEventLoop | None = None

    def bind_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        self._loop = loop

    async def connect(self, ws: WebSocket) -> None:
        await ws.accept()
        self._clients.add(ws)

    def disconnect(self, ws: WebSocket) -> None:
        self._clients.discard(ws)

    async def broadcast_async(self, payload: dict[str, Any]) -> None:
        if not self._clients:
            return
        message = json.dumps(payload, ensure_ascii=False)
        stale: list[WebSocket] = []
        for ws in list(self._clients):
            try:
                await ws.send_text(message)
            except Exception:
                stale.append(ws)
        for ws in stale:
            self._clients.discard(ws)

    def broadcast_sync(self, payload: dict[str, Any]) -> None:
        if self._loop is None or not self._clients:
            return
        try:
            running = asyncio.get_running_loop()
            if running is self._loop:
                self._loop.create_task(self.broadcast_async(payload))
                return
        except RuntimeError:
            pass
        asyncio.run_coroutine_threadsafe(self.broadcast_async(payload), self._loop)


ws_hub = TimelineWsHub()


def _create_mcp_http_app(server_obj: Any):
    if hasattr(server_obj, "http_app"):
        try:
            return server_obj.http_app(path="/", transport="http", stateless_http=True)
        except TypeError:
            return server_obj.http_app()
    if hasattr(server_obj, "sse_app"):
        return server_obj.sse_app()
    return None


@asynccontextmanager
async def lifespan(_app: FastAPI):
    ensure_studio_dirs()
    loop = asyncio.get_running_loop()
    attach_event_loop(loop)
    ws_hub.bind_loop(loop)
    register_broadcast_hook(ws_hub.broadcast_sync)
    try:
        yield
    finally:
        unregister_broadcast_hook(ws_hub.broadcast_sync)


app = FastAPI(
    title="AntiGem VFX Studio Engine",
    version="1.0.0",
    description="Standalone Termux backend for timeline editing, VFX, motion graphics, and MCP tools.",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["*"],
    allow_headers=["*"],
)

# Mount native FastMCP HTTP endpoints
for mount_name, entry in MCP_SERVERS.items():
    sub_app = _create_mcp_http_app(entry["instance"])
    if sub_app is not None:
        app.mount(f"/mcp/{mount_name}", sub_app)


# ---------------- Request Models ----------------


class CreateProjectRequest(BaseModel):
    project_id: str = Field(min_length=1, max_length=80)
    name: str = Field(min_length=1, max_length=120)
    fps: int = 30
    bpm: float | None = None


class McpCallRequest(BaseModel):
    server: str | None = None
    tool: str
    arguments: dict[str, Any] = Field(default_factory=dict)


class AgentLogRequest(BaseModel):
    project_id: str | None = None
    phase: str = Field(description="think | act | observe | error | info")
    message: str
    tool: str | None = None
    metadata: dict[str, Any] = Field(default_factory=dict)


# ---------------- Health & Info ----------------


@app.get("/health")
async def health() -> dict[str, Any]:
    ensure_studio_dirs()
    projects = list_projects()
    return {
        "status": "ok",
        "service": "antigem-vfx-engine",
        "host": HOST,
        "port": PORT,
        "studio_root": str(STUDIO_ROOT),
        "project_count": len(projects),
        "mcp_servers": list(MCP_SERVERS.keys()),
        "ws_endpoint": f"ws://{HOST}:{PORT}/ws/timeline",
    }


@app.get("/api/assets")
async def api_assets() -> dict[str, Any]:
    return audio_assets_mcp.list_local_sfx_impl()


@app.get("/api/logs")
async def api_logs(lines: int = 80) -> dict[str, Any]:
    log_path = STUDIO_ROOT / "engine.log"
    if not log_path.is_file():
        return {"log_path": str(log_path), "lines": []}
    content = log_path.read_text(encoding="utf-8", errors="ignore").splitlines()
    safe_n = max(1, min(400, int(lines)))
    return {"log_path": str(log_path), "lines": content[-safe_n:]}


@app.post("/api/shutdown")
async def api_shutdown() -> dict[str, Any]:
    import os
    import signal
    import threading

    def _exit_soon() -> None:
        import time

        time.sleep(0.35)
        os.kill(os.getpid(), signal.SIGTERM)

    emit_event({"event": "agent_log", "phase": "info", "message": "Engine shutting down..."})
    threading.Thread(target=_exit_soon, daemon=True).start()
    return {"status": "shutting_down"}


# ---------------- Raw Material Starter Pack & Direct Uploads ----------------


@app.post("/api/assets/generate_pack")
async def api_generate_asset_pack(overwrite: bool = False) -> dict[str, Any]:
    return await asyncio.to_thread(generate_starter_pack, overwrite)


@app.post("/api/projects/{project_id}/upload/{filename}")
async def api_upload_raw_media(project_id: str, filename: str, request: Request) -> dict[str, Any]:
    safe_name = Path(filename).name
    if not safe_name:
        raise HTTPException(status_code=400, detail="Invalid filename")
    proj_dir = ensure_project_dirs(project_id)
    dest = proj_dir / "media" / safe_name
    body = await request.body()
    if not body:
        raise HTTPException(status_code=400, detail="Empty upload body")
    dest.write_bytes(body)
    return {"ok": True, "project_id": project_id, "path": str(dest), "size_bytes": len(body)}


# ---------------- AntiGem CLI Agents (Antigravity / Claude Code / OpenCode) & Parallel Swarm ----------------


class CliAgentRequest(BaseModel):
    agent_id: str
    prompt: str
    project_id: str
    base_url: str | None = None
    api_key: str | None = None
    model_name: str | None = None


class SwarmEditRequest(BaseModel):
    project_id: str
    goal: str = "Pro cinematic vertical reel edit"
    headline_text: str = "ANTIGEM VFX"
    vfx_preset: str = "dark_moody_glow"
    voiceover_text: str = ""
    auto_generate_assets: bool = True
    base_url: str | None = None
    api_key: str | None = None
    model_name: str | None = None


@app.get("/api/agent/cli/status")
async def api_cli_status() -> dict[str, Any]:
    return {"agents": detect_cli_agents()}


@app.post("/api/agent/cli")
async def api_run_cli_agent(req: CliAgentRequest) -> dict[str, Any]:
    try:
        return await run_cli_agent(
            agent_id=req.agent_id,
            prompt=req.prompt,
            project_id=req.project_id,
            base_url=req.base_url,
            api_key=req.api_key,
            model_name=req.model_name,
        )
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc


@app.post("/api/agents/swarm")
async def api_run_swarm(req: SwarmEditRequest) -> dict[str, Any]:
    try:
        return await run_parallel_swarm(
            project_id=req.project_id,
            goal=req.goal,
            headline_text=req.headline_text,
            vfx_preset=req.vfx_preset,
            voiceover_text=req.voiceover_text,
            auto_generate_assets=req.auto_generate_assets,
            base_url=req.base_url,
            api_key=req.api_key,
            model_name=req.model_name,
        )
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/projects/{project_id}/undo")
async def api_undo(project_id: str) -> dict[str, Any]:
    try:
        return undo_timeline(project_id)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.post("/api/projects/{project_id}/redo")
async def api_redo(project_id: str) -> dict[str, Any]:
    try:
        return redo_timeline(project_id)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


# ---------------- Project CRUD & Media Streaming ----------------


@app.get("/api/projects")
async def api_list_projects() -> dict[str, Any]:
    return {"projects": list_projects()}


@app.post("/api/projects")
async def api_create_project(req: CreateProjectRequest) -> dict[str, Any]:
    try:
        doc = timeline_mcp.create_project_impl(
            project_id=req.project_id,
            name=req.name,
            fps=req.fps,
            bpm=req.bpm,
        )
        return {"project": doc}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.get("/api/projects/{project_id}")
async def api_get_project(project_id: str) -> dict[str, Any]:
    try:
        return load_timeline(project_id).model_dump(mode="json")
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.put("/api/projects/{project_id}/timeline")
async def api_replace_timeline(project_id: str, payload: dict[str, Any]) -> dict[str, Any]:
    try:
        payload["project_id"] = project_id
        proj = TimelineProject.model_validate(payload)
        saved = save_timeline(proj, action="ui_manual_update")
        return {"project": saved}
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.delete("/api/projects/{project_id}")
async def api_delete_project(project_id: str) -> dict[str, Any]:
    if not delete_project(project_id):
        raise HTTPException(status_code=404, detail=f"Project {project_id!r} not found")
    return {"deleted": project_id}


def _safe_project_file(project_id: str, subdir: str, filename: str) -> Path:
    proj_dir = get_project_dir(project_id)
    target = (proj_dir / subdir / filename).resolve()
    base = (proj_dir / subdir).resolve()
    if base not in target.parents or not target.is_file():
        raise HTTPException(status_code=404, detail=f"File not found: {subdir}/{filename}")
    return target


@app.get("/api/projects/{project_id}/media/{filename}")
async def api_stream_media(project_id: str, filename: str) -> FileResponse:
    return FileResponse(_safe_project_file(project_id, "media", filename))


@app.get("/api/projects/{project_id}/exports/{filename}")
async def api_stream_export(project_id: str, filename: str) -> FileResponse:
    return FileResponse(_safe_project_file(project_id, "exports", filename))


@app.get("/api/projects/{project_id}/files")
async def api_list_project_files(project_id: str) -> dict[str, Any]:
    proj_dir = ensure_project_dirs(project_id)
    result: dict[str, list[str]] = {}
    for sub in ("media", "vfx", "mg", "audio", "keyframes", "exports"):
        d = proj_dir / sub
        result[sub] = sorted(p.name for p in d.iterdir() if p.is_file()) if d.is_dir() else []
    return {"project_id": project_id, "files": result}


def _render_job(project_id: str, out_filename: str) -> None:
    try:
        result = vfx_design_mcp.render_final_mp4_impl(
            project_id=project_id, out_filename=out_filename
        )
        emit_event(
            {
                "event": "render_complete",
                "project_id": project_id,
                "result": result,
            }
        )
    except Exception as exc:
        emit_event(
            {
                "event": "render_error",
                "project_id": project_id,
                "error": str(exc),
            }
        )


@app.post("/api/projects/{project_id}/render")
async def api_trigger_render(
    project_id: str,
    background_tasks: BackgroundTasks,
    out_filename: str = "final.mp4",
    sync: bool = False,
) -> dict[str, Any]:
    try:
        load_timeline(project_id)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc

    if sync:
        try:
            res = await asyncio.to_thread(
                vfx_design_mcp.render_final_mp4_impl, project_id, out_filename
            )
            return {"status": "completed", "result": res}
        except Exception as exc:
            raise HTTPException(status_code=500, detail=str(exc)) from exc

    background_tasks.add_task(_render_job, project_id, out_filename)
    return {"status": "queued", "project_id": project_id, "out_filename": out_filename}


# ---------------- Live Agent Log Bridge ----------------


@app.post("/api/agent/log")
async def api_agent_log(req: AgentLogRequest) -> dict[str, Any]:
    emit_event(
        {
            "event": "agent_log",
            "project_id": req.project_id,
            "phase": req.phase,
            "message": req.message,
            "tool": req.tool,
            "metadata": req.metadata,
        }
    )
    return {"ok": True}


# ---------------- Unified MCP Discovery & Call ----------------


@app.get("/api/mcp/tools")
async def api_list_mcp_tools() -> dict[str, Any]:
    catalog: list[dict[str, Any]] = []
    for server_name, entry in MCP_SERVERS.items():
        server = entry["instance"]
        if hasattr(server, "list_tools"):
            tools = await server.list_tools()
            for tool in tools:
                params = getattr(tool, "parameters", None) or getattr(tool, "inputSchema", {})
                catalog.append(
                    {
                        "server": server_name,
                        "name": tool.name,
                        "qualified_name": f"{server_name}.{tool.name}",
                        "description": getattr(tool, "description", "") or "",
                        "parameters": params,
                    }
                )
        else:
            for tname, fn in entry["tools"].items():
                catalog.append(
                    {
                        "server": server_name,
                        "name": tname,
                        "qualified_name": f"{server_name}.{tname}",
                        "description": (fn.__doc__ or "").strip(),
                        "parameters": {"type": "object", "properties": {}},
                    }
                )
    return {"count": len(catalog), "tools": catalog}


@app.post("/api/mcp/call")
async def api_call_mcp_tool(req: McpCallRequest) -> dict[str, Any]:
    target_server = req.server
    tool_name = req.tool
    if "." in tool_name and not target_server:
        target_server, tool_name = tool_name.split(".", 1)

    fn: Callable[..., Any] | None = None
    if target_server:
        entry = MCP_SERVERS.get(target_server)
        if not entry:
            raise HTTPException(status_code=404, detail=f"Unknown MCP server: {target_server}")
        fn = entry["tools"].get(tool_name)
    else:
        for sname, entry in MCP_SERVERS.items():
            if tool_name in entry["tools"]:
                target_server = sname
                fn = entry["tools"][tool_name]
                break

    if fn is None:
        raise HTTPException(status_code=404, detail=f"Unknown MCP tool: {req.tool}")

    emit_event(
        {
            "event": "agent_log",
            "project_id": req.arguments.get("project_id"),
            "phase": "act",
            "tool": f"{target_server}.{tool_name}",
            "message": f"Calling {target_server}.{tool_name}",
        }
    )
    try:
        result = await asyncio.to_thread(fn, **req.arguments)
        return {"ok": True, "server": target_server, "tool": tool_name, "result": result}
    except Exception as exc:
        emit_event(
            {
                "event": "agent_log",
                "project_id": req.arguments.get("project_id"),
                "phase": "error",
                "tool": f"{target_server}.{tool_name}",
                "message": str(exc),
            }
        )
        raise HTTPException(status_code=400, detail=str(exc)) from exc


# ---------------- WebSocket Live Timeline Stream ----------------


@app.websocket("/ws/timeline")
async def ws_timeline(ws: WebSocket) -> None:
    await ws_hub.connect(ws)
    try:
        await ws.send_text(
            json.dumps(
                {
                    "event": "hello",
                    "service": "antigem-vfx-engine",
                    "projects": list_projects(),
                },
                ensure_ascii=False,
            )
        )
        while True:
            raw = await ws.receive_text()
            try:
                msg = json.loads(raw)
            except Exception:
                continue
            action = msg.get("action")
            if action == "subscribe" and msg.get("project_id"):
                pid = str(msg["project_id"])
                try:
                    doc = load_timeline(pid).model_dump(mode="json")
                    await ws.send_text(
                        json.dumps(
                            {
                                "event": "timeline_snapshot",
                                "project_id": pid,
                                "timeline": doc,
                            },
                            ensure_ascii=False,
                        )
                    )
                except FileNotFoundError:
                    await ws.send_text(
                        json.dumps(
                            {
                                "event": "error",
                                "message": f"Project {pid!r} not found",
                            }
                        )
                    )
            elif action == "ping":
                await ws.send_text(json.dumps({"event": "pong"}))
    except WebSocketDisconnect:
        pass
    finally:
        ws_hub.disconnect(ws)


if __name__ == "__main__":
    uvicorn.run(app, host=HOST, port=PORT, log_level="info")
