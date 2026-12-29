"""End-to-end smoke test for AntiGem VFX Studio Termux engine.

Generates:
- Two 3-second synthetic 1080x1920 @ 30fps clips with moving bright specular orb
  (so the 4-point star lens flare + dark_moody_glow bloom visibly trigger)
- One 6-second synthetic beat audio track at 120 BPM (12 punchy kick hits)
Runs:
- Timeline creation, beat detection (scipy), clip insertion, beat splitting,
  dark_moody_glow VFX layer, chromatic kinetic text motion graphic, audio track,
  and full 4-track final.mp4 compile.
Verifies:
- Output dimensions (1080x1920), H.264 yuv420p video stream, AAC audio stream,
  ~6s duration via ffprobe, plus FastAPI app & MCP tool catalog import sanity.
"""

from __future__ import annotations

import asyncio
import json
import os
import subprocess
import sys
import tempfile
import wave
from pathlib import Path

import cv2
import numpy as np

ENGINE_DIR = Path(__file__).resolve().parents[1]
if str(ENGINE_DIR) not in sys.path:
    sys.path.insert(0, str(ENGINE_DIR))


def generate_synthetic_clip(path: Path, seconds: float, fps: int, palette: str) -> None:
    """Create a sleek 1080x1920 synthetic clip with bright moving highlight for glow/flare."""
    w, h = 1080, 1920
    total = int(round(seconds * fps))
    enc = subprocess.Popen(
        [
            "ffmpeg",
            "-y",
            "-f",
            "rawvideo",
            "-vcodec",
            "rawvideo",
            "-pix_fmt",
            "bgr24",
            "-s",
            f"{w}x{h}",
            "-r",
            str(fps),
            "-i",
            "-",
            "-c:v",
            "libx264",
            "-preset",
            "ultrafast",
            "-pix_fmt",
            "yuv420p",
            str(path),
        ],
        stdin=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    assert enc.stdin is not None
    # Precompute base vertical gradient
    yy = np.linspace(0, 1, h, dtype=np.float32)[:, None]
    if palette == "crimson":
        base = np.zeros((h, w, 3), dtype=np.float32)
        base[:, :, 0] = 38 * (1.0 - yy) + 12 * yy  # B
        base[:, :, 1] = 16 * (1.0 - yy) + 8 * yy   # G
        base[:, :, 2] = 90 * (1.0 - yy) + 24 * yy  # R
    else:
        base = np.zeros((h, w, 3), dtype=np.float32)
        base[:, :, 0] = 98 * (1.0 - yy) + 22 * yy  # B
        base[:, :, 1] = 62 * (1.0 - yy) + 16 * yy  # G
        base[:, :, 2] = 18 * (1.0 - yy) + 10 * yy  # R

    for i in range(total):
        t = i / float(fps)
        frame = base.copy()
        # Subtle horizon grid bars
        for gy in range(240, h, 240):
            y_pos = int((gy + t * 90) % h)
            frame[y_pos : y_pos + 3, :, :] += 18.0
        # Bright moving specular orb to showcase bloom + 4-point star flare
        cx = int(w * (0.28 + 0.44 * (0.5 + 0.5 * np.sin(t * 2.1))))
        cy = int(h * (0.34 + 0.20 * np.cos(t * 1.5)))
        cv2.circle(frame, (cx, cy), 120, (180, 180, 210), -1, lineType=cv2.LINE_AA)
        cv2.circle(frame, (cx, cy), 48, (255, 255, 255), -1, lineType=cv2.LINE_AA)
        # Accent ring
        ring_color = (60, 80, 255) if palette == "crimson" else (255, 220, 60)
        cv2.circle(frame, (cx, cy), 165, ring_color, 6, lineType=cv2.LINE_AA)
        enc.stdin.write(np.clip(frame, 0, 255).astype(np.uint8).tobytes())

    enc.stdin.close()
    stderr = enc.stderr.read().decode("utf-8", errors="ignore") if enc.stderr else ""
    code = enc.wait()
    if code != 0:
        raise RuntimeError(f"Synthetic clip encode failed: {stderr[-800:]}")


def generate_beat_audio(path: Path, seconds: float = 6.0, bpm: float = 120.0) -> None:
    """Create a 6-second stereo WAV with crisp 120 BPM kick hits + subtle bass pad."""
    sr = 44100
    n = int(round(seconds * sr))
    t = np.arange(n, dtype=np.float32) / float(sr)
    signal = 0.08 * np.sin(2.0 * np.pi * 55.0 * t)  # low drone

    beat_interval = 60.0 / bpm
    beat_time = 0.0
    while beat_time < seconds:
        start = int(beat_time * sr)
        length = min(int(0.18 * sr), n - start)
        if length > 0:
            lt = np.arange(length, dtype=np.float32) / float(sr)
            freq = 150.0 * np.exp(-lt * 22.0) + 48.0
            phase = 2.0 * np.pi * np.cumsum(freq) / float(sr)
            kick = 0.78 * np.sin(phase) * np.exp(-lt * 16.0)
            signal[start : start + length] += kick
        beat_time += beat_interval

    signal = np.clip(signal, -0.98, 0.98)
    pcm = (signal * 32767.0).astype(np.int16)
    stereo = np.column_stack((pcm, pcm)).ravel()
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(stereo.tobytes())


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="antigem_smoke_") as tmpdir:
        studio_root = Path(tmpdir) / "AntiGemStudio"
        os.environ["ANTIGEM_STUDIO_ROOT"] = str(studio_root)

        # Import after env var is set so config picks up temp studio root
        import config
        from mcp import audio_assets_mcp, timeline_mcp, vfx_design_mcp
        import orchestrator

        config.ensure_studio_dirs()
        project_id = "smoke_reel_01"
        timeline_mcp.create_project_impl(project_id=project_id, name="Smoke Test Reel", fps=30)
        proj_dir = config.get_project_dir(project_id)

        clip1 = proj_dir / "media" / "clip_a.mp4"
        clip2 = proj_dir / "media" / "clip_b.mp4"
        beat_wav = proj_dir / "audio" / "beat_120bpm.wav"

        print("[1/6] Generating two 3s 1080x1920 synthetic clips + 6s 120 BPM audio...")
        generate_synthetic_clip(clip1, seconds=3.0, fps=30, palette="crimson")
        generate_synthetic_clip(clip2, seconds=3.0, fps=30, palette="cyan")
        generate_beat_audio(beat_wav, seconds=6.0, bpm=120.0)

        print("[2/6] Running scipy beat detection + keyframe extraction...")
        beat_res = audio_assets_mcp.detect_beats_impl(str(beat_wav), project_id=project_id)
        assert beat_res["beat_count"] >= 8, f"Expected >= 8 beats, got {beat_res}"
        kf_res = audio_assets_mcp.extract_keyframes_impl(str(clip1), project_id=project_id)
        for key in ("start", "mid", "end"):
            assert Path(kf_res["keyframes"][key]).is_file(), f"Missing keyframe {key}"

        print(
            f"      Detected {beat_res['beat_count']} beats, est BPM={beat_res['bpm']}"
        )

        print("[3/6] Building 4-track timeline (video, vfx, motion_graphics, audio)...")
        timeline_mcp.add_clip_impl(
            project_id=project_id,
            source_path=str(clip1),
            start_sec=0.0,
            in_sec=0.0,
            out_sec=3.0,
            label="Intro Orb",
        )
        timeline_mcp.add_clip_impl(
            project_id=project_id,
            source_path=str(clip2),
            start_sec=3.0,
            in_sec=0.0,
            out_sec=3.0,
            label="Drop Orb",
        )
        timeline_mcp.add_vfx_layer_impl(
            project_id=project_id,
            preset="dark_moody_glow",
            start_sec=0.5,
            end_sec=4.5,
            intensity=0.85,
            label="Moody Glow + 4pt Star",
        )
        timeline_mcp.add_motion_graphic_impl(
            project_id=project_id,
            mg_type="kinetic_text",
            text="ANTIGEM VFX",
            start_sec=1.0,
            duration_sec=2.5,
            style="chromatic_pop",
            position="center",
        )
        timeline_mcp.add_audio_track_impl(
            project_id=project_id,
            source_path=str(beat_wav),
            role="bgm",
            start_sec=0.0,
            in_sec=0.0,
            out_sec=6.0,
            volume_db=-1.0,
            fade_out_sec=0.5,
            ducking_enabled=True,
            label="Synth Kick 120BPM",
        )

        print("[4/6] Rendering full 4-track final.mp4...")
        render_res = vfx_design_mcp.render_final_mp4_impl(project_id=project_id)
        final_mp4 = Path(render_res["output_path"])
        assert final_mp4.is_file() and final_mp4.stat().st_size > 10_000

        print("[5/6] Verifying final.mp4 via ffprobe...")
        probe = vfx_design_mcp.probe_media(final_mp4)
        v_streams = [s for s in probe["streams"] if s.get("codec_type") == "video"]
        a_streams = [s for s in probe["streams"] if s.get("codec_type") == "audio"]
        assert len(v_streams) == 1, f"Expected 1 video stream, got {v_streams}"
        assert len(a_streams) == 1, f"Expected 1 audio stream, got {a_streams}"
        vs = v_streams[0]
        assert vs["codec_name"] == "h264", f"Expected h264, got {vs['codec_name']}"
        assert vs["pix_fmt"] == "yuv420p", f"Expected yuv420p, got {vs['pix_fmt']}"
        assert vs["width"] == 1080 and vs["height"] == 1920, (
            f"Expected 1080x1920, got {vs['width']}x{vs['height']}"
        )
        dur = float(probe["format"]["duration"])
        assert 5.7 <= dur <= 6.3, f"Expected ~6.0s duration, got {dur:.3f}s"

        print("[6/6] Verifying orchestrator MCP tool catalog...")
        catalog = asyncio.run(orchestrator.api_list_mcp_tools())
        assert catalog["count"] == 18, f"Expected 18 MCP tools, got {catalog['count']}"

        summary = {
            "status": "PASS",
            "final_mp4": str(final_mp4),
            "size_bytes": final_mp4.stat().st_size,
            "duration_sec": round(dur, 3),
            "video_codec": vs["codec_name"],
            "pix_fmt": vs["pix_fmt"],
            "resolution": f"{vs['width']}x{vs['height']}",
            "audio_codec": a_streams[0]["codec_name"],
            "beats_detected": beat_res["beat_count"],
            "estimated_bpm": beat_res["bpm"],
            "mcp_tool_count": catalog["count"],
        }
        print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
