"""Shared filesystem paths and runtime configuration for AntiGem VFX Engine."""

from __future__ import annotations

import os
from pathlib import Path

HOST: str = os.environ.get("ANTIGEM_HOST", "127.0.0.1")
PORT: int = int(os.environ.get("ANTIGEM_PORT", "8765"))

STUDIO_ROOT: Path = Path(
    os.environ.get("ANTIGEM_STUDIO_ROOT", "/sdcard/AntiGemStudio")
).expanduser()

PROJECTS_DIR: Path = STUDIO_ROOT / "projects"
ASSETS_DIR: Path = STUDIO_ROOT / "assets"
LUTS_DIR: Path = ASSETS_DIR / "luts"
SFX_DIR: Path = ASSETS_DIR / "sfx"
FONTS_DIR: Path = ASSETS_DIR / "fonts"

DEFAULT_WIDTH = 1080
DEFAULT_HEIGHT = 1920
DEFAULT_FPS = 30

ALLOWED_FONT_CANDIDATES: tuple[str, ...] = (
    "/system/fonts/Roboto-Bold.ttf",
    "/system/fonts/Roboto-Black.ttf",
    "/system/fonts/NotoSans-Bold.ttf",
    "/system/fonts/DroidSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    "/usr/share/fonts/truetype/freefont/FreeSansBold.ttf",
    "/data/data/com.termux/files/usr/share/fonts/TTF/DejaVuSans-Bold.ttf",
)


def ensure_studio_dirs() -> None:
    """Create the shared AntiGemStudio directory tree if missing."""
    for directory in (PROJECTS_DIR, LUTS_DIR, SFX_DIR, FONTS_DIR):
        directory.mkdir(parents=True, exist_ok=True)


def get_project_dir(project_id: str) -> Path:
    """Return the root folder for a given project ID."""
    safe_id = "".join(ch for ch in project_id if ch.isalnum() or ch in ("-", "_"))
    if not safe_id:
        raise ValueError(f"Invalid project_id: {project_id!r}")
    return PROJECTS_DIR / safe_id


def ensure_project_dirs(project_id: str) -> Path:
    """Ensure project subdirectories exist and return the project root."""
    root = get_project_dir(project_id)
    for sub in ("media", "vfx", "mg", "audio", "keyframes", "exports", "tmp"):
        (root / sub).mkdir(parents=True, exist_ok=True)
    return root


def find_bold_font(preferred: str | None = None) -> str | None:
    """Locate a crisp bold TTF/OTF font across Android/Termux/Linux."""
    if preferred:
        cand = Path(preferred)
        if cand.is_file():
            return str(cand)
        local_cand = FONTS_DIR / preferred
        if local_cand.is_file():
            return str(local_cand)

    if FONTS_DIR.is_dir():
        for font_file in sorted(FONTS_DIR.glob("*.[ot]tf")):
            return str(font_file)

    for candidate in ALLOWED_FONT_CANDIDATES:
        if Path(candidate).is_file():
            return candidate
    return None
