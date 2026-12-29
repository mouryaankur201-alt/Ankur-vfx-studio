"""Starter raw-material pack generator for AntiGem VFX Studio.

Synthesizes royalty-free local assets inside /sdcard/AntiGemStudio/assets/ so
every fresh Termux install immediately has pro LUTs, motivated SFX, and beat loops:
- LUTs (.cube): teal_orange_moody, cyber_neon_contrast, film_matte_noir
- SFX (.wav): whoosh_fast, bass_drop_hit, glitch_burst, riser_tension, shutter_click, sub_boom
- Beat loops (.wav): trap_128bpm, lofi_90bpm
"""

from __future__ import annotations

import wave
from pathlib import Path
from typing import Any

import numpy as np

from config import LUTS_DIR, SFX_DIR, ensure_studio_dirs

SR = 44100


def _write_stereo_wav(path: Path, mono: np.ndarray) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    clean = np.nan_to_num(mono, nan=0.0, posinf=0.97, neginf=-0.97)
    clipped = np.clip(clean, -0.97, 0.97)
    pcm = (clipped * 32767.0).astype(np.int16)
    stereo = np.column_stack((pcm, pcm)).ravel()
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(stereo.tobytes())


def _write_lut(path: Path, title: str, transform_fn) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    size = 17
    lines = [
        f'TITLE "{title}"',
        f"LUT_3D_SIZE {size}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
    ]
    for bi in range(size):
        b = bi / (size - 1)
        for gi in range(size):
            g = gi / (size - 1)
            for ri in range(size):
                r = ri / (size - 1)
                rr, gg, bb = transform_fn(r, g, b)
                lines.append(f"{rr:.5f} {gg:.5f} {bb:.5f}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def _clamp(x: float) -> float:
    return max(0.0, min(1.0, x))


def _lut_teal_orange(r: float, g: float, b: float) -> tuple[float, float, float]:
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    c = lambda x: _clamp((x - 0.5) * 1.18 + 0.47)
    rr, gg, bb = c(r), c(g), c(b)
    sh = (1.0 - luma) ** 1.6
    hi = luma ** 1.4
    return (
        _clamp(rr - 0.05 * sh + 0.08 * hi),
        _clamp(gg + 0.01 * sh + 0.02 * hi),
        _clamp(bb + 0.07 * sh - 0.06 * hi),
    )


def _lut_cyber_neon(r: float, g: float, b: float) -> tuple[float, float, float]:
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    c = lambda x: _clamp((x - 0.5) * 1.28 + 0.45)
    rr, gg, bb = c(r), c(g), c(b)
    sh = (1.0 - luma) ** 1.8
    hi = luma ** 1.5
    return (
        _clamp(rr + 0.06 * hi - 0.04 * sh),
        _clamp(gg - 0.05 * sh + 0.05 * hi),
        _clamp(bb + 0.12 * sh + 0.06 * hi),
    )


def _lut_film_matte_noir(r: float, g: float, b: float) -> tuple[float, float, float]:
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    # Desaturated moody noir with lifted matte black floor
    mix = lambda x: _clamp(0.05 + 0.88 * ((x * 0.42 + luma * 0.58) ** 1.08))
    return (mix(r) * 1.02, mix(g) * 1.00, mix(b) * 0.98)


def _sfx_whoosh(rng: np.random.Generator) -> np.ndarray:
    dur = 0.65
    n = int(dur * SR)
    t = np.linspace(0.0, dur, n, dtype=np.float32)
    noise = rng.normal(0.0, 1.0, n).astype(np.float32)
    env = np.maximum(0.0, np.sin(np.pi * (t / dur))) ** 2.2
    # Sweep resonant tone + filtered noise texture
    freq = 180.0 + 1800.0 * (t / dur) ** 2.0
    sweep = np.sin(2.0 * np.pi * np.cumsum(freq) / SR)
    smooth = np.convolve(noise, np.ones(18, dtype=np.float32) / 18.0, mode="same")
    return (0.72 * smooth + 0.22 * sweep) * env * 0.9


def _sfx_bass_drop(rng: np.random.Generator) -> np.ndarray:
    dur = 1.25
    n = int(dur * SR)
    t = np.linspace(0.0, dur, n, dtype=np.float32)
    freq = 190.0 * np.exp(-t * 3.8) + 34.0
    phase = 2.0 * np.pi * np.cumsum(freq) / SR
    sub = np.sin(phase) * np.exp(-t * 2.1)
    punch = rng.normal(0.0, 0.35, n).astype(np.float32) * np.exp(-t * 28.0)
    return np.tanh((sub + punch) * 1.6) * 0.9


def _sfx_glitch_burst(rng: np.random.Generator) -> np.ndarray:
    dur = 0.45
    n = int(dur * SR)
    out = np.zeros(n, dtype=np.float32)
    chunk = 1100
    for i in range(0, n, chunk):
        end = min(n, i + chunk)
        if rng.random() > 0.35:
            f = float(rng.uniform(220.0, 3200.0))
            lt = np.arange(end - i, dtype=np.float32) / SR
            out[i:end] = np.sign(np.sin(2.0 * np.pi * f * lt)) * 0.35 + rng.normal(0.0, 0.25, end - i)
    return out * np.linspace(1.0, 0.15, n, dtype=np.float32)


def _sfx_riser(rng: np.random.Generator) -> np.ndarray:
    dur = 2.0
    n = int(dur * SR)
    t = np.linspace(0.0, dur, n, dtype=np.float32)
    prog = t / dur
    freq = 120.0 * (2.0 ** (prog * 3.8))
    tone = np.sin(2.0 * np.pi * np.cumsum(freq) / SR)
    noise = np.convolve(rng.normal(0.0, 0.5, n).astype(np.float32), np.ones(12) / 12.0, mode="same")
    env = (prog ** 2.2) * np.where(t > dur - 0.05, (dur - t) / 0.05, 1.0)
    return (0.55 * tone + 0.45 * noise) * env * 0.85


def _sfx_shutter(rng: np.random.Generator) -> np.ndarray:
    dur = 0.18
    n = int(dur * SR)
    t = np.linspace(0.0, dur, n, dtype=np.float32)
    click1 = rng.normal(0.0, 1.0, n).astype(np.float32) * np.exp(-t * 95.0)
    click2 = rng.normal(0.0, 0.8, n).astype(np.float32) * np.exp(-np.maximum(0.0, t - 0.055) * 85.0) * (t >= 0.055)
    return (click1 + click2) * 0.85


def _sfx_sub_boom() -> np.ndarray:
    dur = 1.6
    n = int(dur * SR)
    t = np.linspace(0.0, dur, n, dtype=np.float32)
    freq = 92.0 * np.exp(-t * 2.5) + 30.0
    return np.tanh(np.sin(2.0 * np.pi * np.cumsum(freq) / SR) * np.exp(-t * 1.9) * 1.5) * 0.9


def _beat_loop(seconds: float, bpm: float, style: str, rng: np.random.Generator) -> np.ndarray:
    n = int(seconds * SR)
    t = np.arange(n, dtype=np.float32) / SR
    sig = 0.07 * np.sin(2.0 * np.pi * (55.0 if style == "trap" else 65.4) * t)
    step_sec = (60.0 / bpm) / 2.0  # eighth notes
    step = 0
    cursor = 0.0
    while cursor < seconds:
        s = int(cursor * SR)
        # Kick on strong beats
        if (style == "trap" and step % 4 in (0, 3)) or (style == "lofi" and step % 4 == 0):
            klen = min(int(0.22 * SR), n - s)
            lt = np.arange(klen, dtype=np.float32) / SR
            kf = (165.0 if style == "trap" else 120.0) * np.exp(-lt * 20.0) + 46.0
            sig[s : s + klen] += 0.72 * np.sin(2.0 * np.pi * np.cumsum(kf) / SR) * np.exp(-lt * 13.0)
        # Snare / clap on beats 2 & 4
        if step % 4 == 2:
            slen = min(int(0.14 * SR), n - s)
            lt = np.arange(slen, dtype=np.float32) / SR
            sig[s : s + slen] += rng.normal(0.0, 0.35, slen).astype(np.float32) * np.exp(-lt * 24.0)
        # Hi-hats
        hlen = min(int(0.045 * SR), n - s)
        lt = np.arange(hlen, dtype=np.float32) / SR
        hat_amp = 0.14 if style == "trap" else 0.07
        sig[s : s + hlen] += rng.normal(0.0, hat_amp, hlen).astype(np.float32) * np.exp(-lt * 80.0)
        step += 1
        cursor += step_sec
    return np.tanh(sig * 1.15) * 0.9


def generate_starter_pack(overwrite: bool = False) -> dict[str, Any]:
    """Generate starter LUTs, motivated SFX, and beat loops locally."""
    ensure_studio_dirs()
    rng = np.random.default_rng(2026)
    created: list[str] = []

    luts = [
        ("teal_orange_moody.cube", "AntiGem Teal Orange Moody", _lut_teal_orange),
        ("cyber_neon_contrast.cube", "AntiGem Cyber Neon Contrast", _lut_cyber_neon),
        ("film_matte_noir.cube", "AntiGem Film Matte Noir", _lut_film_matte_noir),
    ]
    for fname, title, fn in luts:
        path = LUTS_DIR / fname
        if overwrite or not path.is_file():
            _write_lut(path, title, fn)
            created.append(str(path))

    sfx_specs = [
        ("whoosh_fast.wav", lambda: _sfx_whoosh(rng)),
        ("bass_drop_hit.wav", lambda: _sfx_bass_drop(rng)),
        ("glitch_burst.wav", lambda: _sfx_glitch_burst(rng)),
        ("riser_tension.wav", lambda: _sfx_riser(rng)),
        ("shutter_click.wav", lambda: _sfx_shutter(rng)),
        ("sub_boom.wav", _sfx_sub_boom),
        ("trap_128bpm.wav", lambda: _beat_loop(8.0, 128.0, "trap", rng)),
        ("lofi_90bpm.wav", lambda: _beat_loop(8.0, 90.0, "lofi", rng)),
    ]
    for fname, builder in sfx_specs:
        path = SFX_DIR / fname
        if overwrite or not path.is_file():
            _write_stereo_wav(path, builder())
            created.append(str(path))

    return {
        "created_count": len(created),
        "created": created,
        "luts_dir": str(LUTS_DIR),
        "sfx_dir": str(SFX_DIR),
    }
