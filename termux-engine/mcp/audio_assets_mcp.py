"""Audio analysis, keyframes, Hindi/Hinglish Edge-TTS voiceover, and local SFX MCP server."""

from __future__ import annotations

import asyncio
import subprocess
import tempfile
import wave
from pathlib import Path
from typing import Any

import numpy as np
from fastmcp import FastMCP
from scipy.signal import find_peaks

from config import FONTS_DIR, LUTS_DIR, SFX_DIR, ensure_project_dirs
from mcp.timeline_mcp import add_motion_graphic_impl, set_beat_markers_impl
from mcp.vfx_design_mcp import probe_media

mcp = FastMCP("AntiGemAudioAssets")

AUDIO_EXTS = {".wav", ".mp3", ".m4a", ".ogg", ".flac", ".aac"}


def _duration_of(path: Path) -> float:
    try:
        info = probe_media(path)
        return float(info.get("format", {}).get("duration", 0.0))
    except Exception:
        return 0.0


def extract_keyframes_impl(
    video_path: str,
    out_dir: str | None = None,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Extract start, mid, and end PNG keyframes for Flow/Vids scene transitions."""
    src = Path(video_path)
    if not src.is_file():
        raise FileNotFoundError(f"Video not found: {src}")

    if out_dir:
        target_dir = Path(out_dir)
    elif project_id:
        target_dir = ensure_project_dirs(project_id) / "keyframes"
    else:
        target_dir = src.parent / f"{src.stem}_keyframes"
    target_dir.mkdir(parents=True, exist_ok=True)

    duration = max(0.2, _duration_of(src))
    timestamps = {
        "start": min(0.05, duration * 0.05),
        "mid": duration * 0.5,
        "end": max(0.05, duration - 0.12),
    }

    outputs: dict[str, str] = {}
    for label, ts in timestamps.items():
        dst = target_dir / f"{src.stem}_{label}.png"
        cmd = [
            "ffmpeg",
            "-y",
            "-ss",
            f"{ts:.4f}",
            "-i",
            str(src),
            "-frames:v",
            "1",
            str(dst),
        ]
        proc = subprocess.run(cmd, capture_output=True, text=True)
        if proc.returncode != 0:
            raise RuntimeError(f"Keyframe extract failed at {ts}s: {proc.stderr[-800:]}")
        outputs[label] = str(dst)

    return {
        "source": str(src),
        "duration_sec": round(duration, 4),
        "keyframes": outputs,
    }


def detect_beats_impl(
    audio_path: str,
    min_bpm: float = 70.0,
    max_bpm: float = 180.0,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Detect beats using FFmpeg mono WAV conversion + scipy.signal.find_peaks (zero librosa/numba)."""
    src = Path(audio_path)
    if not src.is_file():
        raise FileNotFoundError(f"Audio file not found: {src}")

    sr = 22050
    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tmp:
        wav_path = Path(tmp.name)

    try:
        cmd = [
            "ffmpeg",
            "-y",
            "-i",
            str(src),
            "-ac",
            "1",
            "-ar",
            str(sr),
            "-sample_fmt",
            "s16",
            str(wav_path),
        ]
        proc = subprocess.run(cmd, capture_output=True, text=True)
        if proc.returncode != 0:
            raise RuntimeError(f"FFmpeg WAV convert failed: {proc.stderr[-800:]}")

        with wave.open(str(wav_path), "rb") as wf:
            frames = wf.readframes(wf.getnframes())
            samples = np.frombuffer(frames, dtype=np.int16).astype(np.float32) / 32768.0
    finally:
        wav_path.unlink(missing_ok=True)

    duration = len(samples) / float(sr)
    if len(samples) < sr // 4:
        return {"beats": [], "bpm": None, "duration_sec": round(duration, 4)}

    # Frame-based RMS + positive energy onset envelope (high sensitivity to kicks/claps)
    hop = 256
    win = 1024
    num_frames = max(1, (len(samples) - win) // hop)
    padded = np.lib.stride_tricks.sliding_window_view(samples, win)[::hop][:num_frames]
    window_fn = np.hanning(win).astype(np.float32)
    rms = np.sqrt(np.mean((padded * window_fn) ** 2, axis=1) + 1e-10)
    # Positive derivative (spectral/energy flux onset)
    onset = np.maximum(0.0, np.diff(rms, prepend=rms[0]))
    envelope = 0.35 * (rms / (np.max(rms) + 1e-9)) + 0.65 * (onset / (np.max(onset) + 1e-9))

    # Mild Gaussian-like smoothing over 5 frames
    kernel = np.array([0.1, 0.2, 0.4, 0.2, 0.1], dtype=np.float32)
    smooth = np.convolve(envelope, kernel, mode="same")

    min_distance_frames = max(1, int((60.0 / max(40.0, max_bpm)) * sr / hop))
    threshold = float(np.mean(smooth) + 0.85 * np.std(smooth))
    peaks, props = find_peaks(
        smooth,
        distance=min_distance_frames,
        height=max(0.18, threshold),
        prominence=0.08,
    )

    peak_heights = props.get("peak_heights", np.ones(len(peaks), dtype=np.float32))
    max_h = float(np.max(peak_heights)) if len(peak_heights) else 1.0
    beats = [
        {
            "time_sec": round((int(p) * hop) / float(sr), 4),
            "strength": round(float(h / (max_h + 1e-9)), 3),
            "label": f"B{idx + 1}",
        }
        for idx, (p, h) in enumerate(zip(peaks, peak_heights))
    ]

    bpm: float | None = None
    if len(beats) >= 2:
        intervals = np.diff([b["time_sec"] for b in beats])
        valid = intervals[(intervals >= 60.0 / max_bpm) & (intervals <= 60.0 / min_bpm)]
        if len(valid) > 0:
            bpm = round(float(60.0 / np.median(valid)), 2)

    if project_id:
        set_beat_markers_impl(project_id=project_id, beats=beats, bpm=bpm)

    return {
        "source": str(src),
        "duration_sec": round(duration, 4),
        "bpm": bpm,
        "beat_count": len(beats),
        "beats": beats,
    }


def generate_voiceover_impl(
    text: str,
    voice: str = "hi-IN-MadhurNeural",
    rate: str = "+0%",
    pitch: str = "+0Hz",
    out: str | None = None,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Generate Hindi/Hinglish voiceover MP3 via edge-tts."""
    import edge_tts

    if not text.strip():
        raise ValueError("Voiceover text cannot be empty")

    if out:
        dst = Path(out)
    elif project_id:
        dst = ensure_project_dirs(project_id) / "audio" / "voiceover.mp3"
    else:
        dst = Path("/tmp/antigem_voiceover.mp3")
    dst.parent.mkdir(parents=True, exist_ok=True)

    async def _synth() -> None:
        communicate = edge_tts.Communicate(text=text, voice=voice, rate=rate, pitch=pitch)
        await communicate.save(str(dst))

    try:
        asyncio.get_running_loop()
        # Running inside an active async event loop: execute in a dedicated thread loop.
        import concurrent.futures

        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
            pool.submit(lambda: asyncio.run(_synth())).result()
    except RuntimeError:
        asyncio.run(_synth())

    return {
        "output_path": str(dst),
        "voice": voice,
        "duration_sec": round(_duration_of(dst), 4),
        "size_bytes": dst.stat().st_size if dst.is_file() else 0,
    }


def list_local_sfx_impl() -> dict[str, Any]:
    """List local SFX audio files, LUTs, and fonts in /sdcard/AntiGemStudio/assets."""
    sfx_items: list[dict[str, Any]] = []
    if SFX_DIR.is_dir():
        for f in sorted(SFX_DIR.rglob("*")):
            if f.is_file() and f.suffix.lower() in AUDIO_EXTS:
                sfx_items.append(
                    {
                        "name": f.name,
                        "path": str(f),
                        "size_bytes": f.stat().st_size,
                        "duration_sec": round(_duration_of(f), 3),
                    }
                )

    luts = [
        {"name": f.name, "path": str(f)}
        for f in sorted(LUTS_DIR.glob("*.cube"))
    ] if LUTS_DIR.is_dir() else []

    fonts = [
        {"name": f.name, "path": str(f)}
        for f in sorted(FONTS_DIR.glob("*.[ot]tf"))
    ] if FONTS_DIR.is_dir() else []

    return {"sfx": sfx_items, "luts": luts, "fonts": fonts}


# ---------------- FastMCP Tool Registrations ----------------


@mcp.tool()
def extract_keyframes(
    video_path: str,
    out_dir: str | None = None,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Extract start, mid, and end PNG frames from a clip for Flow/Vids transitions."""
    return extract_keyframes_impl(video_path=video_path, out_dir=out_dir, project_id=project_id)


@mcp.tool()
def detect_beats(
    audio_path: str,
    min_bpm: float = 70.0,
    max_bpm: float = 180.0,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Detect music beats using FFmpeg mono WAV + scipy.signal.find_peaks (no librosa)."""
    return detect_beats_impl(
        audio_path=audio_path,
        min_bpm=min_bpm,
        max_bpm=max_bpm,
        project_id=project_id,
    )


@mcp.tool()
def generate_voiceover(
    text: str,
    voice: str = "hi-IN-MadhurNeural",
    rate: str = "+0%",
    pitch: str = "+0Hz",
    out: str | None = None,
    project_id: str | None = None,
) -> dict[str, Any]:
    """Synthesize Hindi/Hinglish voiceover using Microsoft Edge TTS."""
    return generate_voiceover_impl(
        text=text,
        voice=voice,
        rate=rate,
        pitch=pitch,
        out=out,
        project_id=project_id,
    )


def _group_word_timings(
    word_events: list[tuple[float, float, str]],
    words_per_chunk: int = 3,
) -> list[dict[str, Any]]:
    chunks: list[dict[str, Any]] = []
    chunk_size = max(1, min(6, int(words_per_chunk)))
    for i in range(0, len(word_events), chunk_size):
        grp = word_events[i : i + chunk_size]
        start = grp[0][0]
        end = max(start + 0.35, grp[-1][1])
        chunks.append(
            {
                "text": " ".join(w for _, _, w in grp),
                "start_sec": round(start, 3),
                "duration_sec": round(end - start, 3),
            }
        )
    return chunks


def generate_word_captions_impl(
    text: str,
    project_id: str,
    voice: str = "hi-IN-MadhurNeural",
    start_offset_sec: float = 0.0,
    words_per_chunk: int = 3,
    position: str = "lower_third",
    out_audio: str | None = None,
) -> dict[str, Any]:
    """Generate Hindi/Hinglish VO + word-by-word kinetic caption layers via edge-tts WordBoundary."""
    import edge_tts

    if not text.strip():
        raise ValueError("Caption text cannot be empty")

    proj_dir = ensure_project_dirs(project_id)
    audio_dst = Path(out_audio) if out_audio else (proj_dir / "audio" / "vo_captioned.mp3")
    audio_dst.parent.mkdir(parents=True, exist_ok=True)
    events: list[tuple[float, float, str]] = []

    async def _run_stream() -> None:
        comm = edge_tts.Communicate(text=text, voice=voice, boundary="WordBoundary")
        with audio_dst.open("wb") as fp:
            async for chunk in comm.stream():
                ctype = chunk.get("type")
                if ctype == "audio":
                    fp.write(chunk["data"])
                elif ctype == "WordBoundary":
                    # Edge-TTS offset/duration are in 100-nanosecond ticks.
                    st = float(chunk.get("offset", 0)) / 10_000_000.0
                    du = float(chunk.get("duration", 2_500_000)) / 10_000_000.0
                    word = str(chunk.get("text", "")).strip()
                    if word:
                        events.append((start_offset_sec + st, start_offset_sec + st + max(0.12, du), word))

    try:
        asyncio.get_running_loop()
        import concurrent.futures

        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
            pool.submit(lambda: asyncio.run(_run_stream())).result()
    except RuntimeError:
        asyncio.run(_run_stream())

    dur = max(0.8, _duration_of(audio_dst))
    if not events:
        words = [w for w in text.split() if w.strip()]
        step = dur / max(1, len(words))
        events = [
            (start_offset_sec + i * step, start_offset_sec + (i + 1) * step, w)
            for i, w in enumerate(words)
        ]

    chunks = _group_word_timings(events, words_per_chunk=words_per_chunk)
    created_ids: list[str] = []
    for ch in chunks:
        res = add_motion_graphic_impl(
            project_id=project_id,
            mg_type="kinetic_text",
            text=ch["text"],
            start_sec=ch["start_sec"],
            duration_sec=ch["duration_sec"],
            style="chromatic_pop",
            position=position,
        )
        created_ids.append(res["motion_graphic"]["id"])

    return {
        "ok": True,
        "audio_path": str(audio_dst),
        "audio_duration_sec": round(dur, 3),
        "caption_count": len(chunks),
        "captions": chunks,
        "layer_ids": created_ids,
    }


@mcp.tool()
def generate_word_captions(
    text: str,
    project_id: str,
    voice: str = "hi-IN-MadhurNeural",
    start_offset_sec: float = 0.0,
    words_per_chunk: int = 3,
    position: str = "lower_third",
) -> dict[str, Any]:
    """Generate Hindi/Hinglish VO plus word-by-word kinetic caption layers on the timeline."""
    return generate_word_captions_impl(
        text=text,
        project_id=project_id,
        voice=voice,
        start_offset_sec=start_offset_sec,
        words_per_chunk=words_per_chunk,
        position=position,
    )


@mcp.tool()
def list_local_sfx() -> dict[str, Any]:
    """List local SFX audio clips, LUT .cube files, and custom fonts."""
    return list_local_sfx_impl()


if __name__ == "__main__":
    mcp.run()
