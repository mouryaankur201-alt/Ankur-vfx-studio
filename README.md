# AntiGem VFX Studio

Modular 2-part mobile AI VFX & vertical video editing studio:

1. **`termux-engine/`** — Standalone native Termux (Android ARM64) backend powered by **FastAPI + FastMCP + FFmpeg + OpenCV + Pillow + SciPy + Edge-TTS** on `127.0.0.1:8765`, sharing project files via `/sdcard/AntiGemStudio/`.
2. **`android-app/`** — Native **Android APK** (`com.antigem.vfxstudio`, Kotlin + Jetpack Compose + WebView, `minSdk 26`, `targetSdk 34`) featuring:
   - **Director Tab:** Think → Act → Observe tool-calling agent loop + DataStore **Dynamic Model Switcher** (any OpenAI-compatible API: Neon, Helium, Gemini, OpenRouter, Ollama).
   - **Timeline Studio Tab:** Fullscreen dark WebView (`studio_timeline.html`) connected to `ws://127.0.0.1:8765/ws/timeline` with a 9:16 live preview player, 4 visual tracks (`Video`, `VFX`, `Motion Graphics`, `Audio/SFX`), beat markers, zoomable scrubber, and live edit pulse animations.
   - **AI Browser Tab:** Persistent-cookie WebView (`CookieManager`) with injected `page-agent.js` JS bridge exposing `flow_generate_video`, `vids_generate_scene`, and `download_to_project`, plus visible **Manual Pause / Approve** and **Emergency Stop** bar.
   - **MCP & Termux Tab:** Health check for `127.0.0.1:8765`, live list of connected MCP tools, project switcher, and copyable Termux launch command.
3. **`.github/workflows/build-apk.yml`** — GitHub Actions CI building and uploading `AntiGem-VFX-Studio.apk`.

## Repository Structure

```text
.
├── .github/workflows/build-apk.yml
├── android-app/
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── app/src/main/
│       ├── assets/
│       │   ├── studio_timeline.html
│       │   └── page-agent.js
│       └── java/com/antigem/vfxstudio/
│           ├── core/ (AgentLoop, BrowserBridge, TermuxClient)
│           ├── data/ (Models, SettingsStore)
│           └── ui/   (DirectorTab, TimelineStudioTab, AiBrowserTab, McpTermuxTab)
└── termux-engine/
    ├── termux_setup.sh
    ├── config.py
    ├── timeline_schema.py
    ├── timeline_store.py
    ├── orchestrator.py
    ├── mcp/
    │   ├── timeline_mcp.py
    │   ├── vfx_design_mcp.py
    │   └── audio_assets_mcp.py
    └── tests/smoke_test.py
```

## Quick Start (Termux on Android)

```bash
cd termux-engine
chmod +x termux_setup.sh
./termux_setup.sh
python3 orchestrator.py
```

Engine endpoints:
- Health: `http://127.0.0.1:8765/health`
- Live Timeline WS: `ws://127.0.0.1:8765/ws/timeline`
- Unified MCP Catalog: `GET http://127.0.0.1:8765/api/mcp/tools`
- Native FastMCP HTTP Mounts: `/mcp/timeline`, `/mcp/vfx`, `/mcp/audio`
- Shared Media Root: `/sdcard/AntiGemStudio/{projects,assets/luts,assets/sfx,assets/fonts}`

## Local Smoke Test

```bash
python3 termux-engine/tests/smoke_test.py
```

Synthesizes two 3-second `1080x1920` clips + 6-second 120 BPM beat WAV, runs `scipy.signal.find_peaks` beat detection, extracts keyframes, applies `dark_moody_glow` (+ 4-point star flare) and chromatic `kinetic_text`, compiles `final.mp4`, verifies codec/resolution/duration via `ffprobe`, and confirms all 17 MCP tools load cleanly.

## Building the APK

Push to `main` (or trigger manually via GitHub Actions) to produce `AntiGem-VFX-Studio.apk`, or build locally inside `android-app/`:

```bash
cd android-app
./gradlew assembleDebug
```
