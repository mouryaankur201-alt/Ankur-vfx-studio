"""Timeline mutation MCP server (FastMCP) with live WebSocket broadcasts."""

from __future__ import annotations

from typing import Any

from fastmcp import FastMCP

from config import ensure_project_dirs
from timeline_schema import (
    AudioClip,
    AudioDuckingConfig,
    AudioTrackRole,
    BeatMarker,
    EasingType,
    MotionGraphicLayer,
    MotionGraphicType,
    SpeedRampKeyframe,
    TimelineProject,
    VfxLayer,
    VfxPreset,
    VideoClip,
)
from timeline_store import load_timeline, save_timeline

mcp = FastMCP("AntiGemTimeline")


def create_project_impl(
    project_id: str,
    name: str,
    fps: int = 30,
    bpm: float | None = None,
) -> dict[str, Any]:
    """Create a new 1080x1920 vertical timeline project."""
    if fps not in (30, 60):
        raise ValueError("fps must be 30 or 60")
    ensure_project_dirs(project_id)
    project = TimelineProject(
        project_id=project_id,
        name=name,
        width=1080,
        height=1920,
        fps=fps,
        bpm=bpm,
    )
    return save_timeline(project, action="create_project")


def get_timeline_impl(project_id: str) -> dict[str, Any]:
    """Return the full timeline.json document for a project."""
    return load_timeline(project_id).model_dump(mode="json")


def add_clip_impl(
    project_id: str,
    source_path: str,
    start_sec: float | None = None,
    in_sec: float = 0.0,
    out_sec: float = 3.0,
    label: str = "Clip",
    transition_in: str = "none",
    opacity: float = 1.0,
) -> dict[str, Any]:
    """Add a video clip to the video track. Appends at end if start_sec is omitted."""
    project = load_timeline(project_id)
    if start_sec is None:
        start_sec = max((c.end_sec for c in project.tracks.video), default=0.0)
    clip = VideoClip(
        label=label,
        source_path=source_path,
        start_sec=round(float(start_sec), 4),
        in_sec=round(float(in_sec), 4),
        out_sec=round(float(out_sec), 4),
        transition_in=transition_in,  # type: ignore[arg-type]
        opacity=float(opacity),
    )
    project.tracks.video.append(clip)
    project.tracks.video.sort(key=lambda c: c.start_sec)
    save_timeline(project, action=f"add_clip:{clip.id}")
    return {"clip": clip.model_dump(mode="json"), "timeline_duration": project.duration_sec}


def trim_clip_impl(
    project_id: str,
    clip_id: str,
    in_sec: float | None = None,
    out_sec: float | None = None,
    start_sec: float | None = None,
) -> dict[str, Any]:
    """Trim source in/out points or reposition a video clip."""
    project = load_timeline(project_id)
    target = next((c for c in project.tracks.video if c.id == clip_id), None)
    if target is None:
        raise KeyError(f"Clip {clip_id!r} not found in project {project_id!r}")

    new_in = target.in_sec if in_sec is None else float(in_sec)
    new_out = target.out_sec if out_sec is None else float(out_sec)
    new_start = target.start_sec if start_sec is None else float(start_sec)
    updated = VideoClip(
        id=target.id,
        label=target.label,
        source_path=target.source_path,
        start_sec=round(new_start, 4),
        in_sec=round(new_in, 4),
        out_sec=round(new_out, 4),
        opacity=target.opacity,
        transition_in=target.transition_in,
        speed_ramps=target.speed_ramps,
        rendered_path=None,
    )
    idx = project.tracks.video.index(target)
    project.tracks.video[idx] = updated
    project.tracks.video.sort(key=lambda c: c.start_sec)
    save_timeline(project, action=f"trim_clip:{clip_id}")
    return {"clip": updated.model_dump(mode="json"), "timeline_duration": project.duration_sec}


def split_on_beats_impl(
    project_id: str,
    beat_times: list[float] | None = None,
    min_clip_sec: float = 0.25,
) -> dict[str, Any]:
    """Split video track clips along beat markers."""
    project = load_timeline(project_id)
    markers = (
        sorted(float(t) for t in beat_times)
        if beat_times
        else sorted(m.time_sec for m in project.beat_markers)
    )
    if not markers:
        return {"splits_made": 0, "clips": [c.model_dump(mode="json") for c in project.tracks.video]}

    new_clips: list[VideoClip] = []
    splits_made = 0

    for clip in sorted(project.tracks.video, key=lambda c: c.start_sec):
        if clip.speed_ramps:
            # Keep ramped clips intact so speed curves aren't broken silently.
            new_clips.append(clip)
            continue

        cuts = [
            t
            for t in markers
            if (clip.start_sec + min_clip_sec) < t < (clip.end_sec - min_clip_sec)
        ]
        if not cuts:
            new_clips.append(clip)
            continue

        points = [clip.start_sec, *cuts, clip.end_sec]
        part_num = 1
        for p_idx in range(len(points) - 1):
            seg_start = points[p_idx]
            seg_end = points[p_idx + 1]
            if seg_end - seg_start < min_clip_sec * 0.5:
                continue
            offset = seg_start - clip.start_sec
            seg_in = clip.in_sec + offset
            seg_out = seg_in + (seg_end - seg_start)
            new_clips.append(
                VideoClip(
                    label=f"{clip.label} #{part_num}",
                    source_path=clip.source_path,
                    start_sec=round(seg_start, 4),
                    in_sec=round(seg_in, 4),
                    out_sec=round(seg_out, 4),
                    opacity=clip.opacity,
                    transition_in=clip.transition_in if p_idx == 0 else "none",
                )
            )
            part_num += 1
        splits_made += len(cuts)

    project.tracks.video = new_clips
    save_timeline(project, action=f"split_on_beats:{splits_made}")
    return {
        "splits_made": splits_made,
        "clips_count": len(new_clips),
        "clips": [c.model_dump(mode="json") for c in new_clips],
    }


def set_speed_ramp_impl(
    project_id: str,
    clip_id: str,
    keyframes: list[dict[str, Any]],
) -> dict[str, Any]:
    """Attach smooth speed-ramp keyframes to a clip."""
    project = load_timeline(project_id)
    target = next((c for c in project.tracks.video if c.id == clip_id), None)
    if target is None:
        raise KeyError(f"Clip {clip_id!r} not found in project {project_id!r}")

    parsed = [
        SpeedRampKeyframe(
            time_sec=float(k["time_sec"]),
            speed=float(k["speed"]),
            easing=EasingType(k.get("easing", "ease_in_out")),
        )
        for k in keyframes
    ]
    target.speed_ramps = sorted(parsed, key=lambda k: k.time_sec)
    target.rendered_path = None
    save_timeline(project, action=f"set_speed_ramp:{clip_id}")
    return {
        "clip": target.model_dump(mode="json"),
        "estimated_duration_sec": target.duration_sec,
    }


def add_vfx_layer_impl(
    project_id: str,
    preset: str,
    start_sec: float,
    end_sec: float,
    intensity: float = 0.75,
    target_clip_id: str | None = None,
    lut_path: str | None = None,
    label: str | None = None,
    params: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Add a timed VFX layer (dark_moody_glow, rgb_glitch, radial_zoom_blur, cinematic_lut)."""
    project = load_timeline(project_id)
    layer = VfxLayer(
        preset=VfxPreset(preset),
        start_sec=round(float(start_sec), 4),
        end_sec=round(float(end_sec), 4),
        intensity=float(intensity),
        target_clip_id=target_clip_id,
        lut_path=lut_path,
        label=label,
        params=params or {},
    )
    project.tracks.vfx.append(layer)
    project.tracks.vfx.sort(key=lambda v: v.start_sec)
    save_timeline(project, action=f"add_vfx_layer:{layer.preset.value}")
    return {"vfx_layer": layer.model_dump(mode="json")}


def add_motion_graphic_impl(
    project_id: str,
    mg_type: str,
    text: str,
    start_sec: float,
    duration_sec: float = 2.0,
    style: str = "chromatic_pop",
    position: str = "center",
    asset_path: str | None = None,
    params: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Add a kinetic text, HUD badge, raw_vs_final split, or glitch title overlay."""
    project = load_timeline(project_id)
    layer = MotionGraphicLayer(
        type=MotionGraphicType(mg_type),
        text=text,
        style=style,
        start_sec=round(float(start_sec), 4),
        duration_sec=round(float(duration_sec), 4),
        position=position,  # type: ignore[arg-type]
        asset_path=asset_path,
        params=params or {},
    )
    project.tracks.motion_graphics.append(layer)
    project.tracks.motion_graphics.sort(key=lambda m: m.start_sec)
    save_timeline(project, action=f"add_motion_graphic:{layer.type.value}")
    return {"motion_graphic": layer.model_dump(mode="json")}


def add_audio_track_impl(
    project_id: str,
    source_path: str,
    role: str = "bgm",
    start_sec: float = 0.0,
    in_sec: float = 0.0,
    out_sec: float | None = None,
    volume_db: float = 0.0,
    fade_in_sec: float = 0.0,
    fade_out_sec: float = 0.0,
    loop: bool = False,
    ducking_enabled: bool = True,
    duck_db: float = -12.0,
    label: str | None = None,
) -> dict[str, Any]:
    """Add BGM, VO, or motivated SFX to the audio track."""
    project = load_timeline(project_id)
    audio_role = AudioTrackRole(role)
    clip = AudioClip(
        label=label or f"{audio_role.value.upper()} Track",
        role=audio_role,
        source_path=source_path,
        start_sec=round(float(start_sec), 4),
        in_sec=round(float(in_sec), 4),
        out_sec=None if out_sec is None else round(float(out_sec), 4),
        volume_db=float(volume_db),
        fade_in_sec=float(fade_in_sec),
        fade_out_sec=float(fade_out_sec),
        loop=bool(loop),
        ducking=AudioDuckingConfig(
            enabled=ducking_enabled if audio_role == AudioTrackRole.BGM else False,
            duck_db=float(duck_db),
        ),
    )
    project.tracks.audio.append(clip)
    project.tracks.audio.sort(key=lambda a: a.start_sec)
    save_timeline(project, action=f"add_audio_track:{clip.role.value}")
    return {"audio_clip": clip.model_dump(mode="json")}


def set_beat_markers_impl(
    project_id: str,
    beats: list[dict[str, Any]],
    bpm: float | None = None,
) -> dict[str, Any]:
    """Store detected beat markers on a project timeline."""
    project = load_timeline(project_id)
    project.beat_markers = [
        BeatMarker(
            time_sec=round(float(b["time_sec"]), 4),
            strength=max(0.0, min(1.0, float(b.get("strength", 1.0)))),
            label=b.get("label"),
        )
        for b in beats
    ]
    if bpm is not None:
        project.bpm = round(float(bpm), 2)
    save_timeline(project, action="set_beat_markers")
    return {"count": len(project.beat_markers), "bpm": project.bpm}


# ---------------- FastMCP Tool Registrations ----------------


@mcp.tool()
def create_project(
    project_id: str,
    name: str,
    fps: int = 30,
    bpm: float | None = None,
) -> dict[str, Any]:
    """Create a new 1080x1920 vertical video project and initialize timeline.json."""
    return create_project_impl(project_id=project_id, name=name, fps=fps, bpm=bpm)


@mcp.tool()
def add_clip(
    project_id: str,
    source_path: str,
    start_sec: float | None = None,
    in_sec: float = 0.0,
    out_sec: float = 3.0,
    label: str = "Clip",
    transition_in: str = "none",
    opacity: float = 1.0,
) -> dict[str, Any]:
    """Add a video clip to the timeline video track."""
    return add_clip_impl(
        project_id=project_id,
        source_path=source_path,
        start_sec=start_sec,
        in_sec=in_sec,
        out_sec=out_sec,
        label=label,
        transition_in=transition_in,
        opacity=opacity,
    )


@mcp.tool()
def trim_clip(
    project_id: str,
    clip_id: str,
    in_sec: float | None = None,
    out_sec: float | None = None,
    start_sec: float | None = None,
) -> dict[str, Any]:
    """Trim source in/out points or reposition an existing clip."""
    return trim_clip_impl(
        project_id=project_id,
        clip_id=clip_id,
        in_sec=in_sec,
        out_sec=out_sec,
        start_sec=start_sec,
    )


@mcp.tool()
def split_on_beats(
    project_id: str,
    beat_times: list[float] | None = None,
    min_clip_sec: float = 0.25,
) -> dict[str, Any]:
    """Split clips on the video track using project beat markers or custom beat timestamps."""
    return split_on_beats_impl(
        project_id=project_id,
        beat_times=beat_times,
        min_clip_sec=min_clip_sec,
    )


@mcp.tool()
def set_speed_ramp(
    project_id: str,
    clip_id: str,
    keyframes: list[dict[str, Any]],
) -> dict[str, Any]:
    """Set speed-ramp keyframes [{time_sec, speed, easing}] on a video clip."""
    return set_speed_ramp_impl(
        project_id=project_id,
        clip_id=clip_id,
        keyframes=keyframes,
    )


@mcp.tool()
def add_vfx_layer(
    project_id: str,
    preset: str,
    start_sec: float,
    end_sec: float,
    intensity: float = 0.75,
    target_clip_id: str | None = None,
    lut_path: str | None = None,
    label: str | None = None,
    params: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Add a timed VFX layer (dark_moody_glow, rgb_glitch, radial_zoom_blur, cinematic_lut)."""
    return add_vfx_layer_impl(
        project_id=project_id,
        preset=preset,
        start_sec=start_sec,
        end_sec=end_sec,
        intensity=intensity,
        target_clip_id=target_clip_id,
        lut_path=lut_path,
        label=label,
        params=params,
    )


@mcp.tool()
def add_motion_graphic(
    project_id: str,
    mg_type: str,
    text: str,
    start_sec: float,
    duration_sec: float = 2.0,
    style: str = "chromatic_pop",
    position: str = "center",
    asset_path: str | None = None,
    params: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Add a transparent kinetic text, HUD badge, raw_vs_final, or glitch title overlay."""
    return add_motion_graphic_impl(
        project_id=project_id,
        mg_type=mg_type,
        text=text,
        start_sec=start_sec,
        duration_sec=duration_sec,
        style=style,
        position=position,
        asset_path=asset_path,
        params=params,
    )


@mcp.tool()
def add_audio_track(
    project_id: str,
    source_path: str,
    role: str = "bgm",
    start_sec: float = 0.0,
    in_sec: float = 0.0,
    out_sec: float | None = None,
    volume_db: float = 0.0,
    fade_in_sec: float = 0.0,
    fade_out_sec: float = 0.0,
    loop: bool = False,
    ducking_enabled: bool = True,
    duck_db: float = -12.0,
    label: str | None = None,
) -> dict[str, Any]:
    """Add BGM, VO, or SFX audio clip to the timeline audio track."""
    return add_audio_track_impl(
        project_id=project_id,
        source_path=source_path,
        role=role,
        start_sec=start_sec,
        in_sec=in_sec,
        out_sec=out_sec,
        volume_db=volume_db,
        fade_in_sec=fade_in_sec,
        fade_out_sec=fade_out_sec,
        loop=loop,
        ducking_enabled=ducking_enabled,
        duck_db=duck_db,
        label=label,
    )


@mcp.tool()
def get_timeline(project_id: str) -> dict[str, Any]:
    """Fetch the complete timeline.json document for a project."""
    return get_timeline_impl(project_id=project_id)


if __name__ == "__main__":
    mcp.run()
