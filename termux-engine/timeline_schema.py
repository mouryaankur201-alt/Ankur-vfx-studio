"""Strict Pydantic v2 schema for AntiGem VFX Studio timeline.json."""

from __future__ import annotations

from datetime import datetime, timezone
from enum import Enum
from typing import Any, Literal
from uuid import uuid4

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def _new_id(prefix: str) -> str:
    return f"{prefix}_{uuid4().hex[:8]}"


class VfxPreset(str, Enum):
    DARK_MOODY_GLOW = "dark_moody_glow"
    RGB_GLITCH = "rgb_glitch"
    RADIAL_ZOOM_BLUR = "radial_zoom_blur"
    CINEMATIC_LUT = "cinematic_lut"


class MotionGraphicType(str, Enum):
    KINETIC_TEXT = "kinetic_text"
    HUD_BADGE = "hud_badge"
    RAW_VS_FINAL = "raw_vs_final"
    GLITCH_TITLE = "glitch_title"


class AudioTrackRole(str, Enum):
    BGM = "bgm"
    VO = "vo"
    SFX = "sfx"


class EasingType(str, Enum):
    LINEAR = "linear"
    EASE_IN = "ease_in"
    EASE_OUT = "ease_out"
    EASE_IN_OUT = "ease_in_out"


class SpeedRampKeyframe(BaseModel):
    """Defines playback speed at a clip-local timestamp."""

    model_config = ConfigDict(extra="forbid")

    time_sec: float = Field(ge=0.0, description="Clip-local timestamp in seconds")
    speed: float = Field(ge=0.1, le=8.0, description="Playback speed multiplier")
    easing: EasingType = EasingType.EASE_IN_OUT


class VideoClip(BaseModel):
    """A single clip placed on the video track."""

    model_config = ConfigDict(extra="forbid")

    id: str = Field(default_factory=lambda: _new_id("clip"))
    label: str = Field(default="Clip")
    source_path: str = Field(min_length=1)
    start_sec: float = Field(ge=0.0, description="Timeline placement start in seconds")
    in_sec: float = Field(default=0.0, ge=0.0, description="Source media in-point")
    out_sec: float = Field(gt=0.0, description="Source media out-point")
    opacity: float = Field(default=1.0, ge=0.0, le=1.0)
    transition_in: Literal["none", "fade", "whip", "flash"] = "none"
    speed_ramps: list[SpeedRampKeyframe] = Field(default_factory=list)
    rendered_path: str | None = None

    @model_validator(mode="after")
    def validate_bounds(self) -> "VideoClip":
        if self.out_sec <= self.in_sec:
            raise ValueError(
                f"out_sec ({self.out_sec}) must be greater than in_sec ({self.in_sec})"
            )
        self.speed_ramps = sorted(self.speed_ramps, key=lambda k: k.time_sec)
        return self

    @property
    def raw_duration_sec(self) -> float:
        return round(self.out_sec - self.in_sec, 4)

    @property
    def duration_sec(self) -> float:
        """Estimated output duration taking piecewise speed ramps into account."""
        raw = self.out_sec - self.in_sec
        if not self.speed_ramps:
            return round(raw, 4)
        if len(self.speed_ramps) == 1:
            return round(raw / self.speed_ramps[0].speed, 4)

        total = 0.0
        keyframes = self.speed_ramps
        # Segment before first keyframe
        if keyframes[0].time_sec > 0.0:
            span = min(keyframes[0].time_sec, raw)
            total += span / keyframes[0].speed
        # Interior segments
        for idx in range(len(keyframes) - 1):
            t0 = max(0.0, min(keyframes[idx].time_sec, raw))
            t1 = max(t0, min(keyframes[idx + 1].time_sec, raw))
            if t1 > t0:
                avg_speed = (keyframes[idx].speed + keyframes[idx + 1].speed) / 2.0
                total += (t1 - t0) / max(0.1, avg_speed)
        # Segment after last keyframe
        if keyframes[-1].time_sec < raw:
            total += (raw - keyframes[-1].time_sec) / keyframes[-1].speed
        return round(max(0.05, total), 4)

    @property
    def end_sec(self) -> float:
        return round(self.start_sec + self.duration_sec, 4)


class VfxLayer(BaseModel):
    """A timed visual effect layer applied over the timeline."""

    model_config = ConfigDict(extra="forbid")

    id: str = Field(default_factory=lambda: _new_id("vfx"))
    label: str | None = None
    preset: VfxPreset
    start_sec: float = Field(ge=0.0)
    end_sec: float = Field(gt=0.0)
    intensity: float = Field(default=0.75, ge=0.0, le=1.0)
    target_clip_id: str | None = None
    lut_path: str | None = None
    params: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def validate_range(self) -> "VfxLayer":
        if self.end_sec <= self.start_sec:
            raise ValueError(
                f"VFX end_sec ({self.end_sec}) must exceed start_sec ({self.start_sec})"
            )
        if not self.label:
            self.label = self.preset.value.replace("_", " ").title()
        return self


class MotionGraphicLayer(BaseModel):
    """Transparent kinetic typography or HUD graphic overlay."""

    model_config = ConfigDict(extra="forbid")

    id: str = Field(default_factory=lambda: _new_id("mg"))
    type: MotionGraphicType
    text: str = Field(default="", max_length=200)
    style: str = Field(default="chromatic_pop")
    start_sec: float = Field(ge=0.0)
    duration_sec: float = Field(gt=0.0, le=60.0)
    position: Literal["center", "top", "bottom", "upper_third", "lower_third"] = "center"
    asset_path: str | None = None
    params: dict[str, Any] = Field(default_factory=dict)

    @property
    def end_sec(self) -> float:
        return round(self.start_sec + self.duration_sec, 4)


class AudioDuckingConfig(BaseModel):
    """Sidechain ducking parameters for background music under voiceover."""

    model_config = ConfigDict(extra="forbid")

    enabled: bool = True
    duck_db: float = Field(default=-12.0, ge=-36.0, le=0.0)
    attack_ms: int = Field(default=40, ge=5, le=500)
    release_ms: int = Field(default=280, ge=30, le=2000)
    threshold: float = Field(default=0.03, gt=0.0, le=1.0)


class AudioClip(BaseModel):
    """Audio item (BGM, VO, or motivated SFX) on the audio track."""

    model_config = ConfigDict(extra="forbid")

    id: str = Field(default_factory=lambda: _new_id("aud"))
    label: str = Field(default="Audio")
    role: AudioTrackRole = AudioTrackRole.BGM
    source_path: str = Field(min_length=1)
    start_sec: float = Field(default=0.0, ge=0.0)
    in_sec: float = Field(default=0.0, ge=0.0)
    out_sec: float | None = Field(default=None, gt=0.0)
    volume_db: float = Field(default=0.0, ge=-48.0, le=18.0)
    fade_in_sec: float = Field(default=0.0, ge=0.0, le=10.0)
    fade_out_sec: float = Field(default=0.0, ge=0.0, le=10.0)
    loop: bool = False
    ducking: AudioDuckingConfig = Field(default_factory=AudioDuckingConfig)

    @model_validator(mode="after")
    def validate_audio_range(self) -> "AudioClip":
        if self.out_sec is not None and self.out_sec <= self.in_sec:
            raise ValueError(
                f"Audio out_sec ({self.out_sec}) must exceed in_sec ({self.in_sec})"
            )
        return self


class BeatMarker(BaseModel):
    """Detected or manually placed music beat marker."""

    model_config = ConfigDict(extra="forbid")

    time_sec: float = Field(ge=0.0)
    strength: float = Field(default=1.0, ge=0.0, le=1.0)
    label: str | None = None


class TimelineTracks(BaseModel):
    """Exactly 4 studio tracks."""

    model_config = ConfigDict(extra="forbid")

    video: list[VideoClip] = Field(default_factory=list)
    vfx: list[VfxLayer] = Field(default_factory=list)
    motion_graphics: list[MotionGraphicLayer] = Field(default_factory=list)
    audio: list[AudioClip] = Field(default_factory=list)


class TimelineProject(BaseModel):
    """Root timeline.json document."""

    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["1.0"] = "1.0"
    project_id: str = Field(min_length=1, max_length=80)
    name: str = Field(min_length=1, max_length=120)
    width: Literal[1080] = 1080
    height: Literal[1920] = 1920
    fps: Literal[30, 60] = 30
    duration_sec: float = Field(default=0.0, ge=0.0)
    bpm: float | None = Field(default=None, gt=0.0, le=300.0)
    created_at: str = Field(default_factory=_utc_now_iso)
    updated_at: str = Field(default_factory=_utc_now_iso)
    beat_markers: list[BeatMarker] = Field(default_factory=list)
    tracks: TimelineTracks = Field(default_factory=TimelineTracks)
    last_export_path: str | None = None
    metadata: dict[str, Any] = Field(default_factory=dict)

    @field_validator("project_id")
    @classmethod
    def sanitize_project_id(cls, value: str) -> str:
        if not all(ch.isalnum() or ch in ("-", "_") for ch in value):
            raise ValueError("project_id may contain only alphanumeric, '-', and '_' chars")
        return value

    def recompute_duration(self) -> float:
        """Compute total timeline duration across all 4 tracks."""
        candidates: list[float] = [0.0]
        for clip in self.tracks.video:
            candidates.append(clip.end_sec)
        for vfx in self.tracks.vfx:
            candidates.append(vfx.end_sec)
        for mg in self.tracks.motion_graphics:
            candidates.append(mg.end_sec)
        for aud in self.tracks.audio:
            if aud.out_sec is not None:
                candidates.append(aud.start_sec + (aud.out_sec - aud.in_sec))
        self.duration_sec = round(max(candidates), 4)
        self.updated_at = _utc_now_iso()
        return self.duration_sec
