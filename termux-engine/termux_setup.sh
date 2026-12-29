#!/usr/bin/env bash
set -euo pipefail

echo "=== AntiGem VFX Studio — Termux ARM64 Setup ==="

STUDIO_ROOT="${ANTIGEM_STUDIO_ROOT:-/sdcard/AntiGemStudio}"

# 1. Update Termux repositories and install native packages
if command -v pkg >/dev/null 2>&1; then
  echo "[1/5] Updating Termux packages..."
  pkg update -y
  pkg upgrade -y

  echo "[2/5] Installing native Termux binaries & prebuilt Python scientific libs..."
  pkg install -y \
    ffmpeg \
    python \
    python-numpy \
    python-pillow \
    python-pip \
    opencv-python \
    libjpeg-turbo \
    freetype \
    clang \
    rust \
    pkg-config \
    git || {
      echo "Note: Some optional native packages failed; continuing with core stack."
      pkg install -y ffmpeg python python-numpy python-pillow python-pip
    }

  if [ ! -d "$HOME/storage/shared" ]; then
    echo "[!] Requesting Android shared storage access..."
    termux-setup-storage || true
  fi
else
  echo "[1/5] Non-Termux Linux detected; skipping pkg commands."
  echo "[2/5] Make sure ffmpeg, python3, and pip are installed on this host."
fi

# 2. Install Python dependencies (avoiding recompiling numpy/pillow/opencv on Termux)
echo "[3/5] Installing FastAPI / FastMCP / Audio-VFX Python packages..."
if command -v pkg >/dev/null 2>&1; then
  pip install --upgrade pip
  pip install \
    fastapi \
    "uvicorn[standard]" \
    websockets \
    fastmcp \
    scipy \
    edge-tts \
    pydantic \
    httpx
else
  pip install -r "$(dirname "$0")/requirements.txt"
fi

# 3. Create shared studio directories on /sdcard
echo "[4/6] Creating studio directory structure at ${STUDIO_ROOT}..."
mkdir -p \
  "${STUDIO_ROOT}/projects" \
  "${STUDIO_ROOT}/assets/luts" \
  "${STUDIO_ROOT}/assets/sfx" \
  "${STUDIO_ROOT}/assets/fonts"
touch "${STUDIO_ROOT}/engine.log"

# Enable Termux RUN_COMMAND intent integration for one-tap app launch
if command -v pkg >/dev/null 2>&1; then
  echo "[5/6] Enabling allow-external-apps for AntiGem VFX Studio one-tap control..."
  mkdir -p "$HOME/.termux"
  PROPS="$HOME/.termux/termux.properties"
  if [ -f "$PROPS" ]; then
    grep -q '^allow-external-apps' "$PROPS" \
      && sed -i 's/^allow-external-apps.*/allow-external-apps = true/' "$PROPS" \
      || echo 'allow-external-apps = true' >> "$PROPS"
  else
    echo 'allow-external-apps = true' > "$PROPS"
  fi
  if command -v termux-reload-settings >/dev/null 2>&1; then
    termux-reload-settings || true
  fi
fi

# 4. Generate a starter cinematic .cube LUT if none exist
if [ ! -f "${STUDIO_ROOT}/assets/luts/teal_orange_moody.cube" ]; then
  python3 - <<PY
from pathlib import Path
out = Path("${STUDIO_ROOT}/assets/luts/teal_orange_moody.cube")
size = 17
lines = [
    'TITLE "AntiGem Teal Orange Moody"',
    f'LUT_3D_SIZE {size}',
    'DOMAIN_MIN 0.0 0.0 0.0',
    'DOMAIN_MAX 1.0 1.0 1.0',
]
for b_i in range(size):
    b = b_i / (size - 1)
    for g_i in range(size):
        g = g_i / (size - 1)
        for r_i in range(size):
            r = r_i / (size - 1)
            luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
            # Crushed shadows toward cool teal, highlights warmed toward amber
            s = lambda x: max(0.0, min(1.0, x))
            contrast = lambda x: s((x - 0.5) * 1.18 + 0.47)
            rr, gg, bb = contrast(r), contrast(g), contrast(b)
            shadow = (1.0 - luma) ** 1.6
            high = luma ** 1.4
            rr = s(rr - 0.05 * shadow + 0.07 * high)
            gg = s(gg + 0.01 * shadow + 0.02 * high)
            bb = s(bb + 0.06 * shadow - 0.06 * high)
            lines.append(f"{rr:.5f} {gg:.5f} {bb:.5f}")
out.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Created starter LUT: {out}")
PY
fi

# 5. Print launch instruction
echo "[6/6] Setup complete!"
echo ""
echo "Start AntiGem VFX Engine with:"
echo "  cd \"$(cd "$(dirname "$0")" && pwd)\" && python3 orchestrator.py"
echo ""
echo "Server listens on: http://127.0.0.1:8765"
echo "WebSocket stream:  ws://127.0.0.1:8765/ws/timeline"
echo "Shared media root: ${STUDIO_ROOT}"
echo "Engine log file:   ${STUDIO_ROOT}/engine.log"
