"""High-level VFX, Motion Graphics, and Final MP4 Render MCP server."""

from __future__ import annotations

import json
import math
import subprocess
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from fastmcp import FastMCP
from PIL import Image, ImageDraw, ImageFilter, ImageFont

from config import (
    DEFAULT_FPS,
    DEFAULT_HEIGHT,
    DEFAULT_WIDTH,
    LUTS_DIR,
    ensure_project_dirs,
    find_bold_font,
)
from timeline_schema import MotionGraphicType, VfxPreset, VideoClip
from timeline_store import emit_event, load_timeline, save_timeline

mcp = FastMCP("AntiGemVfxDesign")


# ---------------- FFmpeg / Probe Helpers ----------------


def _run_ffmpeg(cmd: list[str]) -> None:
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        raise RuntimeError(
            f"FFmpeg failed (code {proc.returncode}): {' '.join(cmd)}\n"
            f"stderr: {proc.stderr[-1600:]}"
        )


def probe_media(path: str | Path) -> dict[str, Any]:
    """Inspect media streams and duration via ffprobe."""
    cmd = [
        "ffprobe",
        "-v",
        "error",
        "-print_format",
        "json",
        "-show_format",
        "-show_streams",
        str(path),
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        raise RuntimeError(f"ffprobe failed for {path}: {proc.stderr.strip()}")
    return json.loads(proc.stdout)


def _has_audio_stream(path: str | Path) -> bool:
    info = probe_media(path)
    return any(s.get("codec_type") == "audio" for s in info.get("streams", []))


def _media_duration(path: str | Path) -> float:
    info = probe_media(path)
    dur = info.get("format", {}).get("duration")
    if dur is not None:
        return float(dur)
    for stream in info.get("streams", []):
        if stream.get("duration") is not None:
            return float(stream["duration"])
    return 0.0


def _atempo_chain(speed: float) -> str:
    """Build chained atempo filters since FFmpeg atempo accepts [0.5, 2.0] per stage."""
    s = max(0.1, min(8.0, float(speed)))
    filters: list[str] = []
    while s > 2.0:
        filters.append("atempo=2.0")
        s /= 2.0
    while s < 0.5:
        filters.append("atempo=0.5")
        s /= 0.5
    filters.append(f"atempo={s:.5f}")
    return ",".join(filters)


def _ease_factor(u: float, easing: str) -> float:
    u = max(0.0, min(1.0, u))
    if easing == "ease_in":
        return u * u
    if easing == "ease_out":
        return 1.0 - (1.0 - u) * (1.0 - u)
    if easing == "ease_in_out":
        return 0.5 * (1.0 - math.cos(math.pi * u))
    return u


def _ease_out_back(t: float) -> float:
    c1 = 1.70158
    c3 = c1 + 1.0
    t = max(0.0, min(1.0, t))
    return 1.0 + c3 * ((t - 1.0) ** 3) + c1 * ((t - 1.0) ** 2)


# ---------------- 1. Speed Ramp Engine ----------------


def apply_speed_ramp_impl(
    clip: str,
    segments: list[dict[str, Any]],
    out: str,
) -> dict[str, Any]:
    """Apply piecewise smooth FFmpeg setpts speed curves to a video clip.

    Each segment in `segments` accepts:
      {start_sec: float, end_sec: float, speed: float}
    or {time_sec, end_sec, speed} or keyframe pairs {start_sec, end_sec, start_speed, end_speed, easing}.
    """
    src = Path(clip)
    dst = Path(out)
    if not src.is_file():
        raise FileNotFoundError(f"Clip not found: {src}")
    dst.parent.mkdir(parents=True, exist_ok=True)

    duration = _media_duration(src)
    has_audio = _has_audio_stream(src)

    # Expand ramped segments into micro-slices so speed curves feel buttery smooth.
    normalized_segs: list[tuple[float, float, float]] = []
    if not segments:
        normalized_segs.append((0.0, max(0.1, duration), 1.0))
    else:
        for seg in segments:
            s0 = max(0.0, float(seg.get("start_sec", seg.get("time_sec", 0.0))))
            s1 = min(duration, float(seg.get("end_sec", duration)))
            if s1 <= s0 + 0.02:
                continue
            if "start_speed" in seg and "end_speed" in seg:
                v0 = max(0.1, min(8.0, float(seg["start_speed"])))
                v1 = max(0.1, min(8.0, float(seg["end_speed"])))
                easing = str(seg.get("easing", "ease_in_out"))
                steps = max(4, min(12, int((s1 - s0) * 6)))
                step_dur = (s1 - s0) / steps
                for i in range(steps):
                    u = (i + 0.5) / steps
                    sp = v0 + (v1 - v0) * _ease_factor(u, easing)
                    normalized_segs.append((s0 + i * step_dur, s0 + (i + 1) * step_dur, sp))
            else:
                sp = max(0.1, min(8.0, float(seg.get("speed", 1.0))))
                normalized_segs.append((s0, s1, sp))

    if not normalized_segs:
        normalized_segs.append((0.0, max(0.1, duration), 1.0))

    filter_parts: list[str] = []
    concat_inputs: list[str] = []
    for idx, (s0, s1, sp) in enumerate(normalized_segs):
        filter_parts.append(
            f"[0:v]trim=start={s0:.4f}:end={s1:.4f},"
            f"setpts=(PTS-STARTPTS)/{sp:.5f}[v{idx}]"
        )
        if has_audio:
            filter_parts.append(
                f"[0:a]atrim=start={s0:.4f}:end={s1:.4f},"
                f"asetpts=PTS-STARTPTS,{_atempo_chain(sp)}[a{idx}]"
            )
            concat_inputs.append(f"[v{idx}][a{idx}]")
        else:
            concat_inputs.append(f"[v{idx}]")

    n = len(normalized_segs)
    if has_audio:
        filter_parts.append(f"{''.join(concat_inputs)}concat=n={n}:v=1:a=1[vout][aout]")
        maps = ["-map", "[vout]", "-map", "[aout]", "-c:a", "aac", "-b:a", "192k"]
    else:
        filter_parts.append(f"{''.join(concat_inputs)}concat=n={n}:v=1:a=0[vout]")
        maps = ["-map", "[vout]", "-an"]

    cmd = [
        "ffmpeg",
        "-y",
        "-i",
        str(src),
        "-filter_complex",
        ";".join(filter_parts),
        *maps,
        "-c:v",
        "libx264",
        "-preset",
        "fast",
        "-crf",
        "19",
        "-pix_fmt",
        "yuv420p",
        "-movflags",
        "+faststart",
        str(dst),
    ]
    _run_ffmpeg(cmd)
    out_dur = _media_duration(dst)
    return {
        "output_path": str(dst),
        "segments_applied": len(normalized_segs),
        "output_duration_sec": round(out_dur, 4),
    }


# ---------------- 2. Pro VFX Engine (OpenCV + FFmpeg) ----------------


def _build_dark_moody_lut(intensity: float) -> np.ndarray:
    """Create a uint8 S-curve LUT that crushes blacks and adds crisp contrast."""
    x = np.linspace(0.0, 1.0, 256, dtype=np.float32)
    # Shadow crush + rich midtone S-curve
    black_point = 0.08 * intensity
    crushed = np.clip((x - black_point) / (1.0 - black_point), 0.0, 1.0)
    s_curve = crushed * crushed * (3.0 - 2.0 * crushed)
    mixed = x * (1.0 - 0.65 * intensity) + s_curve * (0.65 * intensity)
    # Slight mood darkening in midtones
    mixed = np.power(np.clip(mixed, 0.0, 1.0), 1.0 + 0.22 * intensity)
    return np.clip(mixed * 255.0, 0, 255).astype(np.uint8)


def _draw_four_point_star(
    canvas: np.ndarray,
    cx: float,
    cy: float,
    radius: float,
    color_bgr: tuple[float, float, float],
    strength: float,
) -> None:
    """Add an anamorphic 4-point star lens flare onto a float32 BGR canvas."""
    h, w = canvas.shape[:2]
    icx, icy = int(np.clip(cx, 0, w - 1)), int(np.clip(cy, 0, h - 1))
    flare = np.zeros((h, w), dtype=np.float32)

    arm_h = max(24, int(radius * 1.45))
    arm_v = max(18, int(radius * 0.95))
    thickness = max(2, int(radius * 0.04))

    # Crisp horizontal and vertical star rays with tapering
    for step_mul, alpha_mul in ((1.0, 0.45), (0.55, 0.72), (0.28, 1.0)):
        rh = max(4, int(arm_h * step_mul))
        rv = max(4, int(arm_v * step_mul))
        th = max(1, int(thickness * step_mul))
        cv2.line(
            flare,
            (max(0, icx - rh), icy),
            (min(w - 1, icx + rh), icy),
            alpha_mul,
            thickness=th,
            lineType=cv2.LINE_AA,
        )
        cv2.line(
            flare,
            (icx, max(0, icy - rv)),
            (icx, min(h - 1, icy + rv)),
            alpha_mul * 0.9,
            thickness=th,
            lineType=cv2.LINE_AA,
        )

    # Diagonal secondary sparkles
    rd = max(8, int(radius * 0.36))
    for dx, dy in ((rd, rd), (-rd, rd)):
        cv2.line(
            flare,
            (max(0, icx - dx), max(0, icy - dy)),
            (min(w - 1, icx + dx), min(h - 1, icy + dy)),
            0.35,
            thickness=max(1, thickness // 2),
            lineType=cv2.LINE_AA,
        )

    # Core specular disc
    cv2.circle(flare, (icx, icy), max(4, int(radius * 0.14)), 1.0, -1, lineType=cv2.LINE_AA)
    small = cv2.resize(flare, (max(1, w // 2), max(1, h // 2)), interpolation=cv2.INTER_AREA)
    soft = cv2.GaussianBlur(small, (0, 0), sigmaX=7, sigmaY=7)
    halo = cv2.resize(soft, (w, h), interpolation=cv2.INTER_LINEAR)
    combined = np.clip((flare * 0.75 + halo * 1.15) * strength, 0.0, 1.0)

    canvas[:, :, 0] += combined * color_bgr[0]
    canvas[:, :, 1] += combined * color_bgr[1]
    canvas[:, :, 2] += combined * color_bgr[2]


def _apply_dark_moody_glow_frame(
    frame_bgr: np.ndarray,
    lut: np.ndarray,
    intensity: float,
    smooth_flare_pt: list[float] | None,
) -> tuple[np.ndarray, list[float]]:
    h, w = frame_bgr.shape[:2]
    graded = cv2.LUT(frame_bgr, lut)

    # Subtle teal shadow / warm highlight split tone
    f = graded.astype(np.float32) / 255.0
    luma = 0.114 * f[:, :, 0] + 0.587 * f[:, :, 1] + 0.299 * f[:, :, 2]
    shadow_w = ((1.0 - luma) ** 2.0) * (0.08 * intensity)
    f[:, :, 0] = np.clip(f[:, :, 0] + shadow_w * 0.9, 0.0, 1.0)  # subtle blue/teal
    f[:, :, 1] = np.clip(f[:, :, 1] + shadow_w * 0.2, 0.0, 1.0)

    # Selective highlight bloom (quarter-res blur for high FPS on Termux ARM64)
    thresh = 0.62 - 0.15 * intensity
    mask = np.clip((luma - thresh) / max(0.05, 1.0 - thresh), 0.0, 1.0)
    highlights = f * mask[:, :, None]
    small = cv2.resize(highlights, (max(1, w // 4), max(1, h // 4)), interpolation=cv2.INTER_AREA)
    bloom_small = cv2.GaussianBlur(small, (0, 0), sigmaX=9, sigmaY=9)
    bloom = cv2.resize(bloom_small, (w, h), interpolation=cv2.INTER_LINEAR)
    # Warm-gold tint on bloom
    bloom[:, :, 2] *= 1.12
    bloom[:, :, 1] *= 1.02

    # Screen blend bloom
    bloom_amt = 0.85 * intensity
    out = 1.0 - (1.0 - f) * (1.0 - np.clip(bloom * bloom_amt, 0.0, 1.0))

    # 4-point star lens flare on brightest highlight cluster
    luma_small = cv2.resize(luma, (max(1, w // 8), max(1, h // 8)), interpolation=cv2.INTER_AREA)
    luma_blur = cv2.GaussianBlur(luma_small, (0, 0), sigmaX=2, sigmaY=2)
    _, max_val, _, max_loc = cv2.minMaxLoc(luma_blur)
    px, py = float(max_loc[0] * 8 + 4), float(max_loc[1] * 8 + 4)
    if smooth_flare_pt is None:
        flare_pt = [px, py]
    else:
        flare_pt = [
            smooth_flare_pt[0] * 0.78 + px * 0.22,
            smooth_flare_pt[1] * 0.78 + py * 0.22,
        ]

    if max_val > 0.48:
        flare_canvas = np.zeros_like(out)
        flare_strength = float(np.clip((max_val - 0.45) * 1.4, 0.25, 0.95) * intensity)
        _draw_four_point_star(
            flare_canvas,
            flare_pt[0],
            flare_pt[1],
            radius=min(w, h) * (0.20 + 0.14 * intensity),
            color_bgr=(1.0, 0.95, 0.84),
            strength=flare_strength,
        )
        out = 1.0 - (1.0 - out) * (1.0 - np.clip(flare_canvas, 0.0, 1.0))

    # Subtle cinematic vignette
    yy, xx = np.ogrid[:h, :w]
    nx = (xx - w / 2.0) / (w / 2.0)
    ny = (yy - h / 2.0) / (h / 2.0)
    vig = np.clip(1.0 - 0.34 * intensity * (nx * nx * 0.85 + ny * ny * 0.65), 0.35, 1.0)
    out *= vig[:, :, None]

    return np.clip(out * 255.0, 0, 255).astype(np.uint8), flare_pt


def _apply_rgb_glitch_frame(
    frame_bgr: np.ndarray,
    frame_idx: int,
    intensity: float,
    rng: np.random.Generator,
) -> np.ndarray:
    h, w = frame_bgr.shape[:2]
    # Pulsing beat burst every ~8 frames
    burst = 1.0 if (frame_idx % 8 < 2) else 0.42
    shift = max(2, int((10 + 18 * intensity) * burst))

    # Chromatic aberration split (R right, B left)
    b, g, r = cv2.split(frame_bgr)
    b_s = np.roll(b, -shift, axis=1)
    r_s = np.roll(r, shift, axis=1)
    out = cv2.merge([b_s, g, r_s])

    # Horizontal slice displacement on bursts
    if burst > 0.7:
        slices = int(4 + 6 * intensity)
        for _ in range(slices):
            y0 = int(rng.integers(0, max(1, h - 40)))
            sh = int(rng.integers(10, max(15, int(h * 0.045))))
            dx = int(rng.integers(-shift * 3, shift * 3 + 1))
            out[y0 : y0 + sh] = np.roll(out[y0 : y0 + sh], dx, axis=1)

    # Micro beat-shake
    shake_px = (4.0 + 10.0 * intensity) * burst
    tx = float(rng.uniform(-shake_px, shake_px))
    ty = float(rng.uniform(-shake_px * 0.6, shake_px * 0.6))
    zoom = 1.0 + 0.03 * intensity * burst
    mat = cv2.getRotationMatrix2D((w / 2.0, h / 2.0), float(rng.uniform(-0.8, 0.8) * burst), zoom)
    mat[0, 2] += tx
    mat[1, 2] += ty
    out = cv2.warpAffine(out, mat, (w, h), borderMode=cv2.BORDER_REFLECT_101)

    # Subtle scanlines
    scan = np.ones((h, 1, 1), dtype=np.float32)
    scan[::4] = 1.0 - 0.14 * intensity
    out = np.clip(out.astype(np.float32) * scan, 0, 255).astype(np.uint8)
    return out


def _apply_radial_zoom_blur_frame(
    frame_bgr: np.ndarray,
    frame_idx: int,
    total_frames: int,
    intensity: float,
) -> np.ndarray:
    h, w = frame_bgr.shape[:2]
    # Punchy envelope peaking near transition center
    if total_frames > 1:
        t = frame_idx / float(total_frames - 1)
        pulse = math.sin(math.pi * t) ** 0.7
    else:
        pulse = 1.0
    max_zoom = 0.18 * intensity * max(0.35, pulse)
    samples = 6
    acc = frame_bgr.astype(np.float32)
    weight_sum = 1.0
    cx, cy = w * 0.5, h * 0.5

    for i in range(1, samples + 1):
        scale = 1.0 + max_zoom * (i / samples)
        mat = cv2.getRotationMatrix2D((cx, cy), 0.0, scale)
        warped = cv2.warpAffine(
            frame_bgr, mat, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101
        )
        weight = 1.0 - (i / (samples + 2.0)) * 0.6
        acc += warped.astype(np.float32) * weight
        weight_sum += weight

    return np.clip(acc / weight_sum, 0, 255).astype(np.uint8)


def _mux_audio_back(original_path: Path, video_only_path: Path, final_out: Path) -> None:
    if _has_audio_stream(original_path):
        cmd = [
            "ffmpeg",
            "-y",
            "-i",
            str(video_only_path),
            "-i",
            str(original_path),
            "-map",
            "0:v:0",
            "-map",
            "1:a:0",
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "19",
            "-pix_fmt",
            "yuv420p",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-shortest",
            "-movflags",
            "+faststart",
            str(final_out),
        ]
    else:
        cmd = [
            "ffmpeg",
            "-y",
            "-i",
            str(video_only_path),
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "19",
            "-pix_fmt",
            "yuv420p",
            "-an",
            "-movflags",
            "+faststart",
            str(final_out),
        ]
    _run_ffmpeg(cmd)


def apply_pro_vfx_impl(
    clip: str,
    preset: str,
    intensity: float = 0.75,
    out: str = "",
    lut_path: str | None = None,
) -> dict[str, Any]:
    """Apply high-level VFX preset to a video clip."""
    src = Path(clip)
    if not src.is_file():
        raise FileNotFoundError(f"Clip not found: {src}")
    vfx_preset = VfxPreset(preset)
    strength = max(0.0, min(1.0, float(intensity)))
    dst = Path(out) if out else src.with_name(f"{src.stem}_{vfx_preset.value}.mp4")
    dst.parent.mkdir(parents=True, exist_ok=True)

    if vfx_preset == VfxPreset.CINEMATIC_LUT:
        chosen_lut = Path(lut_path) if lut_path else (LUTS_DIR / "teal_orange_moody.cube")
        if chosen_lut.is_file():
            escaped = str(chosen_lut).replace("\\", "\\\\").replace(":", "\\:")
            vf = f"lut3d='{escaped}'"
        else:
            # Built-in fallback teal-orange cinema grade
            c = 1.0 + 0.18 * strength
            sat = 1.0 + 0.14 * strength
            vf = (
                f"eq=contrast={c:.3f}:brightness=-0.04:saturation={sat:.3f},"
                f"colorbalance=rs=-0.06:gs=0.01:bs=0.08:rh=0.08:gh=0.02:bh=-0.06"
            )
        cmd = [
            "ffmpeg",
            "-y",
            "-i",
            str(src),
            "-vf",
            vf,
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "19",
            "-pix_fmt",
            "yuv420p",
            "-c:a",
            "copy",
            "-movflags",
            "+faststart",
            str(dst),
        ]
        _run_ffmpeg(cmd)
        return {
            "output_path": str(dst),
            "preset": vfx_preset.value,
            "intensity": strength,
            "lut_used": str(chosen_lut) if chosen_lut.is_file() else "builtin_teal_orange",
        }

    # OpenCV frame-by-frame pro VFX pass piped straight into FFmpeg stdin
    # (zero giant raw temp files on Android storage!).
    cap = cv2.VideoCapture(str(src))
    if not cap.isOpened():
        raise RuntimeError(f"OpenCV could not open video: {src}")

    fps = cap.get(cv2.CAP_PROP_FPS) or float(DEFAULT_FPS)
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    total_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT)) or 1

    tmp_v = dst.with_name(f".{dst.stem}_vtmp.mp4")
    enc_cmd = [
        "ffmpeg",
        "-y",
        "-f",
        "rawvideo",
        "-vcodec",
        "rawvideo",
        "-pix_fmt",
        "bgr24",
        "-s",
        f"{width}x{height}",
        "-r",
        f"{fps:.4f}",
        "-i",
        "-",
        "-c:v",
        "libx264",
        "-preset",
        "fast",
        "-crf",
        "19",
        "-pix_fmt",
        "yuv420p",
        str(tmp_v),
    ]
    enc = subprocess.Popen(enc_cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    assert enc.stdin is not None

    lut = _build_dark_moody_lut(strength) if vfx_preset == VfxPreset.DARK_MOODY_GLOW else None
    flare_pt: list[float] | None = None
    rng = np.random.default_rng(42)
    idx = 0
    try:
        while True:
            ok, frame = cap.read()
            if not ok:
                break
            if vfx_preset == VfxPreset.DARK_MOODY_GLOW and lut is not None:
                processed, flare_pt = _apply_dark_moody_glow_frame(
                    frame, lut, strength, flare_pt
                )
            elif vfx_preset == VfxPreset.RGB_GLITCH:
                processed = _apply_rgb_glitch_frame(frame, idx, strength, rng)
            elif vfx_preset == VfxPreset.RADIAL_ZOOM_BLUR:
                processed = _apply_radial_zoom_blur_frame(frame, idx, total_frames, strength)
            else:
                processed = frame
            enc.stdin.write(processed.tobytes())
            idx += 1
    finally:
        cap.release()
        enc.stdin.close()
        stderr = enc.stderr.read().decode("utf-8", errors="ignore") if enc.stderr else ""
        code = enc.wait()
        if code != 0:
            tmp_v.unlink(missing_ok=True)
            raise RuntimeError(f"FFmpeg VFX encode failed (code {code}): {stderr[-1200:]}")

    _mux_audio_back(src, tmp_v, dst)
    tmp_v.unlink(missing_ok=True)
    return {
        "output_path": str(dst),
        "preset": vfx_preset.value,
        "intensity": strength,
        "frames_processed": idx,
    }


# ---------------- 3. Motion Graphics Engine (Pillow + OpenCV, RGBA Alpha) ----------------


def _load_font(size: int, preferred: str | None = None) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    font_path = find_bold_font(preferred)
    if font_path:
        try:
            return ImageFont.truetype(font_path, size=size)
        except Exception:
            pass
    return ImageFont.load_default()


def _vertical_anchor(height: int, position: str) -> int:
    mapping = {
        "top": int(height * 0.16),
        "upper_third": int(height * 0.28),
        "center": int(height * 0.50),
        "lower_third": int(height * 0.72),
        "bottom": int(height * 0.84),
    }
    return mapping.get(position, int(height * 0.50))


def _render_kinetic_text_frame(
    w: int,
    h: int,
    text: str,
    progress: float,
    t_sec: float,
    duration: float,
    style: str,
    position: str,
    font_path: str | None,
) -> np.ndarray:
    canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    draw_probe = ImageDraw.Draw(canvas)

    display_text = (text or "ANTIGEM VFX").upper()
    font_size = 96 if len(display_text) <= 14 else 72 if len(display_text) <= 22 else 54
    font = _load_font(font_size, font_path)

    # Wrap gently if wide
    lines: list[str] = []
    words = display_text.split()
    cur = ""
    max_w = int(w * 0.84)
    for word in words:
        trial = f"{cur} {word}".strip()
        bbox = draw_probe.textbbox((0, 0), trial, font=font)
        if bbox[2] - bbox[0] <= max_w or not cur:
            cur = trial
        else:
            lines.append(cur)
            cur = word
    if cur:
        lines.append(cur)
    multiline = "\n".join(lines)

    # Animate 3D pop-in overshoot + micro hover + fade out
    pop_t = min(1.0, t_sec / 0.32)
    scale = 0.25 + 0.75 * _ease_out_back(pop_t)
    scale *= 1.0 + 0.015 * math.sin(t_sec * 4.5)

    alpha = 1.0
    if t_sec < 0.10:
        alpha = t_sec / 0.10
    elif duration - t_sec < 0.25:
        alpha = max(0.0, (duration - t_sec) / 0.25)

    # Dynamic chromatic aberration split strongest on impact pop
    chroma_px = int((14.0 * max(0.25, 1.0 - pop_t)) + 4.0 + 2.5 * abs(math.sin(t_sec * 9.0)))
    if "no_chroma" in style:
        chroma_px = 0

    bbox = draw_probe.multiline_textbbox((0, 0), multiline, font=font, align="center", spacing=14)
    tw = max(1, bbox[2] - bbox[0])
    th = max(1, bbox[3] - bbox[1])

    pad = 80
    layer = Image.new("RGBA", (tw + pad * 2, th + pad * 2), (0, 0, 0, 0))
    tx = pad - bbox[0]
    ty = pad - bbox[1]

    # Soft extruded 3D drop shadow
    shadow = Image.new("RGBA", layer.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    for depth in range(8, 0, -2):
        sd.multiline_text(
            (tx + depth, ty + depth + 2),
            multiline,
            font=font,
            fill=(0, 0, 0, 150),
            align="center",
            spacing=14,
        )
    shadow = shadow.filter(ImageFilter.GaussianBlur(radius=4))
    layer = Image.alpha_composite(layer, shadow)

    # Red / Cyan chromatic aberration layers
    if chroma_px > 0:
        red_l = Image.new("RGBA", layer.size, (0, 0, 0, 0))
        cyan_l = Image.new("RGBA", layer.size, (0, 0, 0, 0))
        ImageDraw.Draw(red_l).multiline_text(
            (tx - chroma_px, ty - 1),
            multiline,
            font=font,
            fill=(255, 36, 92, 215),
            align="center",
            spacing=14,
        )
        ImageDraw.Draw(cyan_l).multiline_text(
            (tx + chroma_px, ty + 1),
            multiline,
            font=font,
            fill=(0, 240, 255, 215),
            align="center",
            spacing=14,
        )
        layer = Image.alpha_composite(layer, red_l)
        layer = Image.alpha_composite(layer, cyan_l)

    # Subtle outer glow rim
    glow = Image.new("RGBA", layer.size, (0, 0, 0, 0))
    ImageDraw.Draw(glow).multiline_text(
        (tx, ty),
        multiline,
        font=font,
        fill=(110, 235, 255, 130),
        align="center",
        spacing=14,
    )
    glow = glow.filter(ImageFilter.GaussianBlur(radius=9))
    layer = Image.alpha_composite(layer, glow)

    # Crisp white foreground face with dark stroke
    fg = Image.new("RGBA", layer.size, (0, 0, 0, 0))
    ImageDraw.Draw(fg).multiline_text(
        (tx, ty),
        multiline,
        font=font,
        fill=(255, 255, 255, 255),
        stroke_width=3,
        stroke_fill=(12, 14, 24, 245),
        align="center",
        spacing=14,
    )
    layer = Image.alpha_composite(layer, fg)

    # Scale with 3D pop-in overshoot
    new_w = max(2, int(layer.width * scale))
    new_h = max(2, int(layer.height * scale))
    scaled = layer.resize((new_w, new_h), Image.Resampling.LANCZOS)

    # Apply envelope alpha
    if alpha < 0.999:
        arr = np.array(scaled, dtype=np.float32)
        arr[:, :, 3] *= alpha
        scaled = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGBA")

    cy = _vertical_anchor(h, position)
    paste_x = (w - scaled.width) // 2
    paste_y = cy - scaled.height // 2
    canvas.alpha_composite(scaled, (paste_x, paste_y))
    return np.array(canvas, dtype=np.uint8)


def _render_hud_badge_frame(
    w: int,
    h: int,
    text: str,
    t_sec: float,
    duration: float,
    position: str,
    font_path: str | None,
) -> np.ndarray:
    canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)

    label = (text or "VFX ENGINE LIVE").upper()
    font = _load_font(40, font_path)
    bbox = draw.textbbox((0, 0), label, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]

    pad_x, pad_y = 48, 24
    bw = tw + pad_x * 2 + 36
    bh = th + pad_y * 2
    cx = w // 2
    cy = _vertical_anchor(h, position)
    x0, y0, x1, y1 = cx - bw // 2, cy - bh // 2, cx + bw // 2, cy + bh // 2

    # Slide + fade in/out
    in_p = min(1.0, t_sec / 0.25)
    out_p = min(1.0, (duration - t_sec) / 0.25)
    alpha = max(0.0, min(in_p, out_p))
    y_shift = int((1.0 - _ease_out_back(in_p)) * 28)
    y0 += y_shift
    y1 += y_shift

    # Glow backdrop
    glow = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.rounded_rectangle((x0, y0, x1, y1), radius=18, outline=(0, 240, 255, 190), width=5)
    glow = glow.filter(ImageFilter.GaussianBlur(radius=10))
    canvas = Image.alpha_composite(canvas, glow)
    draw = ImageDraw.Draw(canvas)

    # Dark glass pill
    draw.rounded_rectangle(
        (x0, y0, x1, y1),
        radius=18,
        fill=(10, 14, 24, 210),
        outline=(0, 232, 255, 240),
        width=3,
    )

    # Corner reticle ticks
    tick = 18
    accent = (255, 58, 118, 255)
    draw.line([(x0 - 8, y0 - 8), (x0 - 8 + tick, y0 - 8)], fill=accent, width=4)
    draw.line([(x0 - 8, y0 - 8), (x0 - 8, y0 - 8 + tick)], fill=accent, width=4)
    draw.line([(x1 + 8, y1 + 8), (x1 + 8 - tick, y1 + 8)], fill=accent, width=4)
    draw.line([(x1 + 8, y1 + 8), (x1 + 8, y1 + 8 - tick)], fill=accent, width=4)

    # Pulsing live dot
    dot_r = 10 + int(3 * math.sin(t_sec * 8.0))
    dot_cx, dot_cy = x0 + 38, (y0 + y1) // 2
    draw.ellipse((dot_cx - dot_r, dot_cy - dot_r, dot_cx + dot_r, dot_cy + dot_r), fill=(255, 58, 118, 255))

    # Crisp label
    draw.text(
        (x0 + 64, (y0 + y1 - th) // 2 - bbox[1]),
        label,
        font=font,
        fill=(242, 250, 255, 255),
    )

    arr = np.array(canvas, dtype=np.float32)
    arr[:, :, 3] *= alpha
    return np.clip(arr, 0, 255).astype(np.uint8)


def _render_raw_vs_final_frame(
    w: int,
    h: int,
    text: str,
    progress: float,
    font_path: str | None,
) -> np.ndarray:
    canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)

    # Smooth sweep across center region
    split_x = int(w * (0.20 + 0.60 * (0.5 - 0.5 * math.cos(progress * math.pi * 2.0))))
    font = _load_font(42, font_path)
    left_label, right_label = "RAW", "FINAL"
    if "|" in text:
        parts = [p.strip().upper() for p in text.split("|", 1)]
        if len(parts) == 2 and parts[0] and parts[1]:
            left_label, right_label = parts

    # Glowing divider line
    glow = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ImageDraw.Draw(glow).line([(split_x, 0), (split_x, h)], fill=(0, 240, 255, 220), width=14)
    glow = glow.filter(ImageFilter.GaussianBlur(radius=9))
    canvas = Image.alpha_composite(canvas, glow)
    draw = ImageDraw.Draw(canvas)
    draw.line([(split_x, 0), (split_x, h)], fill=(255, 255, 255, 255), width=4)

    # Diamond handle at center
    cy = h // 2
    r = 28
    draw.polygon(
        [(split_x, cy - r), (split_x + r, cy), (split_x, cy + r), (split_x - r, cy)],
        fill=(12, 16, 26, 245),
        outline=(0, 240, 255, 255),
    )

    # RAW & FINAL corner pills
    for label, bx, bg, border in (
        (left_label, 52, (20, 20, 28, 220), (160, 175, 195, 240)),
        (right_label, w - 260, (12, 26, 38, 225), (0, 240, 255, 255)),
    ):
        draw.rounded_rectangle((bx, 120, bx + 208, 196), radius=14, fill=bg, outline=border, width=3)
        bb = draw.textbbox((0, 0), label, font=font)
        draw.text(
            (bx + (208 - (bb[2] - bb[0])) // 2, 120 + (76 - (bb[3] - bb[1])) // 2 - bb[1]),
            label,
            font=font,
            fill=(255, 255, 255, 255),
        )

    return np.array(canvas, dtype=np.uint8)


def _render_glitch_title_frame(
    w: int,
    h: int,
    text: str,
    progress: float,
    t_sec: float,
    duration: float,
    style: str,
    position: str,
    font_path: str | None,
) -> np.ndarray:
    rgba = _render_kinetic_text_frame(
        w, h, text, progress, t_sec, duration, style or "chromatic_pop", position, font_path
    )
    frame_idx = int(t_sec * 30)
    if frame_idx % 5 in (0, 1):
        rng = np.random.default_rng(100 + frame_idx)
        for _ in range(5):
            y0 = int(rng.integers(int(h * 0.25), int(h * 0.75)))
            sh = int(rng.integers(8, 26))
            dx = int(rng.integers(-36, 37))
            rgba[y0 : y0 + sh] = np.roll(rgba[y0 : y0 + sh], dx, axis=1)
    return rgba


def render_motion_graphic_impl(
    mg_type: str,
    text: str,
    style: str = "chromatic_pop",
    duration: float = 2.5,
    fps: int = DEFAULT_FPS,
    out: str = "",
    position: str = "center",
    width: int = DEFAULT_WIDTH,
    height: int = DEFAULT_HEIGHT,
    font_path: str | None = None,
) -> dict[str, Any]:
    """Render a transparent RGBA motion graphic overlay (.mov using lossless alpha PNG codec)."""
    mtype = MotionGraphicType(mg_type)
    dur = max(0.3, min(30.0, float(duration)))
    target_fps = 60 if fps == 60 else 30
    total_frames = max(1, int(round(dur * target_fps)))
    dst = Path(out) if out else Path(f"/tmp/antigem_{mtype.value}.mov")
    if dst.suffix.lower() not in (".mov", ".mkv"):
        dst = dst.with_suffix(".mov")
    dst.parent.mkdir(parents=True, exist_ok=True)

    enc_cmd = [
        "ffmpeg",
        "-y",
        "-f",
        "rawvideo",
        "-vcodec",
        "rawvideo",
        "-pix_fmt",
        "rgba",
        "-s",
        f"{width}x{height}",
        "-r",
        str(target_fps),
        "-i",
        "-",
        "-c:v",
        "png",
        "-pix_fmt",
        "rgba",
        str(dst),
    ]
    enc = subprocess.Popen(enc_cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    assert enc.stdin is not None
    try:
        for i in range(total_frames):
            t_sec = i / float(target_fps)
            prog = i / float(max(1, total_frames - 1))
            if mtype == MotionGraphicType.KINETIC_TEXT:
                rgba = _render_kinetic_text_frame(
                    width, height, text, prog, t_sec, dur, style, position, font_path
                )
            elif mtype == MotionGraphicType.HUD_BADGE:
                rgba = _render_hud_badge_frame(
                    width, height, text, t_sec, dur, position, font_path
                )
            elif mtype == MotionGraphicType.RAW_VS_FINAL:
                rgba = _render_raw_vs_final_frame(width, height, text, prog, font_path)
            else:
                rgba = _render_glitch_title_frame(
                    width, height, text, prog, t_sec, dur, style, position, font_path
                )
            enc.stdin.write(rgba.tobytes())
    finally:
        enc.stdin.close()
        stderr = enc.stderr.read().decode("utf-8", errors="ignore") if enc.stderr else ""
        code = enc.wait()
        if code != 0:
            dst.unlink(missing_ok=True)
            raise RuntimeError(f"Motion graphic encode failed (code {code}): {stderr[-1200:]}")

    return {
        "output_path": str(dst),
        "type": mtype.value,
        "frames": total_frames,
        "duration_sec": round(dur, 4),
        "has_alpha": True,
    }


# ---------------- 4. Final 4-Track MP4 Compiler ----------------


def _normalize_video_clip(
    clip: VideoClip,
    target_w: int,
    target_h: int,
    target_fps: int,
    out_path: Path,
) -> Path:
    src = Path(clip.source_path)
    if not src.is_file():
        raise FileNotFoundError(f"Video clip source missing: {src}")

    raw_dur = clip.out_sec - clip.in_sec
    vf = (
        f"scale={target_w}:{target_h}:force_original_aspect_ratio=increase,"
        f"crop={target_w}:{target_h},fps={target_fps},format=yuv420p"
    )
    trimmed = out_path.with_name(f"{out_path.stem}_trim.mp4")
    cmd = [
        "ffmpeg",
        "-y",
        "-ss",
        f"{clip.in_sec:.4f}",
        "-t",
        f"{raw_dur:.4f}",
        "-i",
        str(src),
        "-vf",
        vf,
        "-an",
        "-c:v",
        "libx264",
        "-preset",
        "fast",
        "-crf",
        "18",
        "-pix_fmt",
        "yuv420p",
        str(trimmed),
    ]
    _run_ffmpeg(cmd)

    if clip.speed_ramps:
        segs: list[dict[str, Any]] = []
        kfs = sorted(clip.speed_ramps, key=lambda k: k.time_sec)
        if kfs[0].time_sec > 0.0:
            segs.append(
                {"start_sec": 0.0, "end_sec": min(kfs[0].time_sec, raw_dur), "speed": kfs[0].speed}
            )
        for i in range(len(kfs) - 1):
            t0 = max(0.0, min(kfs[i].time_sec, raw_dur))
            t1 = max(t0, min(kfs[i + 1].time_sec, raw_dur))
            if t1 > t0 + 0.02:
                segs.append(
                    {
                        "start_sec": t0,
                        "end_sec": t1,
                        "start_speed": kfs[i].speed,
                        "end_speed": kfs[i + 1].speed,
                        "easing": kfs[i].easing.value,
                    }
                )
        if kfs[-1].time_sec < raw_dur:
            segs.append(
                {"start_sec": kfs[-1].time_sec, "end_sec": raw_dur, "speed": kfs[-1].speed}
            )
        apply_speed_ramp_impl(str(trimmed), segs, str(out_path))
        trimmed.unlink(missing_ok=True)
    else:
        trimmed.replace(out_path)
    return out_path


def _make_black_segment(dur: float, w: int, h: int, fps: int, out_path: Path) -> Path:
    cmd = [
        "ffmpeg",
        "-y",
        "-f",
        "lavfi",
        "-i",
        f"color=c=black:s={w}x{h}:r={fps}:d={dur:.4f}",
        "-c:v",
        "libx264",
        "-preset",
        "ultrafast",
        "-pix_fmt",
        "yuv420p",
        str(out_path),
    ]
    _run_ffmpeg(cmd)
    return out_path


def render_final_mp4_impl(project_id: str, out_filename: str = "final.mp4") -> dict[str, Any]:
    """Compile all 4 timeline tracks (video, vfx, motion_graphics, audio) to 1080x1920 H.264 MP4."""
    project = load_timeline(project_id)
    proj_dir = ensure_project_dirs(project_id)
    tmp_dir = proj_dir / "tmp"
    exports_dir = proj_dir / "exports"
    vfx_dir = proj_dir / "vfx"
    mg_dir = proj_dir / "mg"

    if not project.tracks.video:
        raise ValueError(f"Project {project_id!r} has no video clips to render")

    w, h, fps = project.width, project.height, project.fps

    def _progress(stage: str, pct: int, message: str) -> None:
        emit_event(
            {
                "event": "render_progress",
                "project_id": project_id,
                "stage": stage,
                "percent": pct,
                "message": message,
            }
        )

    _progress("video", 10, "Normalizing video track clips...")
    concat_parts: list[Path] = []
    cursor = 0.0
    for idx, clip in enumerate(sorted(project.tracks.video, key=lambda c: c.start_sec)):
        gap = clip.start_sec - cursor
        if gap > 0.05:
            gap_path = tmp_dir / f"gap_{idx}.mp4"
            _make_black_segment(gap, w, h, fps, gap_path)
            concat_parts.append(gap_path)
            cursor += gap
        norm_path = tmp_dir / f"clip_{idx}_{clip.id}.mp4"
        _normalize_video_clip(clip, w, h, fps, norm_path)
        actual_dur = _media_duration(norm_path)
        concat_parts.append(norm_path)
        cursor += actual_dur

    concat_list = tmp_dir / "concat.txt"
    concat_list.write_text(
        "\n".join(f"file '{p.as_posix()}'" for p in concat_parts) + "\n",
        encoding="utf-8",
    )
    base_video = tmp_dir / "base_video.mp4"
    _run_ffmpeg(
        [
            "ffmpeg",
            "-y",
            "-f",
            "concat",
            "-safe",
            "0",
            "-i",
            str(concat_list),
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "18",
            "-pix_fmt",
            "yuv420p",
            str(base_video),
        ]
    )
    total_dur = max(0.2, _media_duration(base_video))

    # Track 2: VFX Layers composited precisely within [start_sec, end_sec]
    current_video = base_video
    if project.tracks.vfx:
        _progress("vfx", 35, f"Applying {len(project.tracks.vfx)} VFX layer(s)...")
        for idx, layer in enumerate(project.tracks.vfx):
            s0 = max(0.0, min(layer.start_sec, total_dur - 0.05))
            s1 = max(s0 + 0.05, min(layer.end_sec, total_dur))
            seg_raw = tmp_dir / f"vfx_in_{idx}.mp4"
            seg_fx = vfx_dir / f"{layer.id}_{layer.preset.value}.mp4"
            _run_ffmpeg(
                [
                    "ffmpeg",
                    "-y",
                    "-ss",
                    f"{s0:.4f}",
                    "-t",
                    f"{(s1 - s0):.4f}",
                    "-i",
                    str(current_video),
                    "-c:v",
                    "libx264",
                    "-preset",
                    "fast",
                    "-crf",
                    "18",
                    "-pix_fmt",
                    "yuv420p",
                    "-an",
                    str(seg_raw),
                ]
            )
            apply_pro_vfx_impl(
                clip=str(seg_raw),
                preset=layer.preset.value,
                intensity=layer.intensity,
                out=str(seg_fx),
                lut_path=layer.lut_path,
            )
            composited = tmp_dir / f"after_vfx_{idx}.mp4"
            _run_ffmpeg(
                [
                    "ffmpeg",
                    "-y",
                    "-i",
                    str(current_video),
                    "-itsoffset",
                    f"{s0:.4f}",
                    "-i",
                    str(seg_fx),
                    "-filter_complex",
                    (
                        f"[0:v][1:v]overlay=0:0:enable='between(t,{s0:.4f},{s1:.4f})'"
                        ":eof_action=pass[vout]"
                    ),
                    "-map",
                    "[vout]",
                    "-c:v",
                    "libx264",
                    "-preset",
                    "fast",
                    "-crf",
                    "18",
                    "-pix_fmt",
                    "yuv420p",
                    "-an",
                    str(composited),
                ]
            )
            current_video = composited

    # Track 3: Transparent Motion Graphics Overlays (pre-rendered in parallel!)
    if project.tracks.motion_graphics:
        _progress(
            "motion_graphics",
            60,
            f"Rendering {len(project.tracks.motion_graphics)} motion graphic(s) in parallel...",
        )
        import concurrent.futures

        to_render: list[tuple[Any, Path]] = []
        for mg in project.tracks.motion_graphics:
            mg_path = Path(mg.asset_path) if mg.asset_path else (mg_dir / f"{mg.id}_{mg.type.value}.mov")
            if not mg_path.is_file():
                to_render.append((mg, mg_path))

        if to_render:
            def _render_one(pair: tuple[Any, Path]) -> tuple[Any, str]:
                m, out_p = pair
                render_motion_graphic_impl(
                    mg_type=m.type.value,
                    text=m.text,
                    style=m.style,
                    duration=m.duration_sec,
                    fps=fps,
                    out=str(out_p),
                    position=m.position,
                    width=w,
                    height=h,
                )
                return m, str(out_p)

            with concurrent.futures.ThreadPoolExecutor(max_workers=min(4, len(to_render))) as pool:
                for m, rendered_str in pool.map(_render_one, to_render):
                    m.asset_path = rendered_str

        mg_inputs: list[str] = ["-i", str(current_video)]
        mg_filters: list[str] = []
        last_label = "[0:v]"
        for idx, mg in enumerate(project.tracks.motion_graphics):
            mg_path = Path(mg.asset_path) if mg.asset_path else (mg_dir / f"{mg.id}_{mg.type.value}.mov")
            mg_inputs.extend(["-itsoffset", f"{mg.start_sec:.4f}", "-i", str(mg_path)])
            out_label = f"[mg{idx}]"
            mg_filters.append(
                f"{last_label}[{idx + 1}:v]overlay=0:0:eof_action=pass"
                f":enable='between(t,{mg.start_sec:.4f},{mg.end_sec:.4f})'{out_label}"
            )
            last_label = out_label

        after_mg = tmp_dir / "after_mg.mp4"
        _run_ffmpeg(
            [
                "ffmpeg",
                "-y",
                *mg_inputs,
                "-filter_complex",
                ";".join(mg_filters),
                "-map",
                last_label,
                "-c:v",
                "libx264",
                "-preset",
                "fast",
                "-crf",
                "18",
                "-pix_fmt",
                "yuv420p",
                "-an",
                str(after_mg),
            ]
        )
        current_video = after_mg

    # Track 4: Audio mixing (BGM + VO + SFX + sidechain ducking)
    final_path = exports_dir / out_filename
    audio_clips = [a for a in project.tracks.audio if Path(a.source_path).is_file()]
    if audio_clips:
        _progress("audio", 82, f"Mixing {len(audio_clips)} audio track(s) with ducking...")
        a_inputs: list[str] = ["-i", str(current_video)]
        a_filters: list[str] = []
        bgm_labels: list[str] = []
        vo_labels: list[str] = []
        sfx_labels: list[str] = []
        duck_cfg = None

        for idx, ac in enumerate(audio_clips):
            in_idx = idx + 1
            if ac.loop:
                a_inputs.extend(["-stream_loop", "-1"])
            a_inputs.extend(["-i", ac.source_path])

            chain: list[str] = []
            if ac.out_sec is not None:
                chain.append(f"atrim=start={ac.in_sec:.4f}:end={ac.out_sec:.4f}")
            elif ac.in_sec > 0.0:
                chain.append(f"atrim=start={ac.in_sec:.4f}")
            else:
                chain.append(f"atrim=0:{total_dur:.4f}")
            chain.append("asetpts=PTS-STARTPTS")
            chain.append("aresample=48000")
            chain.append("aformat=sample_fmts=fltp:channel_layouts=stereo")
            if abs(ac.volume_db) > 0.01:
                chain.append(f"volume={ac.volume_db:.2f}dB")
            if ac.fade_in_sec > 0.01:
                chain.append(f"afade=t=in:st=0:d={ac.fade_in_sec:.3f}")
            if ac.fade_out_sec > 0.01:
                clip_len = (ac.out_sec - ac.in_sec) if ac.out_sec else total_dur
                fade_start = max(0.0, clip_len - ac.fade_out_sec)
                chain.append(f"afade=t=out:st={fade_start:.3f}:d={ac.fade_out_sec:.3f}")
            if ac.start_sec > 0.001:
                delay_ms = int(round(ac.start_sec * 1000))
                chain.append(f"adelay={delay_ms}|{delay_ms}")

            lbl = f"[aud{idx}]"
            a_filters.append(f"[{in_idx}:a]{','.join(chain)}{lbl}")
            if ac.role.value == "bgm":
                bgm_labels.append(lbl)
                if ac.ducking.enabled and duck_cfg is None:
                    duck_cfg = ac.ducking
            elif ac.role.value == "vo":
                vo_labels.append(lbl)
            else:
                sfx_labels.append(lbl)

        # Mix BGM + VO (with real sidechaincompress ducking when both exist) + SFX
        mix_inputs: list[str] = []
        if vo_labels and bgm_labels and duck_cfg is not None:
            if len(bgm_labels) == 1:
                bgm_sum = bgm_labels[0]
            else:
                a_filters.append(
                    f"{''.join(bgm_labels)}amix=inputs={len(bgm_labels)}:normalize=0[bgm_sum]"
                )
                bgm_sum = "[bgm_sum]"

            if len(vo_labels) == 1:
                a_filters.append(f"{vo_labels[0]}asplit=2[vo_sc][vo_mix]")
            else:
                a_filters.append(
                    f"{''.join(vo_labels)}amix=inputs={len(vo_labels)}:normalize=0,asplit=2[vo_sc][vo_mix]"
                )

            ratio = max(2.0, min(20.0, abs(duck_cfg.duck_db) / 2.0 + 2.0))
            a_filters.append(
                f"{bgm_sum}[vo_sc]sidechaincompress="
                f"threshold={duck_cfg.threshold:.4f}:ratio={ratio:.2f}"
                f":attack={duck_cfg.attack_ms}:release={duck_cfg.release_ms}[bgm_ducked]"
            )
            mix_inputs.extend(["[bgm_ducked]", "[vo_mix]"])
        else:
            mix_inputs.extend(bgm_labels)
            mix_inputs.extend(vo_labels)

        mix_inputs.extend(sfx_labels)
        if len(mix_inputs) == 1:
            a_filters.append(f"{mix_inputs[0]}apad=whole_dur={total_dur:.4f},atrim=0:{total_dur:.4f}[aout]")
        else:
            a_filters.append(
                f"{''.join(mix_inputs)}amix=inputs={len(mix_inputs)}:normalize=0:duration=longest,"
                f"alimiter=limit=0.95,atrim=0:{total_dur:.4f}[aout]"
            )

        _run_ffmpeg(
            [
                "ffmpeg",
                "-y",
                *a_inputs,
                "-filter_complex",
                ";".join(a_filters),
                "-map",
                "0:v:0",
                "-map",
                "[aout]",
                "-c:v",
                "libx264",
                "-preset",
                "fast",
                "-crf",
                "20",
                "-pix_fmt",
                "yuv420p",
                "-c:a",
                "aac",
                "-b:a",
                "192k",
                "-ar",
                "48000",
                "-ac",
                "2",
                "-t",
                f"{total_dur:.4f}",
                "-movflags",
                "+faststart",
                str(final_path),
            ]
        )
    else:
        _progress("export", 90, "Encoding final 1080x1920 H.264 MP4...")
        _run_ffmpeg(
            [
                "ffmpeg",
                "-y",
                "-i",
                str(current_video),
                "-c:v",
                "libx264",
                "-preset",
                "fast",
                "-crf",
                "20",
                "-pix_fmt",
                "yuv420p",
                "-movflags",
                "+faststart",
                str(final_path),
            ]
        )

    project.last_export_path = str(final_path)
    save_timeline(project, action="render_final_mp4")
    _progress("done", 100, f"Exported {final_path.name}")
    info = probe_media(final_path)
    return {
        "project_id": project_id,
        "output_path": str(final_path),
        "duration_sec": round(float(info.get("format", {}).get("duration", total_dur)), 4),
        "size_bytes": int(info.get("format", {}).get("size", 0)),
        "streams": [
            {
                "codec_type": s.get("codec_type"),
                "codec_name": s.get("codec_name"),
                "width": s.get("width"),
                "height": s.get("height"),
                "pix_fmt": s.get("pix_fmt"),
            }
            for s in info.get("streams", [])
        ],
    }


# ---------------- FastMCP Tool Registrations ----------------


@mcp.tool()
def apply_speed_ramp(
    clip: str,
    segments: list[dict[str, Any]],
    out: str,
) -> dict[str, Any]:
    """Apply smooth FFmpeg setpts speed-ramp curves to a video clip."""
    return apply_speed_ramp_impl(clip=clip, segments=segments, out=out)


@mcp.tool()
def apply_pro_vfx(
    clip: str,
    preset: str,
    intensity: float = 0.75,
    out: str = "",
    lut_path: str | None = None,
) -> dict[str, Any]:
    """Apply pro VFX preset: dark_moody_glow, rgb_glitch, radial_zoom_blur, or cinematic_lut."""
    return apply_pro_vfx_impl(
        clip=clip,
        preset=preset,
        intensity=intensity,
        out=out,
        lut_path=lut_path,
    )


@mcp.tool()
def render_motion_graphic(
    type: str,
    text: str,
    style: str = "chromatic_pop",
    duration: float = 2.5,
    fps: int = 30,
    out: str = "",
    position: str = "center",
) -> dict[str, Any]:
    """Render transparent RGBA kinetic text, HUD badge, raw_vs_final, or glitch title overlay."""
    return render_motion_graphic_impl(
        mg_type=type,
        text=text,
        style=style,
        duration=duration,
        fps=fps,
        out=out,
        position=position,
    )


@mcp.tool()
def render_final_mp4(project_id: str, out_filename: str = "final.mp4") -> dict[str, Any]:
    """Compile all 4 tracks and export 1080x1920 H.264 yuv420p MP4."""
    return render_final_mp4_impl(project_id=project_id, out_filename=out_filename)


if __name__ == "__main__":
    mcp.run()
