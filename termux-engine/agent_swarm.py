"""AntiGem-style CLI agent runner & parallel editing swarm engine for Termux.

Supports:
- Detecting & invoking local CLI agents: Antigravity (`agy`), Claude Code (`claude`), OpenCode (`opencode`)
- Injecting user-supplied API keys / OmniRoute base URLs strictly through subprocess env (never logged!)
- Parallel 4-subagent editing swarm (`cut_pacing`, `vfx_color`, `motion_gfx`, `audio_vo`)
  executing concurrently via asyncio.gather and streaming live progress over /ws/timeline.
"""

from __future__ import annotations

import asyncio
import os
import shutil
import time
from typing import Any

from config import LUTS_DIR, SFX_DIR, get_project_dir
from mcp import audio_assets_mcp, timeline_mcp
from starter_assets import generate_starter_pack
from timeline_store import emit_event, load_timeline, timeline_lock

CLI_AGENTS: dict[str, dict[str, Any]] = {
    "antigravity": {
        "label": "Antigravity CLI",
        "binaries": ["agy", "antigravity"],
        "args_template": ["-p", "{prompt}"],
    },
    "claude_code": {
        "label": "Claude Code",
        "binaries": ["claude"],
        "args_template": ["-p", "{prompt}"],
    },
    "opencode": {
        "label": "OpenCode",
        "binaries": ["opencode"],
        "args_template": ["run", "{prompt}"],
    },
}


def detect_cli_agents() -> list[dict[str, Any]]:
    """Detect which AntiGem-style CLI agents are installed on Termux/host."""
    result: list[dict[str, Any]] = []
    for agent_id, spec in CLI_AGENTS.items():
        found_bin = next((shutil.which(b) for b in spec["binaries"] if shutil.which(b)), None)
        result.append(
            {
                "id": agent_id,
                "label": spec["label"],
                "installed": found_bin is not None,
                "binary": found_bin,
                "binaries": spec["binaries"],
            }
        )
    return result


async def run_cli_agent(
    agent_id: str,
    prompt: str,
    project_id: str,
    base_url: str | None = None,
    api_key: str | None = None,
    model_name: str | None = None,
    timeout_sec: int = 180,
) -> dict[str, Any]:
    """Run Antigravity, Claude Code, or OpenCode CLI inside the project folder."""
    spec = CLI_AGENTS.get(agent_id)
    if not spec:
        raise ValueError(f"Unknown CLI agent: {agent_id!r}")

    found_bin = next((shutil.which(b) for b in spec["binaries"] if shutil.which(b)), None)
    if not found_bin:
        raise FileNotFoundError(
            f"{spec['label']} binary not found in PATH (checked: {', '.join(spec['binaries'])}). "
            "Install it in Termux or switch to OmniRoute / Direct API mode."
        )

    proj_dir = get_project_dir(project_id)
    proj_dir.mkdir(parents=True, exist_ok=True)
    enriched_prompt = (
        f"[AntiGem VFX Studio | Project: {project_id} | Dir: {proj_dir} | Engine: http://127.0.0.1:8765]\n"
        f"{prompt}"
    )
    args = [found_bin] + [a.format(prompt=enriched_prompt) for a in spec["args_template"]]

    env = os.environ.copy()
    if base_url:
        env["OPENAI_BASE_URL"] = base_url
        env["ANTHROPIC_BASE_URL"] = base_url
        env["OMNIROUTE_BASE_URL"] = base_url
    if api_key:
        env["OPENAI_API_KEY"] = api_key
        env["ANTHROPIC_API_KEY"] = api_key
        env["OMNIROUTE_API_KEY"] = api_key
    if model_name:
        env["OPENAI_MODEL"] = model_name
        env["ANTIGEM_MODEL"] = model_name

    emit_event(
        {
            "event": "agent_log",
            "project_id": project_id,
            "phase": "act",
            "tool": f"cli.{agent_id}",
            "message": f"Launching {spec['label']}...",
        }
    )

    proc = await asyncio.create_subprocess_exec(
        *args,
        cwd=str(proj_dir),
        env=env,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout_b, stderr_b = await asyncio.wait_for(proc.communicate(), timeout=timeout_sec)
    except asyncio.TimeoutError:
        proc.kill()
        await proc.wait()
        raise TimeoutError(f"{spec['label']} timed out after {timeout_sec}s")

    stdout = stdout_b.decode("utf-8", errors="ignore").strip()
    stderr = stderr_b.decode("utf-8", errors="ignore").strip()
    emit_event(
        {
            "event": "agent_log",
            "project_id": project_id,
            "phase": "observe" if proc.returncode == 0 else "error",
            "tool": f"cli.{agent_id}",
            "message": (stdout or stderr or f"Exited with code {proc.returncode}")[:240],
        }
    )
    return {
        "ok": proc.returncode == 0,
        "agent": agent_id,
        "returncode": proc.returncode,
        "stdout": stdout[-8000:],
        "stderr": stderr[-3000:],
    }


def _emit_subagent(project_id: str, lane: str, status: str, message: str, ms: int = 0) -> None:
    emit_event(
        {
            "event": "subagent_update",
            "project_id": project_id,
            "lane": lane,
            "status": status,
            "message": message,
            "elapsed_ms": ms,
        }
    )


async def plan_swarm_with_llm(
    goal: str,
    duration_sec: float,
    base_url: str | None,
    api_key: str | None,
    model_name: str | None,
) -> dict[str, Any] | None:
    """Optionally ask an OpenAI-compatible / OmniRoute model to generate a JSON edit plan."""
    if not base_url or not api_key or not model_name:
        return None
    import json
    import httpx

    endpoint = base_url.rstrip("/")
    if not endpoint.endswith("/chat/completions"):
        endpoint = f"{endpoint}/chat/completions"

    system = (
        "You are a lead video editor planner. Return ONLY a strict JSON object with keys: "
        "headline_text (max 22 chars), vfx_preset (one of: dark_moody_glow, rgb_glitch, radial_zoom_blur, cinematic_lut), "
        "vfx_intensity (0.3-1.0), lut_name (teal_orange_moody.cube | cyber_neon_contrast.cube | film_matte_noir.cube), "
        "speed_ramp_peak (1.2-2.5), hud_label (max 18 chars)."
    )
    payload = {
        "model": model_name,
        "temperature": 0.3,
        "messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": f"Video duration: {duration_sec:.2f}s. Goal: {goal}"},
        ],
    }
    try:
        async with httpx.AsyncClient(timeout=20.0) as client:
            resp = await client.post(
                endpoint,
                headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
                json=payload,
            )
            if resp.status_code >= 400:
                return None
            content = resp.json()["choices"][0]["message"]["content"]
            # Strip optional markdown code fence
            raw = content.strip()
            if raw.startswith("```"):
                raw = raw.split("\n", 1)[-1].rsplit("```", 1)[0].strip()
            parsed = json.loads(raw)
            return parsed if isinstance(parsed, dict) else None
    except Exception:
        return None


async def run_parallel_swarm(
    project_id: str,
    goal: str,
    headline_text: str = "ANTIGEM VFX",
    vfx_preset: str = "dark_moody_glow",
    voiceover_text: str = "",
    auto_generate_assets: bool = True,
    base_url: str | None = None,
    api_key: str | None = None,
    model_name: str | None = None,
) -> dict[str, Any]:
    """Execute Lead LLM Planner (optional) + 4 specialized editing subagents concurrently."""
    if auto_generate_assets:
        await asyncio.to_thread(generate_starter_pack, False)

    project = load_timeline(project_id)
    dur = max(3.0, project.duration_sec or 6.0)

    plan = await plan_swarm_with_llm(goal, dur, base_url, api_key, model_name)
    if plan:
        headline_text = str(plan.get("headline_text") or headline_text)[:24]
        if plan.get("vfx_preset") in ("dark_moody_glow", "rgb_glitch", "radial_zoom_blur", "cinematic_lut"):
            vfx_preset = str(plan["vfx_preset"])
        emit_event(
            {
                "event": "agent_log",
                "project_id": project_id,
                "phase": "think",
                "tool": "swarm.planner",
                "message": f"LLM planned: {vfx_preset} | '{headline_text}'",
            }
        )
    hud_label = str(plan.get("hud_label") if plan else "PRO VFX EDIT")[:20]
    lut_name = str(plan.get("lut_name") if plan else "teal_orange_moody.cube")
    vfx_intensity = float(plan.get("vfx_intensity", 0.82)) if plan else 0.82
    speed_peak = float(plan.get("speed_ramp_peak", 1.65)) if plan else 1.65
    vfx_intensity = max(0.3, min(1.0, vfx_intensity))
    speed_peak = max(1.15, min(2.8, speed_peak))

    async def lane_cut_pacing() -> dict[str, Any]:
        t0 = time.monotonic()
        _emit_subagent(project_id, "cut_pacing", "running", "Detecting beats & speed ramps...")
        try:
            # Prefer project audio if present; otherwise use starter trap loop for beat grid
            beat_src = next(
                (a.source_path for a in project.tracks.audio if a.role.value == "bgm"),
                str(SFX_DIR / "trap_128bpm.wav"),
            )
            beats = await asyncio.to_thread(
                audio_assets_mcp.detect_beats_impl, beat_src, 70.0, 180.0, None
            )

            def _apply_cuts() -> dict[str, Any]:
                with timeline_lock():
                    timeline_mcp.set_beat_markers_impl(
                        project_id, beats.get("beats", []), beats.get("bpm")
                    )
                    sr = timeline_mcp.split_on_beats_impl(project_id)
                    cur = load_timeline(project_id)
                    if cur.tracks.video:
                        first_clip = cur.tracks.video[0]
                        if not first_clip.speed_ramps and first_clip.raw_duration_sec >= 1.2:
                            timeline_mcp.set_speed_ramp_impl(
                                project_id,
                                first_clip.id,
                                [
                                    {"time_sec": 0.0, "speed": 1.0, "easing": "ease_in_out"},
                                    {"time_sec": round(first_clip.raw_duration_sec * 0.5, 2), "speed": speed_peak, "easing": "ease_in"},
                                    {"time_sec": round(first_clip.raw_duration_sec * 0.85, 2), "speed": 0.65, "easing": "ease_out"},
                                ],
                            )
                    return sr

            split_res = await asyncio.to_thread(_apply_cuts)
            ms = int((time.monotonic() - t0) * 1000)
            msg = f"Beats:{beats.get('beat_count', 0)} ({beats.get('bpm')} BPM), splits:{split_res.get('splits_made', 0)}"
            _emit_subagent(project_id, "cut_pacing", "done", msg, ms)
            return {"lane": "cut_pacing", "ok": True, "message": msg, "elapsed_ms": ms}
        except Exception as exc:
            ms = int((time.monotonic() - t0) * 1000)
            _emit_subagent(project_id, "cut_pacing", "error", str(exc), ms)
            return {"lane": "cut_pacing", "ok": False, "error": str(exc), "elapsed_ms": ms}

    async def lane_vfx_color() -> dict[str, Any]:
        t0 = time.monotonic()
        _emit_subagent(project_id, "vfx_color", "running", f"Stacking {vfx_preset} + LUT...")
        try:
            preset_choice = vfx_preset
            if not plan:
                if "glitch" in goal.lower():
                    preset_choice = "rgb_glitch"
                elif "zoom" in goal.lower():
                    preset_choice = "radial_zoom_blur"
                elif "glow" in goal.lower() or "moody" in goal.lower():
                    preset_choice = "dark_moody_glow"

            def _apply_vfx() -> None:
                with timeline_lock():
                    timeline_mcp.add_vfx_layer_impl(
                        project_id,
                        preset_choice,
                        0.25,
                        round(min(dur, 4.5), 2),
                        vfx_intensity,
                        None,
                        None,
                        f"Swarm {preset_choice.replace('_', ' ').title()}",
                    )
                    lut_file = LUTS_DIR / lut_name
                    if not lut_file.is_file():
                        lut_file = LUTS_DIR / "teal_orange_moody.cube"
                    if lut_file.is_file():
                        timeline_mcp.add_vfx_layer_impl(
                            project_id,
                            "cinematic_lut",
                            0.0,
                            round(dur, 2),
                            0.7,
                            None,
                            str(lut_file),
                            lut_file.stem.replace("_", " ").title(),
                        )

            await asyncio.to_thread(_apply_vfx)
            ms = int((time.monotonic() - t0) * 1000)
            msg = f"Applied {preset_choice} + {lut_name}"
            _emit_subagent(project_id, "vfx_color", "done", msg, ms)
            return {"lane": "vfx_color", "ok": True, "message": msg, "elapsed_ms": ms}
        except Exception as exc:
            ms = int((time.monotonic() - t0) * 1000)
            _emit_subagent(project_id, "vfx_color", "error", str(exc), ms)
            return {"lane": "vfx_color", "ok": False, "error": str(exc), "elapsed_ms": ms}

    async def lane_motion_gfx() -> dict[str, Any]:
        t0 = time.monotonic()
        _emit_subagent(project_id, "motion_gfx", "running", "Placing kinetic text & HUD badge...")
        try:
            def _apply_mg() -> None:
                with timeline_lock():
                    timeline_mcp.add_motion_graphic_impl(
                        project_id,
                        "kinetic_text",
                        headline_text,
                        0.5,
                        min(2.4, max(1.0, dur * 0.4)),
                        "chromatic_pop",
                        "center",
                    )
                    timeline_mcp.add_motion_graphic_impl(
                        project_id,
                        "hud_badge",
                        hud_label,
                        0.15,
                        min(3.0, max(1.2, dur * 0.5)),
                        "neon_hud",
                        "upper_third",
                    )

            await asyncio.to_thread(_apply_mg)
            ms = int((time.monotonic() - t0) * 1000)
            msg = f"Added kinetic '{headline_text}' + HUD badge"
            _emit_subagent(project_id, "motion_gfx", "done", msg, ms)
            return {"lane": "motion_gfx", "ok": True, "message": msg, "elapsed_ms": ms}
        except Exception as exc:
            ms = int((time.monotonic() - t0) * 1000)
            _emit_subagent(project_id, "motion_gfx", "error", str(exc), ms)
            return {"lane": "motion_gfx", "ok": False, "error": str(exc), "elapsed_ms": ms}

    async def lane_audio_vo() -> dict[str, Any]:
        t0 = time.monotonic()
        _emit_subagent(project_id, "audio_vo", "running", "Wiring BGM, SFX hits & optional VO...")
        try:
            whoosh = SFX_DIR / "whoosh_fast.wav"
            drop = SFX_DIR / "bass_drop_hit.wav"
            bgm = SFX_DIR / "trap_128bpm.wav"
            vo_path: str | None = None
            if voiceover_text.strip():
                vo_res = await asyncio.to_thread(
                    audio_assets_mcp.generate_voiceover_impl,
                    voiceover_text.strip(),
                    "hi-IN-MadhurNeural",
                    "+0%",
                    "+0Hz",
                    None,
                    project_id,
                )
                vo_path = vo_res["output_path"]

            def _apply_audio() -> int:
                added = 0
                with timeline_lock():
                    cur = load_timeline(project_id)
                    if not any(a.role.value == "bgm" for a in cur.tracks.audio) and bgm.is_file():
                        timeline_mcp.add_audio_track_impl(
                            project_id,
                            str(bgm),
                            "bgm",
                            0.0,
                            0.0,
                            round(dur, 2),
                            -4.0,
                            0.1,
                            0.6,
                            True,
                            True,
                            -12.0,
                            "Trap 128BPM Loop",
                        )
                        added += 1
                    if whoosh.is_file():
                        timeline_mcp.add_audio_track_impl(
                            project_id,
                            str(whoosh),
                            "sfx",
                            0.4,
                            0.0,
                            0.65,
                            -2.0,
                            0.0,
                            0.1,
                            False,
                            False,
                            0.0,
                            "Whoosh Transition",
                        )
                        added += 1
                    if drop.is_file() and dur >= 1.5:
                        timeline_mcp.add_audio_track_impl(
                            project_id,
                            str(drop),
                            "sfx",
                            round(min(dur - 0.5, 2.0), 2),
                            0.0,
                            1.2,
                            -1.0,
                            0.0,
                            0.2,
                            False,
                            False,
                            0.0,
                            "Bass Drop Hit",
                        )
                        added += 1
                    if vo_path:
                        timeline_mcp.add_audio_track_impl(
                            project_id,
                            vo_path,
                            "vo",
                            0.25,
                            0.0,
                            None,
                            1.5,
                            0.05,
                            0.1,
                            False,
                            False,
                            0.0,
                            "Hindi VO",
                        )
                        added += 1
                return added

            added = await asyncio.to_thread(_apply_audio)
            ms = int((time.monotonic() - t0) * 1000)
            msg = f"Mixed {added} audio/SFX track(s) with BGM ducking"
            _emit_subagent(project_id, "audio_vo", "done", msg, ms)
            return {"lane": "audio_vo", "ok": True, "message": msg, "elapsed_ms": ms}
        except Exception as exc:
            ms = int((time.monotonic() - t0) * 1000)
            _emit_subagent(project_id, "audio_vo", "error", str(exc), ms)
            return {"lane": "audio_vo", "ok": False, "error": str(exc), "elapsed_ms": ms}

    started = time.monotonic()
    results = await asyncio.gather(
        lane_cut_pacing(),
        lane_vfx_color(),
        lane_motion_gfx(),
        lane_audio_vo(),
    )
    total_ms = int((time.monotonic() - started) * 1000)
    return {
        "ok": all(r.get("ok") for r in results),
        "project_id": project_id,
        "total_elapsed_ms": total_ms,
        "lanes": results,
    }
