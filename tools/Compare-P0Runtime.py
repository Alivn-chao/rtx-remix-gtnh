#!/usr/bin/env python3
"""Offline evidence parser and apples-to-apples comparator for GTNH RTX Remix P0-2 logs.

Reads one or more local log/report/sample directories (UTF-8 / Windows paths),
segments entries by process restart, resource reload, configuration apply point,
resolution change, and scene/case boundary, and produces sanitized JSON and/or
Markdown reports using only the Python standard library.

Strict evidence rules:
- Distinguishes authored_config, pending_apply, api_resolved, runtime_observed,
  source_inferred, and unknown provenance.
- Never infers GPU execution or disabled state from config declarations or
  missing log fields.
- Never adds Native Present wait time to total frame duration.
- Computes FramePathStats deltas per segment and resets cleanly on counter drops.
- Flags incomparable runs (output/depth mismatch, DH, bounces, lights budget,
  warmup, undrained queue, pending apply, non-A/B/B/A round order).
- Never marks GOAL.md GPU execution or visual acceptance complete.
"""

from __future__ import annotations

import argparse
import csv
from dataclasses import dataclass, field
from datetime import datetime
import json
from math import ceil
from pathlib import Path
import re
from statistics import fmean, quantiles
import sys
from typing import Any

TOOL_VERSION = "1.0.1"

PROVENANCE_LEVELS = (
    "authored_config",
    "pending_apply",
    "api_resolved",
    "runtime_observed",
    "source_inferred",
    "unknown",
)

API_BOUNDARY = {
    "public_reference": {
        "rtx_remix_minecraft_commit": "106a11a1be95714b9321a28eec35bbcdff5f9abe",
        "rtx_remix_minecraft_files": [
            "versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/benchmark/BenchmarkController.java",
        ],
        "dxvk_remix_sparse_commit": "98b84ec85ecafc8a75d63e85e855987f5b078c0c",
        "dxvk_remix_sparse_file": "src/dxvk/rtx_render/rtx_sparse_rendering.cpp",
        "dxvk_remix_sharc_commit": "fd5615daa85c9710af4ceeeadaba1296958ce308",
        "note": "Public source is reference-only and does not prove what the paired release DLL executed.",
    },
    "paired_interface": {
        "rtx_remix_minecraft_commit": "bf4d8711020e01953bed13fa0eb13122ae79190e",
        "runtime_build": "remix-main+2555bbc3",
        "c_api_version": "0.19.0",
        "available_read_api": "remixapi_GetConfigVariableResolved",
        "unavailable_from_api": [
            "GPU dispatch confirmation for sparse rendering",
            "Device atomic capabilities and compacted storage capacity",
            "rtx.sparseRendering.enableRtxdiReuseForInactivePixels (absent in 2555bbc3 readout)",
            "Actual GPU-resident scene residency proof",
        ],
    },
}

# Patterns matching RemixSession, FramePathStats, BlockLights, and Summarize-FrameSamples formats.
RE_TIMESTAMP = re.compile(r"^\[(\d{2}:\d{2}:\d{2}(?:\.\d+)?)\]")
RE_VERIFIED_RUNTIME = re.compile(
    r"Verified RTX Remix runtime \(C API ([^)]+)\):.*?d3d9='([^']*)'"
)
RE_RESOLVED = re.compile(
    r"RTX resolved settings \(output (\d+)x(\d+), primary depth (\d+)x(\d+)\):\s*(.*)"
)
RE_SPARSE_REF = re.compile(
    r"RTX sparse reference \(([^)]+)\):\s*(.*)"
)
RE_DECLS = re.compile(
    r"RTX configuration declarations \(queued=(true|false), compositorUpscaler=([^)]+)\):\s*(.*)"
)
RE_RELOAD = re.compile(
    r"RTX Remix reloaded (\d+) config option-layers|Reloading ResourceManager|resource reload",
    re.IGNORECASE,
)
RE_PROCESS_START = re.compile(
    r"Starting.*client|Loading Minecraft|DXVK_Remix:|Enabling runtime deobfuscation",
    re.IGNORECASE,
)
RE_CASE = re.compile(r"^CASE\[(\d+)\]=([\w.-]+)\s*\|(.*)")
RE_SCENE = re.compile(r"(?<![\w.])scene=([\w.-]+)")
RE_STATUS_COLOR_DEPTH = re.compile(
    r"RTX color (\d+)x(\d+),\s*primary depth (\d+)x(\d+)"
)
RE_MEASURED = re.compile(
    r"\bMEASURED ([\w-]+) from=(\d+) to=(\d+) frames=(\d+)"
)
RE_PRESENT_TIMING = re.compile(
    r"\bpresent(?:Wait|Time|Ms)?[=: ]+([0-9]+(?:\.[0-9]+)?)\s*(ms)?",
    re.IGNORECASE,
)
RE_LIGHT_STATUS = re.compile(
    r"lights raw=(\d+) merged=(\d+) range=(\d+) sealed=(\d+) power=(\d+) flood=([^\s]+)"
    r" eligible=(\d+) budgetDropped=(\d+) active=(\d+) added=(\d+) removed=(\d+)"
    r" reconciles=(\d+) muted=(\d+)(?: skippedBySection=(\d+))?"
)
RE_DH_FLAG = re.compile(r"\bDH[=:\s]+(on|off|true|false|enabled|disabled|\d+)\b", re.IGNORECASE)
RE_LIGHTS_BUDGET = re.compile(r"\b(?:maxBlockLights|lightBudget|lightsBudget)[=:\s]+(\d+)\b", re.IGNORECASE)
RE_WARMUP = re.compile(r"\bwarmup(?:Frames)?[=:\s]+(\d+)\b", re.IGNORECASE)
RE_QUEUE_PEAK = re.compile(r"terrain queue peak=(\d+) longestBusyFrames=(\d+)")
RE_QUEUED_SECTIONS = re.compile(r"\b(\d+) queued \((\d+(?:\.\d+)?) MiB\)")
RE_KV = re.compile(r"([A-Za-z][A-Za-z0-9_.]*)=([^\s,;\]\)]+)")
RE_DECL_BLOCK = re.compile(r"([A-Za-z0-9_.-]+\.conf)\[([^\]]*)\]")

# Redaction patterns: strip local drive paths, UNC paths, POSIX home paths, and secret-like assignments.
RE_WIN_PATH = re.compile(r"[A-Za-z]:[\\/][^\s'\",;\]\)]+")
RE_UNC_PATH = re.compile(r"\\\\[^\s'\",;\]\)]+")
RE_HOME_PATH = re.compile(r"/(?:Users|home)/[^\s'\",;\]\)]+")
RE_FILE_URI = re.compile(r"file:/+[^\s'\",;\]\)]+")
RE_HEX_SHA = re.compile(r"(d3d9Sha256|bridgeSha256)=[0-9A-Fa-f]{16,}")
RE_ENV_SECRET = re.compile(
    r"\b((?:DXVK|RTX)_[A-Z0-9_]+)=([^\s,;]+)"
)
RE_IPV4 = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")

# Numeric FramePathStats & RemixSession counters tracked by segment delta.
FRAME_PATH_COUNTER_KEYS = (
    # Early / late compositing
    "same_frame_composites",
    "late_raster_composites",
    "early_pass0_candidates",
    "pass0_written_samples",
    "pass0_fallback_samples",
    "gpu_proof_early_pass",
    "gpu_proof_early_reject",
    "gpu_proof_late_pass",
    "gpu_proof_late_reject",
    "regional_samples",
    "direct_groups",
    "regional_groups",
    "late_owned_optics",
    "late_host_optics",
    "mixed_checks",
    "mixed_samples",
    "mixed_invalid",
    "mixed_direct_groups",
    "mixed_total_groups",
    "host_only_checks",
    "host_only_samples",
    "host_only_invalid",
    "host_only_direct_groups",
    "host_only_total_groups",
    "terrain_checks",
    "terrain_full",
    "terrain_partial",
    "terrain_reject",
    "terrain_direct_groups",
    "terrain_groups",
    # Depth borrowing & copies
    "final_depth_copies",
    "borrowed_depth",
    "hand_depth_copies",
    "borrowed_hand_depth",
    "weather_borrowed_hand_depth",
    # Full-screen & tiled color copies
    "final_color_copies",
    "tiled_color_frames",
    "written_color_tiles",
    "sampled_color_tiles",
    "hybrid_color_frames",
    "written_hybrid_tiles",
    "sampled_hybrid_tiles",
    "weather_color_copies",
    # Hand checkpoints
    "hand_checks",
    "hand_samples",
    "hand_invalid",
    "hand_verified_groups",
    "hand_total_groups",
    # Weather & late reasons
    "late_checks",
    "late_optics",
    "late_models",
    "late_host",
    "late_weather",
    # Translucent fallbacks & depth reuse
    "deferred_water_composites",
    "depth_only_translucent_composites",
    "stained_glass_composites",
    "clear_glass_composites",
    "water_pass_depth_frames",
    "glass_pass_depth_frames",
    "water_with_clear_glass_frames",
    "offscreen_cutout_frames",
    "pass_depth_fallbacks",
    "pass_depth_replays",
    "pass_depth_replay_calls",
    "pass_depth_mask_hits",
    "submitted_frames",
    "primary_terrain_frames",
    # Light budget counters (snapshot-style or cumulative)
    "lights_added",
    "lights_removed",
    "lights_reconciles",
)

COUNTER_REGEX_MAP: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("submitted_frames", re.compile(r"\b(\d+) submitted frames\b")),
    ("primary_terrain_frames", re.compile(r"\b(\d+) RTX primary terrain frames\b")),
    ("early_pass0_candidates", re.compile(r"\b(\d+) early pass-0 candidates\b")),
    ("same_frame_composites", re.compile(r"\b(\d+) same-frame scene composites\b")),
    ("late_raster_composites", re.compile(r"\b(\d+) late raster composites\b")),
    ("deferred_water_composites", re.compile(r"\b(\d+) deferred water composites\b")),
    ("depth_only_translucent_composites", re.compile(r"\b(\d+) depth-only translucent composites\b")),
    ("stained_glass_composites", re.compile(r"\b(\d+) stained glass/ice composites\b")),
    ("clear_glass_composites", re.compile(r"\b(\d+) clear glass composites\b")),
    ("late_checks", re.compile(r"\blate checks=(\d+)")),
    ("late_optics", re.compile(r"\blate checks=\d+ optics=(\d+)")),
    ("late_models", re.compile(r"\blate checks=\d+ optics=\d+ models=(\d+)")),
    ("late_host", re.compile(r"\blate checks=\d+ optics=\d+ models=\d+ host=(\d+)")),
    ("late_weather", re.compile(r"\blate checks=\d+ optics=\d+ models=\d+ host=\d+ weather=(\d+)")),
    ("final_depth_copies", re.compile(r"\bfinalDepthCopies=(\d+)")),
    ("borrowed_depth", re.compile(r"\bborrowedDepth=(\d+)")),
    ("hand_depth_copies", re.compile(r"\bhandDepthCopies=(\d+)")),
    ("borrowed_hand_depth", re.compile(r"\bborrowedHandDepth=(\d+)")),
    ("final_color_copies", re.compile(r"\bfinalColorCopies=(\d+)")),
    ("tiled_color_frames", re.compile(r"\btiledColorFrames=(\d+)")),
    ("written_color_tiles", re.compile(r"\bwrittenColorTiles=(\d+)")),
    ("sampled_color_tiles", re.compile(r"\bsampledColorTiles=(\d+)")),
    ("hybrid_color_frames", re.compile(r"\bhybridColorFrames=(\d+)")),
    ("written_hybrid_tiles", re.compile(r"\bwrittenHybridTiles=(\d+)")),
    ("sampled_hybrid_tiles", re.compile(r"\bsampledHybridTiles=(\d+)")),
    ("weather_color_copies", re.compile(r"\bweatherColorCopies=(\d+)")),
    ("weather_borrowed_hand_depth", re.compile(r"\bweatherBorrowedHandDepth=(\d+)")),
    ("water_pass_depth_frames", re.compile(r"\bwaterPassDepthFrames=(\d+)")),
    ("glass_pass_depth_frames", re.compile(r"\bglassPassDepthFrames=(\d+)")),
    ("water_with_clear_glass_frames", re.compile(r"\bwaterWithClearGlassFrames=(\d+)")),
    ("offscreen_cutout_frames", re.compile(r"\boffscreenCutoutFrames=(\d+)")),
    ("pass_depth_fallbacks", re.compile(r"\bpassDepthFallbacks=(\d+)")),
    ("pass_depth_replays", re.compile(r"\bpassDepthReplays=(\d+)")),
    ("pass_depth_replay_calls", re.compile(r"\bpassDepthReplayCalls=(\d+)")),
    ("pass_depth_mask_hits", re.compile(r"\bpassDepthMaskHits=(\d+)")),
    ("pass0_written_samples", re.compile(r"\bpass0WrittenSamples=(\d+)")),
    ("pass0_fallback_samples", re.compile(r"\bpass0FallbackSamples=(\d+)")),
    ("gpu_proof_early_pass", re.compile(r"\bgpuProofEarlyPass=(\d+)")),
    ("gpu_proof_early_reject", re.compile(r"\bearlyReject=(\d+)")),
    ("gpu_proof_late_pass", re.compile(r"\bgpuProofLatePass=(\d+)")),
    ("gpu_proof_late_reject", re.compile(r"\blateReject=(\d+)")),
    ("regional_samples", re.compile(r"\bregionalSamples=(\d+)")),
    ("direct_groups", re.compile(r"\bdirectGroups=(\d+)")),
    ("regional_groups", re.compile(r"\bregionalGroups=(\d+)")),
    ("late_owned_optics", re.compile(r"\blateOwnedOptics=(\d+)")),
    ("late_host_optics", re.compile(r"\blateHostOptics=(\d+)")),
    ("mixed_checks", re.compile(r"\bmixedChecks=(\d+)")),
    ("mixed_samples", re.compile(r"\bmixedSamples=(\d+)")),
    ("mixed_invalid", re.compile(r"\bmixedInvalid=(\d+)")),
    ("mixed_direct_groups", re.compile(r"\bmixedDirectGroups=(\d+)")),
    ("mixed_total_groups", re.compile(r"\bmixedTotalGroups=(\d+)")),
    ("host_only_checks", re.compile(r"\bhostOnlyChecks=(\d+)")),
    ("host_only_samples", re.compile(r"\bhostOnlySamples=(\d+)")),
    ("host_only_invalid", re.compile(r"\bhostOnlyInvalid=(\d+)")),
    ("host_only_direct_groups", re.compile(r"\bhostOnlyDirectGroups=(\d+)")),
    ("host_only_total_groups", re.compile(r"\bhostOnlyTotalGroups=(\d+)")),
    ("hand_checks", re.compile(r"\bhandChecks=(\d+)")),
    ("hand_samples", re.compile(r"\bhandSamples=(\d+)")),
    ("hand_invalid", re.compile(r"\bhandInvalid=(\d+)")),
    ("hand_verified_groups", re.compile(r"\bhandVerifiedGroups=(\d+)")),
    ("hand_total_groups", re.compile(r"\bhandTotalGroups=(\d+)")),
    ("terrain_checks", re.compile(r"\bterrainChecks=(\d+)")),
    ("terrain_full", re.compile(r"\bterrainFull=(\d+)")),
    ("terrain_partial", re.compile(r"\bterrainPartial=(\d+)")),
    ("terrain_reject", re.compile(r"\bterrainReject=(\d+)")),
    ("terrain_direct_groups", re.compile(r"\bterrainDirectGroups=(\d+)")),
    ("terrain_groups", re.compile(r"\bterrainGroups=(\d+)")),
)

UPSCALER_LABELS = {
    "0": "native",
    "1": "DLSS",
    "2": "NIS",
    "3": "TAA-U",
    "4": "XeSS",
}

DLSS_LABELS = {
    "0": "ultra-performance",
    "1": "performance",
    "2": "balanced",
    "3": "quality",
    "4": "auto",
    "5": "DLAA",
}

GBUFFER_MODE_LABELS = {
    "0": "Ray Query (CS)",
    "1": "Ray Query (RGS)",
    "2": "Trace Ray (RGS)",
}


def sanitize_text(text: str) -> str:
    """Redact local filesystem paths, env secret values, hashes, and IPs."""
    out = RE_FILE_URI.sub("<redacted-uri>", text)
    out = RE_WIN_PATH.sub("<redacted-path>", out)
    out = RE_UNC_PATH.sub("<redacted-unc>", out)
    out = RE_HOME_PATH.sub("<redacted-path>", out)
    out = RE_ENV_SECRET.sub(r"\1=<redacted>", out)
    out = RE_HEX_SHA.sub(r"\1=<redacted-hash>", out)
    out = RE_IPV4.sub("<redacted-ip>", out)
    return out


def parse_clock_seconds(line: str) -> float | None:
    m = RE_TIMESTAMP.match(line)
    if not m:
        return None
    parts = m.group(1).split(":")
    try:
        hours, mins, secs = int(parts[0]), int(parts[1]), float(parts[2])
        return hours * 3600 + mins * 60 + secs
    except ValueError:
        return None


def evidence_entry(value: Any, provenance: str, source_ref: str, note: str = "") -> dict[str, Any]:
    if provenance not in PROVENANCE_LEVELS:
        raise ValueError(f"Invalid provenance: {provenance}")
    entry: dict[str, Any] = {
        "value": value,
        "provenance": provenance,
        "source_ref": source_ref,
    }
    if note:
        entry["note"] = note
    return entry


def unknown_entry(note: str) -> dict[str, Any]:
    return evidence_entry(None, "unknown", "absent", note)


def make_empty_evidence() -> dict[str, list[dict[str, Any]]]:
    fields = (
        "runtime_version",
        "c_api_version",
        "output_size",
        "primary_depth_size",
        "upscaler",
        "dlss_quality",
        "ray_reconstruction",
        "frame_generation",
        "gbuffer_raytrace_mode",
        "raytrace_mode_preset",
        "sparse_enabled",
        "sparse_mode",
        "sparse_quality",
        "sparse_sampling_rate",
        "sparse_max_sampling_rate",
        "sparse_inactive_rtxdi_reuse",
        "sparse_reference",
        "rtxdi_enabled",
        "rtxdi_temporal_reuse",
        "rtxdi_spatial_reuse",
        "rtxdi_spatial_samples",
        "rtxdi_initial_samples",
        "gpu_resident_scene",
        "gpu_dispatch",
        "path_min_bounces",
        "path_max_bounces",
        "dh_enabled",
        "lights_budget",
        "warmup_frames",
        "pending_apply",
        "compositor_upscaler",
    )
    return {k: [] for k in fields}


@dataclass
class CounterTracker:
    first: dict[str, int] = field(default_factory=dict)
    last: dict[str, int] = field(default_factory=dict)
    accumulated: dict[str, int] = field(default_factory=dict)
    resets: int = 0
    reset_keys: list[str] = field(default_factory=list)

    def observe(self, key: str, value: int) -> bool:
        """Record a snapshot; returns True if a rollback/reset was detected."""
        rolled_back = False
        if key not in self.first:
            self.first[key] = value
            self.last[key] = value
            return False
        prev = self.last[key]
        if value < prev:
            self.accumulated[key] = self.accumulated.get(key, 0) + (prev - self.first[key])
            self.first[key] = value
            self.last[key] = value
            self.resets += 1
            if key not in self.reset_keys:
                self.reset_keys.append(key)
            rolled_back = True
        else:
            self.last[key] = value
        return rolled_back

    def deltas(self) -> dict[str, int]:
        out: dict[str, int] = {}
        for key, start in self.first.items():
            end = self.last[key]
            out[key] = self.accumulated.get(key, 0) + max(0, end - start)
        return out


@dataclass
class Segment:
    index: int
    reason: str
    scene: str = "unspecified"
    evidence: dict[str, list[dict[str, Any]]] = field(default_factory=make_empty_evidence)
    counters: CounterTracker = field(default_factory=CounterTracker)
    light_snapshots: list[dict[str, Any]] = field(default_factory=list)
    queue_peak: int | None = None
    longest_busy_frames: int | None = None
    queued_sections_observed: list[int] = field(default_factory=list)
    present_timings_seen: bool = False
    has_pending_apply: bool = False
    output_size: str | None = None
    primary_depth_size: str | None = None
    first_source_ref: str = ""
    last_source_ref: str = ""
    line_count: int = 0

    def to_dict(self) -> dict[str, Any]:
        # Fill explicit unknown entries for core fields with no evidence.
        resolved_evidence: dict[str, list[dict[str, Any]]] = {}
        for k, entries in self.evidence.items():
            if entries:
                resolved_evidence[k] = entries
            elif k == "gpu_dispatch":
                resolved_evidence[k] = [
                    unknown_entry(
                        "Not exposed by C API 0.19.0 GetConfigVariableResolved; "
                        "do not infer GPU execution or disabled state from config or missing logs."
                    )
                ]
            else:
                resolved_evidence[k] = [unknown_entry("Missing from input evidence.")]

        deltas = self.counters.deltas()
        delayed_gpu_samples = {
            "pass0_written": deltas.get("pass0_written_samples"),
            "pass0_fallback": deltas.get("pass0_fallback_samples"),
            "early_pass": deltas.get("gpu_proof_early_pass"),
            "early_reject": deltas.get("gpu_proof_early_reject"),
            "late_pass": deltas.get("gpu_proof_late_pass"),
            "late_reject": deltas.get("gpu_proof_late_reject"),
            "interval_sampled_non_blocking": True,
        }
        has_delayed_gpu = any(
            v is not None
            for k, v in delayed_gpu_samples.items()
            if k != "interval_sampled_non_blocking"
        )
        queue_drained: bool | None = None
        if self.queued_sections_observed:
            queue_drained = self.queued_sections_observed[-1] == 0
        elif self.longest_busy_frames is not None:
            queue_drained = self.longest_busy_frames == 0

        return {
            "index": self.index,
            "reason": self.reason,
            "scene": self.scene,
            "source_span": {
                "first": self.first_source_ref,
                "last": self.last_source_ref,
                "lines": self.line_count,
            },
            "output_size": self.output_size,
            "primary_depth_size": self.primary_depth_size,
            "has_pending_apply": self.has_pending_apply,
            "queue": {
                "peak": self.queue_peak,
                "longest_busy_frames": self.longest_busy_frames,
                "queued_sections_last": (
                    self.queued_sections_observed[-1] if self.queued_sections_observed else None
                ),
                "drained": queue_drained,
            },
            "present_wait_added_to_total": False,
            "present_timings_seen": self.present_timings_seen,
            "counter_resets": self.counters.resets,
            "reset_keys": self.counters.reset_keys,
            "frame_path_deltas": deltas,
            "delayed_gpu_samples": delayed_gpu_samples if has_delayed_gpu else None,
            "light_budget_last": self.light_snapshots[-1] if self.light_snapshots else None,
            "evidence": resolved_evidence,
        }


RESOLVED_KEY_MAP = {
    "upscalerType": "upscaler",
    "qualityDLSS": "dlss_quality",
    "enableRayReconstruction": "ray_reconstruction",
    "dlfg.enable": "frame_generation",
    "renderPassGBufferRaytraceMode": "gbuffer_raytrace_mode",
    "raytraceModePreset": "raytrace_mode_preset",
    "sparseRendering.enableSparseRendering": "sparse_enabled",
    "sparseRendering.mode": "sparse_mode",
    "sparseRendering.quality": "sparse_quality",
    "sparseRendering.samplingRate": "sparse_sampling_rate",
    "sparseRendering.maxSamplingRate": "sparse_max_sampling_rate",
    "sparseRendering.enableRtxdiReuseForInactivePixels": "sparse_inactive_rtxdi_reuse",
    "useRTXDI": "rtxdi_enabled",
    "di.enableTemporalReuse": "rtxdi_temporal_reuse",
    "di.enableSpatialReuse": "rtxdi_spatial_reuse",
    "di.spatialSamples": "rtxdi_spatial_samples",
    "di.initialSampleCount": "rtxdi_initial_samples",
    "gpuResidentScene": "gpu_resident_scene",
    "pathMinBounces": "path_min_bounces",
    "pathMaxBounces": "path_max_bounces",
}

DECL_KEY_MAP = {
    "upscalerType": "upscaler",
    "qualityDLSS": "dlss_quality",
    "enableRayReconstruction": "ray_reconstruction",
    "frameGenerationMultiplier": "frame_generation",
    "dlfg.enable": "frame_generation",
    "renderPassGBufferRaytraceMode": "gbuffer_raytrace_mode",
    "raytraceModePreset": "raytrace_mode_preset",
    "sparseRendering.enableSparseRendering": "sparse_enabled",
    "sparseRendering.mode": "sparse_mode",
    "sparseRendering.quality": "sparse_quality",
    "sparseRendering.samplingRate": "sparse_sampling_rate",
    "sparseRendering.maxSamplingRate": "sparse_max_sampling_rate",
    "sparseRendering.enableRtxdiReuseForInactivePixels": "sparse_inactive_rtxdi_reuse",
    "useRTXDI": "rtxdi_enabled",
    "di.enableTemporalReuse": "rtxdi_temporal_reuse",
    "di.enableSpatialReuse": "rtxdi_spatial_reuse",
    "di.spatialSamples": "rtxdi_spatial_samples",
    "di.initialSampleCount": "rtxdi_initial_samples",
    "gpuResidentScene": "gpu_resident_scene",
    "pathMinBounces": "path_min_bounces",
    "pathMaxBounces": "path_max_bounces",
}


def discover_text_files(target: Path) -> tuple[list[Path], dict[str, Path]]:
    """Return ordered log/report text files and CSV map under target without following symlinks."""
    if target.is_file():
        if target.suffix.lower() == ".csv":
            return [], {target.stem: target}
        return [target], {}
    if not target.is_dir():
        return [], {}
    preferred = ("fml-client-latest.log", "validation.log", "feature-qa-report.txt", "mc-stdout.log")
    logs: list[Path] = []
    csvs: dict[str, Path] = {}
    seen: set[str] = set()
    for name in preferred:
        candidate = target / name
        if candidate.is_file() and not candidate.is_symlink():
            logs.append(candidate)
            seen.add(candidate.name.lower())
    for child in sorted(target.iterdir(), key=lambda p: p.name.lower()):
        if child.is_symlink() or not child.is_file():
            continue
        lower = child.name.lower()
        if lower in seen:
            continue
        if child.suffix.lower() in (".log", ".txt") and lower != "mc-stderr.log":
            logs.append(child)
        elif child.suffix.lower() == ".csv":
            csvs[child.stem] = child
    return logs, csvs


def load_gpu_samples(gpu_csv: Path | None) -> tuple[list[tuple[int, float, float]], int]:
    samples: list[tuple[int, float, float]] = []
    bad_rows = 0
    if gpu_csv is None or not gpu_csv.is_file():
        return samples, bad_rows
    with gpu_csv.open(encoding="utf-8-sig", errors="replace", newline="") as stream:
        for row in csv.reader(stream):
            if not row or all(not c.strip() for c in row):
                continue
            if len(row) < 3:
                bad_rows += 1
                continue
            try:
                ts_raw = row[0].strip()
                if ts_raw.isdigit():
                    ms = int(ts_raw)
                else:
                    ms = round(datetime.strptime(ts_raw, "%Y/%m/%d %H:%M:%S.%f").timestamp() * 1000)
                util = float(row[1].strip())
                vram = float(row[2].strip())
                samples.append((ms, util, vram))
            except ValueError:
                bad_rows += 1
    return samples, bad_rows


def summarize_frame_csv(
    csv_path: Path | None,
    tag: str,
    start_ms: int,
    end_ms: int,
    expected_frames: int,
    gpu_samples: list[tuple[int, float, float]],
    source_ref: str,
) -> dict[str, Any]:
    if csv_path is None or not csv_path.is_file():
        return {
            "tag": tag,
            "source_ref": source_ref,
            "valid": False,
            "reason": "missing_frame_csv",
            "expected_frames": expected_frames,
            "fps": None,
            "P50_ms": None,
            "P95_ms": None,
            "P99_ms": None,
        }
    frames_ms: list[float] = []
    bad_rows = 0
    with csv_path.open(encoding="utf-8-sig", errors="replace", newline="") as stream:
        reader = csv.DictReader(stream)
        if not reader.fieldnames or "ns" not in reader.fieldnames:
            return {
                "tag": tag,
                "source_ref": source_ref,
                "valid": False,
                "reason": "missing_ns_column",
                "expected_frames": expected_frames,
                "fps": None,
                "P50_ms": None,
                "P95_ms": None,
                "P99_ms": None,
            }
        last_frame = None
        for row in reader:
            if "frame" in reader.fieldnames:
                try:
                    frame = int(row["frame"] or "")
                except ValueError:
                    bad_rows += 1
                    continue
                if frame < 0 or (last_frame is not None and frame <= last_frame):
                    bad_rows += 1
                    continue
                last_frame = frame
            raw_ns = (row.get("ns") or "").strip()
            if not raw_ns:
                bad_rows += 1
                continue
            try:
                ns = int(raw_ns)
            except ValueError:
                bad_rows += 1
                continue
            if ns <= 0:
                bad_rows += 1
                continue
            frames_ms.append(ns / 1e6)

    if end_ms <= start_ms or bad_rows > 0 or not frames_ms or len(frames_ms) != expected_frames:
        return {
            "tag": tag,
            "source_ref": source_ref,
            "valid": False,
            "reason": (
                f"invalid_or_incomplete_csv(rows={len(frames_ms)},expected={expected_frames},bad={bad_rows})"
            ),
            "expected_frames": expected_frames,
            "observed_frames": len(frames_ms),
            "bad_rows": bad_rows,
            "fps": None,
            "P50_ms": None,
            "P95_ms": None,
            "P99_ms": None,
        }

    frames_ms.sort()
    cuts = quantiles(frames_ms, n=100, method="inclusive") if len(frames_ms) > 1 else frames_ms * 99
    low1_slice = frames_ms[-ceil(len(frames_ms) / 100):]
    gpu = [s for s in gpu_samples if start_ms <= s[0] <= end_ms]
    result: dict[str, Any] = {
        "tag": tag,
        "source_ref": source_ref,
        "valid": True,
        "frames": len(frames_ms),
        "fps": round(1000.0 / fmean(frames_ms), 3),
        "low1_fps": round(1000.0 / fmean(low1_slice), 3),
        "mean_ms": round(fmean(frames_ms), 3),
        "P50_ms": round(cuts[49], 3),
        "P95_ms": round(cuts[94], 3),
        "P99_ms": round(cuts[98], 3),
        "worst_ms": round(frames_ms[-1], 3),
        "over50_count": sum(1 for t in frames_ms if t > 50.0),
        "present_wait_added_to_total": False,
    }
    if gpu:
        result["gpu_samples"] = len(gpu)
        result["gpu_util_mean_pct"] = round(fmean(r[1] for r in gpu), 3)
        result["vram_peak_mib"] = round(max(r[2] for r in gpu), 3)
    else:
        result["gpu_samples"] = 0
        result["gpu_util_mean_pct"] = None
        result["vram_peak_mib"] = None
    return result


def parse_input(label: str, path: Path, meta: dict[str, Any] | None = None) -> dict[str, Any]:
    meta = meta or {}
    logs, csvs = discover_text_files(path)
    gpu_samples, gpu_bad_rows = load_gpu_samples(csvs.get("gpu"))

    segments: list[Segment] = []
    current: Segment | None = None
    last_clock: float | None = None
    seen_lines: set[str] = set()
    duplicate_lines = 0
    truncated_lines = 0
    empty_files: list[str] = []
    measured_runs: list[dict[str, Any]] = []
    warnings: list[str] = []

    if not path.exists():
        return {
            "label": label,
            "exists": False,
            "warnings": ["input_not_found"],
            "segments": [],
            "measured_frames": [],
            "duplicate_lines_skipped": 0,
            "truncated_lines": 0,
            "empty_files": [],
            "gpu_bad_rows": 0,
            "metadata": sanitize_meta(meta),
        }

    def start_segment(reason: str, src_ref: str, scene: str | None = None) -> Segment:
        nonlocal current
        idx = len(segments)
        seg = Segment(
            index=idx,
            reason=reason,
            scene=scene or (current.scene if current and reason != "process_start" else "unspecified"),
            first_source_ref=src_ref,
            last_source_ref=src_ref,
        )
        segments.append(seg)
        current = seg
        return seg

    for log_file in logs:
        rel_name = f"<{label}>/{log_file.name}"
        try:
            raw_bytes = log_file.read_bytes()
        except OSError:
            warnings.append(f"unreadable_file:{rel_name}")
            continue
        if not raw_bytes.strip():
            empty_files.append(rel_name)
            continue
        text = raw_bytes.decode("utf-8-sig", errors="replace")
        # Reset per-file clock monotonicity check only on process start; keep cross-file line dedup.
        file_last_clock: float | None = None
        for lineno, line in enumerate(text.splitlines(), start=1):
            stripped = line.strip()
            if not stripped:
                continue
            src_ref = f"{rel_name}:{lineno}"

            # Check truncated / suspiciously broken records (e.g. unclosed brackets in structured lines).
            if (
                ("RTX resolved settings" in stripped and ":" not in stripped)
                or ("RTX configuration declarations" in stripped and stripped.count("[") != stripped.count("]"))
                or (stripped.startswith("CASE[") and "| STATUS=" not in stripped)
            ):
                truncated_lines += 1
                warnings.append(f"truncated_line:{src_ref}")
                continue

            # Deduplicate exact duplicate structured log lines across or within files.
            is_structured = (
                "RTX " in stripped
                or "Verified RTX Remix runtime" in stripped
                or "MEASURED " in stripped
                or stripped.startswith("CASE[")
                or "terrain queue peak=" in stripped
                or "lights raw=" in stripped
                or "submitted frames" in stripped
                or "late checks=" in stripped
                or "Copies=" in stripped
                or "Depth=" in stripped
                or "Samples=" in stripped
                or "Checks=" in stripped
                or "Groups=" in stripped
                or "Optics=" in stripped
                or "reloaded " in stripped
                or "Reloading ResourceManager" in stripped
                or "resource reload" in stripped.lower()
                or "scene=" in stripped
                or "warmup" in stripped.lower()
                or "maxBlockLights" in stripped
                or "lightBudget" in stripped
                or "lightsBudget" in stripped
                or "DH=" in stripped
                or "DH:" in stripped
                or "DXVK_Remix:" in stripped
                or "native present" in stripped.lower()
                or "queued (" in stripped
            )
            if not is_structured:
                continue
            if stripped in seen_lines:
                duplicate_lines += 1
                continue
            seen_lines.add(stripped)

            clk = parse_clock_seconds(stripped)
            if clk is not None and file_last_clock is not None and clk + 3600 < file_last_clock:
                # Midnight wrap is fine; only small backwards jump hints restart.
                pass
            elif clk is not None and file_last_clock is not None and clk < file_last_clock - 1.0:
                start_segment("clock_reset_or_restart", src_ref)
            if clk is not None:
                file_last_clock = clk
                last_clock = clk

            if current is None:
                start_segment("initial", src_ref)

            # Segment boundaries: process restart, runtime verified, resource reload, CASE boundary.
            if RE_VERIFIED_RUNTIME.search(stripped):
                if current.line_count > 0:
                    start_segment("process_start", src_ref)
                m = RE_VERIFIED_RUNTIME.search(stripped)
                assert m is not None
                current.evidence["c_api_version"].append(
                    evidence_entry(m.group(1).strip(), "runtime_observed", src_ref)
                )
                current.evidence["runtime_version"].append(
                    evidence_entry(m.group(2).strip(), "runtime_observed", src_ref)
                )
            elif RE_PROCESS_START.search(stripped) and current.line_count > 0 and current.output_size:
                start_segment("process_start", src_ref)

            if RE_RELOAD.search(stripped):
                if current.line_count > 0:
                    start_segment("resource_reload", src_ref)

            m_case = RE_CASE.match(stripped)
            m_scene = RE_SCENE.search(stripped)
            if m_case or m_scene:
                case_name = m_case.group(2) if m_case else m_scene.group(1)
                if current.line_count > 0 and current.scene not in ("unspecified", case_name):
                    start_segment("scene_change", src_ref, scene=case_name)
                else:
                    current.scene = case_name

            current.line_count += 1
            current.last_source_ref = src_ref

            # Parse resolved settings (API resolved + runtime observed sizes).
            m_res = RE_RESOLVED.search(stripped)
            if m_res:
                out_sz = f"{m_res.group(1)}x{m_res.group(2)}"
                dep_sz = f"{m_res.group(3)}x{m_res.group(4)}"
                if (
                    (current.output_size and current.output_size != out_sz)
                    or (current.primary_depth_size and current.primary_depth_size != dep_sz)
                ):
                    start_segment("resolution_change", src_ref)
                elif current.evidence["upscaler"]:
                    start_segment("config_apply_point", src_ref)
                current.output_size = out_sz
                current.primary_depth_size = dep_sz
                current.evidence["output_size"].append(
                    evidence_entry(out_sz, "runtime_observed", src_ref)
                )
                current.evidence["primary_depth_size"].append(
                    evidence_entry(dep_sz, "runtime_observed", src_ref)
                )
                kv_text = m_res.group(5)
                for km in RE_KV.finditer(kv_text):
                    raw_k, raw_v = km.group(1), km.group(2)
                    mapped = RESOLVED_KEY_MAP.get(raw_k)
                    if not mapped:
                        continue
                    if raw_v.lower() in ("n/a", "null", "none", "unknown"):
                        current.evidence[mapped].append(
                            evidence_entry(None, "unknown", src_ref, f"{raw_k}={raw_v}")
                        )
                    else:
                        note = ""
                        if raw_k == "upscalerType" and raw_v in UPSCALER_LABELS:
                            note = UPSCALER_LABELS[raw_v]
                        elif raw_k == "qualityDLSS" and raw_v in DLSS_LABELS:
                            note = DLSS_LABELS[raw_v]
                        elif raw_k == "renderPassGBufferRaytraceMode" and raw_v in GBUFFER_MODE_LABELS:
                            note = GBUFFER_MODE_LABELS[raw_v]
                        current.evidence[mapped].append(
                            evidence_entry(raw_v, "api_resolved", src_ref, note)
                        )

            # Parse sparse reference (explicitly source_inferred, NOT GPU observed!).
            m_sp = RE_SPARSE_REF.search(stripped)
            if m_sp:
                current.evidence["sparse_reference"].append(
                    evidence_entry(
                        sanitize_text(m_sp.group(2).strip()),
                        "source_inferred",
                        src_ref,
                        f"Reference gate from {m_sp.group(1)}; actual GPU dispatch remains unknown.",
                    )
                )

            # Parse configuration declarations (authored_config / pending_apply).
            m_decl = RE_DECLS.search(stripped)
            if m_decl:
                queued = m_decl.group(1) == "true"
                comp_upscaler = m_decl.group(2).strip()
                decl_body = m_decl.group(3)
                if queued:
                    current.has_pending_apply = True
                    current.evidence["pending_apply"].append(
                        evidence_entry(True, "pending_apply", src_ref, "queued=true in configuration declarations")
                    )
                else:
                    current.evidence["pending_apply"].append(
                        evidence_entry(False, "runtime_observed", src_ref, "queued=false")
                    )
                current.evidence["compositor_upscaler"].append(
                    evidence_entry(comp_upscaler, "runtime_observed", src_ref)
                )
                for dm in RE_DECL_BLOCK.finditer(decl_body):
                    fname = dm.group(1)
                    for item in dm.group(2).split(","):
                        if "=" not in item:
                            continue
                        dk, dv = item.split("=", 1)
                        dk, dv = dk.strip(), dv.strip()
                        mapped = DECL_KEY_MAP.get(dk)
                        if mapped:
                            current.evidence[mapped].append(
                                evidence_entry(
                                    dv if dv != "specified" else "<redacted>",
                                    "authored_config",
                                    src_ref,
                                    f"declared in {fname}",
                                )
                            )
                for km in RE_KV.finditer(decl_body):
                    if km.group(1).startswith("saved."):
                        sk = km.group(1)[6:]
                        short_k = sk[4:] if sk.startswith("rtx.") else sk
                        mapped = DECL_KEY_MAP.get(short_k)
                        if mapped:
                            current.evidence[mapped].append(
                                evidence_entry(
                                    km.group(2),
                                    "pending_apply" if queued else "authored_config",
                                    src_ref,
                                    f"saved UI option {sk}",
                                )
                            )

            # Status color/depth line (fallback runtime_observed dimensions).
            m_cd = RE_STATUS_COLOR_DEPTH.search(stripped)
            if m_cd:
                out_sz = f"{m_cd.group(1)}x{m_cd.group(2)}"
                dep_sz = f"{m_cd.group(3)}x{m_cd.group(4)}"
                if (
                    (current.output_size and current.output_size != out_sz)
                    or (current.primary_depth_size and current.primary_depth_size != dep_sz)
                ):
                    start_segment("resolution_change", src_ref, scene=current.scene)
                current.output_size = out_sz
                current.primary_depth_size = dep_sz
                if not current.evidence["output_size"]:
                    current.evidence["output_size"].append(
                        evidence_entry(out_sz, "runtime_observed", src_ref)
                    )
                if not current.evidence["primary_depth_size"]:
                    current.evidence["primary_depth_size"].append(
                        evidence_entry(dep_sz, "runtime_observed", src_ref)
                    )

            # Queue & DH & budget & warmup hints.
            m_q = RE_QUEUE_PEAK.search(stripped)
            if m_q:
                peak_v, busy_v = int(m_q.group(1)), int(m_q.group(2))
                current.queue_peak = peak_v if current.queue_peak is None else max(current.queue_peak, peak_v)
                current.longest_busy_frames = (
                    busy_v if current.longest_busy_frames is None else max(current.longest_busy_frames, busy_v)
                )
            m_qs = RE_QUEUED_SECTIONS.search(stripped)
            if m_qs:
                current.queued_sections_observed.append(int(m_qs.group(1)))

            m_dh = RE_DH_FLAG.search(stripped)
            if m_dh:
                val = m_dh.group(1).lower()
                norm = val in ("on", "true", "enabled") or (val.isdigit() and int(val) > 0)
                current.evidence["dh_enabled"].append(
                    evidence_entry(norm, "runtime_observed", src_ref, f"raw={val}")
                )

            m_lb = RE_LIGHTS_BUDGET.search(stripped)
            if m_lb:
                current.evidence["lights_budget"].append(
                    evidence_entry(int(m_lb.group(1)), "authored_config", src_ref)
                )

            m_wu = RE_WARMUP.search(stripped)
            if m_wu:
                current.evidence["warmup_frames"].append(
                    evidence_entry(int(m_wu.group(1)), "runtime_observed", src_ref)
                )

            # Native Present timing safety flag.
            if RE_PRESENT_TIMING.search(stripped) and "native present" in stripped.lower():
                current.present_timings_seen = True
                warnings.append(f"present_wait_not_summed:{src_ref}")

            # BlockLights snapshot counters.
            m_light = RE_LIGHT_STATUS.search(stripped)
            if m_light:
                snap = {
                    "raw": int(m_light.group(1)),
                    "merged": int(m_light.group(2)),
                    "range": int(m_light.group(3)),
                    "sealed": int(m_light.group(4)),
                    "power": int(m_light.group(5)),
                    "flood": m_light.group(6),
                    "eligible": int(m_light.group(7)),
                    "budgetDropped": int(m_light.group(8)),
                    "active": int(m_light.group(9)),
                    "added": int(m_light.group(10)),
                    "removed": int(m_light.group(11)),
                    "reconciles": int(m_light.group(12)),
                    "muted": int(m_light.group(13)),
                    "skippedBySection": int(m_light.group(14)) if m_light.group(14) is not None else None,
                    "source_ref": src_ref,
                }
                current.light_snapshots.append(snap)
                current.counters.observe("lights_added", snap["added"])
                current.counters.observe("lights_removed", snap["removed"])
                current.counters.observe("lights_reconciles", snap["reconciles"])

            # FramePathStats & RemixSession cumulative counters (split segment on counter reset).
            observed_pairs: list[tuple[str, int]] = []
            for key, pattern in COUNTER_REGEX_MAP:
                mc = pattern.search(stripped)
                if mc:
                    observed_pairs.append((key, int(mc.group(1))))
            if observed_pairs:
                # If submitted_frames dropped sharply, treat as a new segment / restart.
                for key, val in observed_pairs:
                    if key == "submitted_frames" and key in current.counters.last and val < current.counters.last[key]:
                        start_segment("counter_restart", src_ref, scene=current.scene)
                        current.line_count = 1
                        current.last_source_ref = src_ref
                        break
                for key, val in observed_pairs:
                    current.counters.observe(key, val)

            # MEASURED frame capture sections.
            m_meas = RE_MEASURED.search(stripped)
            if m_meas:
                tag = m_meas.group(1)
                start_ms, end_ms, count = int(m_meas.group(2)), int(m_meas.group(3)), int(m_meas.group(4))
                sample = summarize_frame_csv(csvs.get(tag), tag, start_ms, end_ms, count, gpu_samples, src_ref)
                sample["segment_index"] = current.index
                measured_runs.append(sample)

    # Apply manifest metadata explicitly labeled as authored_config (never overwriting runtime_observed).
    if segments:
        target_seg = segments[-1]
        for mk, evk in (
            ("dh_enabled", "dh_enabled"),
            ("lights_budget", "lights_budget"),
            ("warmup_frames", "warmup_frames"),
        ):
            if mk in meta and not target_seg.evidence[evk]:
                target_seg.evidence[evk].append(
                    evidence_entry(meta[mk], "authored_config", f"manifest:{label}")
                )

    if last_clock is None and not segments:
        warnings.append("no_parseable_log_lines")

    return {
        "label": label,
        "exists": True,
        "files_read": [f"<{label}>/{p.name}" for p in logs],
        "csvs_found": sorted(csvs.keys()),
        "duplicate_lines_skipped": duplicate_lines,
        "truncated_lines": truncated_lines,
        "empty_files": empty_files,
        "gpu_bad_rows": gpu_bad_rows,
        "warnings": sorted(set(warnings)),
        "metadata": sanitize_meta(meta),
        "segments": [s.to_dict() for s in segments],
        "measured_frames": measured_runs,
    }


def sanitize_meta(meta: dict[str, Any]) -> dict[str, Any]:
    allowed = (
        "variant",
        "round_index",
        "scene",
        "dh_enabled",
        "lights_budget",
        "warmup_frames",
        "queue_drained",
        "output_size",
        "primary_depth_size",
        "synthetic_fixture",
        "note",
    )
    out: dict[str, Any] = {}
    for k in allowed:
        if k in meta:
            v = meta[k]
            if v is None or isinstance(v, (bool, int, float, str)):
                out[k] = sanitize_text(v) if isinstance(v, str) else v
    return out


def latest_value(seg: dict[str, Any], field_name: str, allowed_prov: tuple[str, ...]) -> Any:
    """Return the latest non-null value obeying provenance priority order in allowed_prov."""
    entries = seg.get("evidence", {}).get(field_name, [])
    for prov in allowed_prov:
        for entry in reversed(entries):
            if entry.get("provenance") == prov and entry.get("value") is not None:
                return entry["value"]
    return None


def evaluate_comparability(runs: list[dict[str, Any]]) -> dict[str, Any]:
    """Check strict apples-to-apples comparability across runs."""
    reasons: list[str] = []
    if len(runs) < 2:
        reasons.append("insufficient_runs_for_comparison")
        return {
            "comparable": False,
            "design": "single_input",
            "round_sequence": [r["metadata"].get("variant") for r in runs],
            "reasons": reasons,
        }

    variants = [r["metadata"].get("variant") for r in runs]
    design = "unknown"
    if all(v in ("A", "B") for v in variants):
        if variants == ["A", "B", "B", "A"]:
            design = "full_abba"
        elif variants == ["A", "B"]:
            design = "single_round_ab"
            reasons.append("non_abba_sequence:single_round_ab")
        elif len(variants) == 4 and variants.count("A") == 2 and variants.count("B") == 2:
            design = "unbalanced_order_aabb_or_other"
            reasons.append(f"non_abba_sequence:{''.join(variants)}")
        else:
            design = "other_ab_sequence"
            reasons.append(f"non_abba_sequence:{''.join(variants)}")
    else:
        reasons.append("missing_or_invalid_ab_variant_labels")

    # Compare each measurement against its own segment. A later status dump or
    # manifest declaration must never overwrite evidence from the captured run.
    fields = {
        "output_size": "output_size",
        "primary_depth_size": "primary_depth_size",
        "scene": "scene",
        "dh_enabled": "dh",
        "lights_budget": "lights_budget",
        "path_min_bounces": "path_min_bounces",
        "path_max_bounces": "path_max_bounces",
        "upscaler": "upscaler",
        "dlss_quality": "dlss_quality",
        "ray_reconstruction": "ray_reconstruction",
        "frame_generation": "frame_generation",
        "gbuffer_raytrace_mode": "gbuffer_raytrace_mode",
        "warmup_frames": "warmup_frames",
    }
    values: dict[str, set[str]] = {key: set() for key in fields}
    if len({run["label"] for run in runs}) != len(runs):
        reasons.append("duplicate_run_labels")
    order = [run["metadata"].get("round_index") for run in runs]
    if any(index is not None for index in order):
        if any(type(index) is not int for index in order) or any(
            left >= right for left, right in zip(order, order[1:])
        ):
            reasons.append("invalid_round_order")

    for run in runs:
        label = run["label"]
        meta = run["metadata"]
        segments = run["segments"]
        measurements = run["measured_frames"]
        if not segments:
            reasons.append(f"no_segments:{label}")
            continue
        if not measurements:
            reasons.append(f"missing_measurement:{label}")
        elif any(not m.get("valid") for m in measurements):
            reasons.append(f"invalid_measurement:{label}")
        indices = {m["segment_index"] for m in measurements}
        if len(indices) > 1:
            reasons.append(f"multiple_measurement_segments:{label}")
        # Keep diagnostics useful for runs without samples. They cannot pass.
        seg = segments[max(indices)] if indices else segments[-1]
        if seg["has_pending_apply"]:
            reasons.append(f"pending_apply_settings:{label}")
        if seg["counter_resets"] or seg["reason"] in ("counter_restart", "clock_reset_or_restart"):
            reasons.append(f"counter_reset_detected:{label}")

        observed = {key: latest_value(seg, key, ("runtime_observed", "api_resolved", "authored_config"))
                    for key in fields}
        observed["output_size"] = seg["output_size"]
        observed["primary_depth_size"] = seg["primary_depth_size"]
        observed["scene"] = None if seg["scene"] == "unspecified" else seg["scene"]
        for key, value in observed.items():
            declared = meta.get(key)
            if value is not None and declared is not None and value != declared:
                reasons.append(f"manifest_conflict:{label}:{key}")
            if value is None and key in ("scene", "dh_enabled", "lights_budget", "warmup_frames"):
                value = declared
            if key == "dlss_quality" and observed["upscaler"] != "1":
                continue
            if value is None or value == "":
                reasons.append(f"missing_{key}:{label}")
                continue
            if key in ("output_size", "primary_depth_size") and not re.fullmatch(
                r"[1-9]\d*x[1-9]\d*", str(value)
            ):
                reasons.append(f"invalid_{key}:{label}")
            if key == "warmup_frames" and (type(value) is not int or value <= 0):
                reasons.append(f"zero_warmup:{label}")
            if key == "lights_budget" and (type(value) is not int or value <= 0):
                reasons.append(f"invalid_lights_budget:{label}")
            if key == "dh_enabled" and type(value) is not bool:
                reasons.append(f"invalid_dh_enabled:{label}")
            values[key].add(str(value))

        queue = seg["queue"]["drained"]
        declared_queue = meta.get("queue_drained")
        if queue is not None and declared_queue is not None and queue is not declared_queue:
            reasons.append(f"manifest_conflict:{label}:queue_drained")
        if queue is False or declared_queue is False:
            reasons.append(f"queue_not_drained:{label}")
        elif queue is not True and declared_queue is not True:
            reasons.append(f"queue_drain_unknown:{label}")

    for key, distinct in values.items():
        if len(distinct) > 1:
            reasons.append(f"{fields[key]}_mismatch:{sorted(distinct)}")

    return {
        "comparable": len(reasons) == 0,
        "design": design,
        "round_sequence": variants,
        "reasons": reasons,
    }


def build_report(inputs: list[tuple[str, Path]], manifest_path: Path | None) -> dict[str, Any]:
    manifest: dict[str, Any] = {}
    if manifest_path is not None and manifest_path.is_file():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8-sig"))
    run_meta_map: dict[str, dict[str, Any]] = manifest.get("runs", {})

    runs: list[dict[str, Any]] = []
    for label, path in inputs:
        runs.append(parse_input(label, path, run_meta_map.get(label)))

    comparability = evaluate_comparability(runs)
    # Resolve aliases without copying local paths to the exported report.
    if len({path.resolve() for _, path in inputs}) != len(inputs):
        comparability["reasons"].append("duplicate_run_inputs")
        comparability["comparable"] = False
    return {
        "tool": "Compare-P0Runtime.py",
        "version": TOOL_VERSION,
        "goal_status": "offline_evidence_only",
        "gpu_execution_verified": False,
        "visual_acceptance_verified": False,
        "present_wait_added_to_total": False,
        "api_boundary": API_BOUNDARY,
        "comparability": comparability,
        "runs": runs,
    }


def render_markdown(report: dict[str, Any]) -> str:
    lines: list[str] = []
    lines.append("# P0-2 Runtime Evidence Comparison (Sanitized)")
    lines.append("")
    lines.append(f"- Goal status: `{report['goal_status']}`")
    lines.append(f"- GPU execution verified: `{report['gpu_execution_verified']}`")
    lines.append(f"- Visual acceptance verified: `{report['visual_acceptance_verified']}`")
    lines.append(f"- Native Present wait added to total: `{report['present_wait_added_to_total']}`")
    comp = report["comparability"]
    lines.append(f"- Comparability: **`{comp['comparable']}`** (`{comp['design']}`, sequence `{comp['round_sequence']}`)")
    if comp["reasons"]:
        lines.append(f"- Incomparability reasons: {', '.join(f'`{r}`' for r in comp['reasons'])}")
    lines.append("")
    lines.append("## Public Source vs Paired C API Boundary")
    pub = report["api_boundary"]["public_reference"]
    paired = report["api_boundary"]["paired_interface"]
    lines.append(f"- Public ref: `rtx-remix-minecraft@{pub['rtx_remix_minecraft_commit']}`, `dxvk-remix@{pub['dxvk_remix_sparse_commit']}` (sparse), `dxvk-remix@{pub['dxvk_remix_sharc_commit']}` (SHaRC)")
    lines.append(f"- Paired DLL interface: `{paired['runtime_build']}` / C API `{paired['c_api_version']}` / `{paired['available_read_api']}`")
    lines.append("")
    for run in report["runs"]:
        lines.append(f"## Run `{run['label']}`")
        if not run["exists"]:
            lines.append("- Status: missing input")
            continue
        meta = run.get("metadata", {})
        if meta.get("synthetic_fixture"):
            lines.append("- **SYNTHETIC FIXTURE** (not a real GPU capture)")
        lines.append(f"- Files read: {', '.join(f'`{f}`' for f in run.get('files_read', []))}")
        lines.append(
            f"- Duplicates skipped: `{run['duplicate_lines_skipped']}`, truncated lines: `{run['truncated_lines']}`, empty files: `{len(run['empty_files'])}`"
        )
        if run["warnings"]:
            lines.append(f"- Warnings: {', '.join(f'`{w}`' for w in run['warnings'])}")
        for seg in run["segments"]:
            lines.append(
                f"### Segment {seg['index']} (`{seg['reason']}`, scene `{seg['scene']}`)"
            )
            lines.append(
                f"- Output: `{seg['output_size']}` | Primary depth: `{seg['primary_depth_size']}` | Pending apply: `{seg['has_pending_apply']}` | Counter resets: `{seg['counter_resets']}`"
            )
            lines.append(
                f"- Queue: peak=`{seg['queue']['peak']}`, longestBusyFrames=`{seg['queue']['longest_busy_frames']}`, drained=`{seg['queue']['drained']}`"
            )
            lines.append("")
            lines.append("| Field | Value | Provenance | Source |")
            lines.append("| --- | --- | --- | --- |")
            for field_name in (
                "runtime_version",
                "c_api_version",
                "output_size",
                "primary_depth_size",
                "upscaler",
                "dlss_quality",
                "ray_reconstruction",
                "frame_generation",
                "gbuffer_raytrace_mode",
                "sparse_enabled",
                "sparse_mode",
                "sparse_quality",
                "sparse_inactive_rtxdi_reuse",
                "sparse_reference",
                "rtxdi_enabled",
                "gpu_resident_scene",
                "gpu_dispatch",
                "path_min_bounces",
                "path_max_bounces",
                "dh_enabled",
                "lights_budget",
            ):
                entries = seg["evidence"].get(field_name, [])
                if not entries:
                    continue
                for e in entries[-2:]:
                    lines.append(
                        f"| `{field_name}` | `{e['value']}` | `{e['provenance']}` | `{e['source_ref']}` |"
                    )
            lines.append("")
            if seg["frame_path_deltas"]:
                lines.append("#### FramePathStats Segment Deltas")
                lines.append("")
                for k, v in sorted(seg["frame_path_deltas"].items()):
                    lines.append(f"- `{k}` = `{v}`")
                lines.append("")
            if seg["delayed_gpu_samples"]:
                lines.append("#### Delayed GPU Samples (non-blocking, interval-sampled)")
                lines.append("")
                lines.append(f"- `{json.dumps(seg['delayed_gpu_samples'], sort_keys=True)}`")
                lines.append("")
        if run["measured_frames"]:
            lines.append("### Frame Timing Samples")
            lines.append("")
            lines.append("| Tag | Valid | FPS | P50 ms | P95 ms | P99 ms | GPU util % | VRAM peak MiB |")
            lines.append("| --- | --- | --- | --- | --- | --- | --- | --- |")
            for mf in run["measured_frames"]:
                lines.append(
                    f"| `{mf['tag']}` | `{mf['valid']}` | `{mf.get('fps')}` | `{mf.get('P50_ms')}` "
                    f"| `{mf.get('P95_ms')}` | `{mf.get('P99_ms')}` | `{mf.get('gpu_util_mean_pct')}` "
                    f"| `{mf.get('vram_peak_mib')}` |"
                )
            lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Offline GTNH RTX Remix P0-2 runtime evidence parser and comparator (stdlib only)."
    )
    parser.add_argument(
        "--input",
        dest="inputs",
        action="append",
        required=True,
        help="Input log/report/sample file or directory (repeatable; UTF-8/Windows paths supported).",
    )
    parser.add_argument(
        "--label",
        dest="labels",
        action="append",
        default=[],
        help="Optional sanitized label paired positionally with --input.",
    )
    parser.add_argument(
        "--manifest",
        type=Path,
        default=None,
        help="Optional JSON manifest supplying variant (A/B), scene, dh_enabled, lights_budget, warmup_frames, queue_drained.",
    )
    parser.add_argument(
        "--format",
        choices=("json", "markdown", "both"),
        default="json",
        help="Stdout format when --json-out/--md-out are omitted (default: json).",
    )
    parser.add_argument("--json-out", type=Path, default=None, help="Write sanitized JSON report to path (UTF-8).")
    parser.add_argument("--md-out", type=Path, default=None, help="Write sanitized Markdown report to path (UTF-8).")
    parser.add_argument(
        "--fail-incomparable",
        action="store_true",
        help="Exit with code 2 when inputs are marked incomparable.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    pairs: list[tuple[str, Path]] = []
    for idx, raw in enumerate(args.inputs):
        label = args.labels[idx] if idx < len(args.labels) else f"input-{idx + 1}"
        # Ensure label itself cannot carry raw paths.
        safe_label = re.sub(r"[^A-Za-z0-9_.-]+", "_", label).strip("_") or f"input-{idx + 1}"
        pairs.append((safe_label, Path(raw)))

    report = build_report(pairs, args.manifest)
    json_text = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    md_text = render_markdown(report)

    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json_text, encoding="utf-8")
    if args.md_out is not None:
        args.md_out.parent.mkdir(parents=True, exist_ok=True)
        args.md_out.write_text(md_text, encoding="utf-8")

    if args.json_out is None and args.md_out is None:
        if args.format == "json":
            sys.stdout.write(json_text)
        elif args.format == "markdown":
            sys.stdout.write(md_text)
        else:
            sys.stdout.write(json_text)
            sys.stdout.write("\n---\n\n")
            sys.stdout.write(md_text)

    if args.fail_incomparable and not report["comparability"]["comparable"]:
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
