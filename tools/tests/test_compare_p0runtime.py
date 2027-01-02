#!/usr/bin/env python3
"""Unit and CLI tests for tools/Compare-P0Runtime.py (stdlib only)."""

from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
TOOL_PATH = REPO_ROOT / "tools" / "Compare-P0Runtime.py"
FIXTURES = REPO_ROOT / "tools" / "tests" / "p0-runtime"
REAL_COUNTEREXAMPLE_ENV = os.environ.get("P0_COUNTEREXAMPLE_DIR", "")
REAL_COUNTEREXAMPLE = Path(REAL_COUNTEREXAMPLE_ENV) if REAL_COUNTEREXAMPLE_ENV else None

SPEC = importlib.util.spec_from_file_location("compare_p0_runtime", TOOL_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = MOD
SPEC.loader.exec_module(MOD)


def write_synthetic_run(
    root: Path,
    *,
    tag: str,
    out_size: str = "2560x1440",
    depth_size: str = "1707x960",
    queued: str = "false",
    upscaler: str = "1",
    dlss: str = "3",
    rr: str = "True",
    fg: str = "False",
    gbuf: str = "1",
    min_b: str = "1",
    max_b: str = "3",
    dh: str = "off",
    budget: int = 128,
    warmup: int = 210,
    queue_peak: int = 0,
    queued_end: int = 0,
    frames: list[int] | None = None,
    include_reset: bool = False,
    include_duplicate: bool = False,
    include_truncated: bool = False,
    include_present: bool = False,
    gpu_rows: list[str] | None = None,
    counter_step: int = 100,
) -> Path:
    root.mkdir(parents=True, exist_ok=True)
    ow, oh = out_size.split("x")
    dw, dh_px = depth_size.split("x")
    fake_dir = "C:" + "\\Users\\FakeUser\\instance\\remix-sdk"
    lines = [
        f"[12:00:00] [Client thread/INFO] [RTXRemixGTNH/]: Verified RTX Remix runtime (C API 0.19.0): dir={fake_dir} d3d9='dxvk-remix (remix-main+2555bbc3)' d3d9Sha256=ABCDEF0123456789ABCDEF0123456789 bridgeSha256=1234567890ABCDEF1234567890ABCDEF",
        f"[12:00:01] [Client thread/INFO] [RTXRemixGTNH/]: RTX resolved settings (output {ow}x{oh}, primary depth {dw}x{dh_px}): graphicsPreset=4 raytraceModePreset=0 renderPassGBufferRaytraceMode={gbuf} gpuResidentScene=True sparseRendering.enableSparseRendering=True sparseRendering.mode=1 sparseRendering.quality=0.3 sparseRendering.samplingRate=0.25 sparseRendering.maxSamplingRate=0.75 sparseRendering.enableRtxdiReuseForInactivePixels=n/a useRTXDI=True di.enableTemporalReuse=True di.enableSpatialReuse=True di.spatialSamples=2 di.initialSampleCount=3 pathMinBounces={min_b} pathMaxBounces={max_b} upscalerType={upscaler} qualityDLSS={dlss} enableRayReconstruction={rr} dlfg.enable={fg}",
        f"[12:00:01] [Client thread/INFO] [RTXRemixGTNH/]: RTX sparse reference (dxvk-remix 98b84ec8, dispatch unknown): preGateRate=0.25 configGate=check-device-and-capacity",
        f"[12:00:01] [Client thread/INFO] [RTXRemixGTNH/]: RTX configuration declarations (queued={queued}, compositorUpscaler={upscaler}): DXVK_USE_RTXDI=secret_env_val rtx.conf[pathMaxBounces=3,sparseRendering.enableRtxdiReuseForInactivePixels=True] saved.rtx.pathMaxBounces=3",
        f"[12:00:02] [Client thread/INFO] [RTXRemixGTNH/]: scene=factory_606_synth DH={dh} maxBlockLights={budget} warmupFrames={warmup}",
        f"[12:00:03] [Client thread/INFO] [RTXRemixGTNH/]: RTX Remix on: 100 submitted frames, 100 RTX primary terrain frames, 0 queued (0 MiB), 4 early pass-0 candidates, 100 same-frame scene composites, 96 late raster composites, 20 deferred water composites, 2 depth-only translucent composites, 10 stained glass/ice composites, 10 clear glass composites, terrain queue peak={queue_peak} longestBusyFrames=0, late checks=96 optics=20 models=10 host=4 weather=2, finalDepthCopies=10 borrowedDepth=90 handDepthCopies=2 borrowedHandDepth=98 finalColorCopies=5 tiledColorFrames=95 writtenColorTiles=12 sampledColorTiles=300 hybridColorFrames=95 writtenHybridTiles=8 sampledHybridTiles=300 weatherColorCopies=1 weatherBorrowedHandDepth=2 waterPassDepthFrames=15 glassPassDepthFrames=5 waterWithClearGlassFrames=3 offscreenCutoutFrames=1 pass0WrittenSamples=3 pass0FallbackSamples=1 gpuProofEarlyPass=3 earlyReject=0 gpuProofLatePass=3 lateReject=1 regionalSamples=1 directGroups=10 regionalGroups=12 lateOwnedOptics=15 lateHostOptics=5 mixedChecks=10 mixedSamples=2 mixedInvalid=0 mixedDirectGroups=8 mixedTotalGroups=10 hostOnlyChecks=0 hostOnlySamples=0 hostOnlyInvalid=0 hostOnlyDirectGroups=0 hostOnlyTotalGroups=0 handChecks=10 handSamples=2 handInvalid=0 handVerifiedGroups=8 handTotalGroups=10 terrainChecks=10 terrainFull=8 terrainPartial=1 terrainReject=1 terrainDirectGroups=18 terrainGroups=20, lights raw=200 merged=180 range=10 sealed=20 power=30 flood=boundary:0/64/0 eligible=120 budgetDropped=0 active=120 added=120 removed=0 reconciles=1 muted=0 skippedBySection=12, RTX color {ow}x{oh}, primary depth {dw}x{dh_px}.",
    ]
    if include_duplicate:
        lines.append(lines[1])
    if include_truncated:
        lines.append("[12:00:04] [Client thread/INFO] [RTXRemixGTNH/]: RTX configuration declarations (queued=false, compositorUpscaler=1): rtx.conf[pathMaxBounces=3")
    if include_present:
        lines.append("[12:00:04] [Client thread/INFO] [RTXRemixGTNH/]: Native Present wait=4.2 ms (already inside frame total)")
    if include_reset:
        # Simulate a counter rollback inside the same file.
        lines.append(
            f"[12:00:05] [Client thread/INFO] [RTXRemixGTNH/]: RTX Remix on: 20 submitted frames, {queued_end} queued (0 MiB), 20 same-frame scene composites, 20 late raster composites, terrain queue peak={queue_peak} longestBusyFrames=0, finalColorCopies=1, finalDepthCopies=2, borrowedDepth=18, RTX color {ow}x{oh}, primary depth {dw}x{dh_px}."
        )
    else:
        total = 100 + counter_step
        lines.append(
            f"[12:00:05] [Client thread/INFO] [RTXRemixGTNH/]: RTX Remix on: {total} submitted frames, {total} RTX primary terrain frames, {queued_end} queued (0 MiB), {4 + 2} early pass-0 candidates, {total} same-frame scene composites, {96 + counter_step} late raster composites, {20 + 10} deferred water composites, 2 depth-only translucent composites, 10 stained glass/ice composites, 10 clear glass composites, terrain queue peak={queue_peak} longestBusyFrames=0, late checks={96 + counter_step} optics=25 models=12 host=4 weather=3, finalDepthCopies=12 borrowedDepth={90 + counter_step - 2} handDepthCopies=3 borrowedHandDepth={98 + counter_step - 1} finalColorCopies=7 tiledColorFrames={95 + counter_step - 2} writtenColorTiles=15 sampledColorTiles=360 hybridColorFrames={95 + counter_step - 2} writtenHybridTiles=10 sampledHybridTiles=360 weatherColorCopies=2 weatherBorrowedHandDepth=3 waterPassDepthFrames=20 glassPassDepthFrames=7 waterWithClearGlassFrames=4 offscreenCutoutFrames=2 pass0WrittenSamples=4 pass0FallbackSamples=1 gpuProofEarlyPass=4 earlyReject=0 gpuProofLatePass=4 lateReject=1 regionalSamples=1 directGroups=10 regionalGroups=12 lateOwnedOptics=18 lateHostOptics=6 mixedChecks=12 mixedSamples=3 mixedInvalid=0 mixedDirectGroups=12 mixedTotalGroups=15 hostOnlyChecks=0 hostOnlySamples=0 hostOnlyInvalid=0 hostOnlyDirectGroups=0 hostOnlyTotalGroups=0 handChecks=12 handSamples=3 handInvalid=0 handVerifiedGroups=12 handTotalGroups=15 terrainChecks=12 terrainFull=10 terrainPartial=1 terrainReject=1 terrainDirectGroups=22 terrainGroups=24, lights raw=200 merged=180 range=10 sealed=20 power=30 flood=boundary:0/64/0 eligible=120 budgetDropped=0 active=120 added=125 removed=5 reconciles=2 muted=0 skippedBySection=14, RTX color {ow}x{oh}, primary depth {dw}x{dh_px}."
        )

    if frames is not None:
        lines.append(f"[12:00:06] MEASURED {tag} from=1767326400000 to=1767326405000 frames={len(frames)}")
        csv_lines = ["frame,ns"] + [f"{i},{ns}" for i, ns in enumerate(frames)]
        (root / f"{tag}.csv").write_text("\n".join(csv_lines) + "\n", encoding="utf-8-sig")
    if gpu_rows is not None:
        (root / "gpu.csv").write_text("\n".join(gpu_rows) + "\n", encoding="utf-8-sig")

    (root / "fml-client-latest.log").write_text("\n".join(lines) + "\n", encoding="utf-8-sig")
    return root


class CompareP0RuntimeTest(unittest.TestCase):
    def test_sanitized_missing_fields_fixture_never_infers_gpu_state(self) -> None:
        fixture = FIXTURES / "missing_fields_sanitized"
        report = MOD.build_report([("missing", fixture)], None)
        self.assertFalse(report["gpu_execution_verified"])
        self.assertFalse(report["visual_acceptance_verified"])
        self.assertEqual(report["goal_status"], "offline_evidence_only")
        self.assertFalse(report["comparability"]["comparable"])
        run = report["runs"][0]
        self.assertTrue(run["exists"])
        seg = run["segments"][-1]
        self.assertEqual(seg["output_size"], "1280x720")
        self.assertEqual(seg["primary_depth_size"], "742x418")
        # Absent fields must remain explicit unknown provenance, never inferred disabled or enabled.
        for field_name in ("sparse_enabled", "rtxdi_enabled", "gpu_resident_scene", "gpu_dispatch", "gbuffer_raytrace_mode"):
            entries = seg["evidence"][field_name]
            self.assertTrue(all(e["provenance"] == "unknown" for e in entries), field_name)
        self.assertEqual(run["measured_frames"], [])

    @unittest.skipUnless(REAL_COUNTEREXAMPLE is not None and REAL_COUNTEREXAMPLE.is_dir(), "P0_COUNTEREXAMPLE_DIR not set")
    def test_real_counterexample_log_is_redacted_and_keeps_missing_fields_unknown(self) -> None:
        assert REAL_COUNTEREXAMPLE is not None
        report = MOD.build_report([("real_missing", REAL_COUNTEREXAMPLE)], None)
        dumped = json.dumps(report, ensure_ascii=False)
        md = MOD.render_markdown(report)
        for text in (dumped, md):
            self.assertIsNone(MOD.RE_WIN_PATH.search(text), "Found unredacted Windows drive path")
            self.assertNotIn("d3d9Sha256=8F3A", text)
        seg = report["runs"][0]["segments"][-1]
        self.assertEqual(seg["output_size"], "1280x720")
        self.assertEqual(seg["primary_depth_size"], "742x418")
        self.assertTrue(all(e["provenance"] == "unknown" for e in seg["evidence"]["sparse_enabled"]))
        self.assertTrue(all(e["provenance"] == "unknown" for e in seg["evidence"]["gpu_dispatch"]))

    def test_synthetic_complete_abba_fixture_is_comparable_and_reports_percentiles(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            manifest = json.loads((FIXTURES / "synthetic_abba" / "manifest.json").read_text(encoding="utf-8"))
            manifest_path = base / "manifest.json"
            manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
            gpu = [
                "2026/01/02 12:00:01.000,96.0,7100.0",
                "2026/01/02 12:00:02.000,98.0,7180.0",
            ]
            # Fixed synthetic frame durations in ns (~18.0 ms to ~26.0 ms).
            frames_a = [18_000_000 + i * 80_000 for i in range(100)]
            frames_b = [17_500_000 + i * 70_000 for i in range(100)]
            inputs = []
            for label, frames in (("A1", frames_a), ("B1", frames_b), ("B2", frames_b), ("A2", frames_a)):
                d = write_synthetic_run(
                    base / label,
                    tag=label,
                    frames=frames,
                    gpu_rows=gpu,
                    include_duplicate=True,
                    include_truncated=True,
                    include_present=True,
                )
                inputs.append((label, d))

            report = MOD.build_report(inputs, manifest_path)
            self.assertTrue(report["comparability"]["comparable"], report["comparability"]["reasons"])
            self.assertEqual(report["comparability"]["design"], "full_abba")
            self.assertFalse(report["gpu_execution_verified"])
            self.assertFalse(report["visual_acceptance_verified"])
            self.assertFalse(report["present_wait_added_to_total"])

            r0 = report["runs"][0]
            self.assertEqual(r0["duplicate_lines_skipped"], 1)
            self.assertEqual(r0["truncated_lines"], 1)
            seg = r0["segments"][-1]
            # Provenance separation check:
            self.assertEqual(seg["evidence"]["sparse_reference"][0]["provenance"], "source_inferred")
            self.assertEqual(seg["evidence"]["sparse_inactive_rtxdi_reuse"][0]["provenance"], "unknown")
            self.assertEqual(seg["evidence"]["gpu_dispatch"][0]["provenance"], "unknown")
            self.assertEqual(seg["evidence"]["upscaler"][0]["provenance"], "api_resolved")
            self.assertTrue(any(e["provenance"] == "authored_config" for e in seg["evidence"]["path_max_bounces"]))
            # Delta counter check:
            deltas = seg["frame_path_deltas"]
            self.assertEqual(deltas["same_frame_composites"], 100)
            self.assertEqual(deltas["final_color_copies"], 2)
            self.assertEqual(deltas["final_depth_copies"], 2)
            self.assertEqual(deltas["water_pass_depth_frames"], 5)
            self.assertEqual(deltas["weather_color_copies"], 1)
            self.assertEqual(deltas["hand_verified_groups"], 4)
            # Delayed GPU samples reported separately:
            self.assertTrue(seg["delayed_gpu_samples"]["interval_sampled_non_blocking"])
            self.assertEqual(seg["delayed_gpu_samples"]["pass0_written"], 1)
            # Frame timing stats exist and exclude Native Present wait:
            mf = r0["measured_frames"][0]
            self.assertTrue(mf["valid"])
            self.assertIsNotNone(mf["fps"])
            self.assertIsNotNone(mf["P50_ms"])
            self.assertIsNotNone(mf["P95_ms"])
            self.assertIsNotNone(mf["P99_ms"])
            self.assertFalse(mf["present_wait_added_to_total"])
            # Redaction check:
            serialized = json.dumps(report, ensure_ascii=False)
            self.assertNotIn("FakeUser", serialized)
            self.assertNotIn("secret_env_val", serialized)

    def test_optics_fallbacks_are_distinct_from_replays_draw_calls_and_cache_hits(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "fml-client-latest.log"
            log.write_text(
                "RTX Remix on: 100 submitted frames, passDepthFallbacks=7 passDepthReplays=4 "
                "passDepthReplayCalls=20 passDepthMaskHits=3\n"
                "RTX Remix on: 200 submitted frames, passDepthFallbacks=13 passDepthReplays=6 "
                "passDepthReplayCalls=29 passDepthMaskHits=6\n", encoding="utf-8")
            delta = MOD.parse_input("stats", log)["segments"][-1]["frame_path_deltas"]
            self.assertEqual(delta["pass_depth_fallbacks"], 6)
            self.assertEqual(delta["pass_depth_replays"], 2)
            self.assertEqual(delta["pass_depth_replay_calls"], 9)
            self.assertEqual(delta["pass_depth_mask_hits"], 3)

    def test_log_reset_and_counter_rollback_are_detected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = write_synthetic_run(Path(tmp) / "reset", tag="R", include_reset=True)
            report = MOD.build_report([("R", d)], None)
            run = report["runs"][0]
            self.assertGreaterEqual(len(run["segments"]), 2)
            self.assertTrue(any(s["reason"] == "counter_restart" for s in run["segments"]))

    def test_same_output_different_primary_depth_is_incomparable(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            inputs = []
            for label, depth in (("A1", "1707x960"), ("B1", "1280x720"), ("B2", "1280x720"), ("A2", "1707x960")):
                inputs.append((label, write_synthetic_run(base / label, tag=label, out_size="2560x1440", depth_size=depth)))
            mpath = base / "manifest.json"
            mpath.write_text(json.dumps({"runs": {l: {"variant": l[0], "warmup_frames": 210, "queue_drained": True} for l, _ in inputs}}), encoding="utf-8")
            report = MOD.build_report(inputs, mpath)
            self.assertFalse(report["comparability"]["comparable"])
            self.assertTrue(any("primary_depth_size_mismatch" in r for r in report["comparability"]["reasons"]))

    def test_pending_apply_and_single_round_ab_are_incomparable(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            a = write_synthetic_run(base / "A", tag="A", queued="true")
            b = write_synthetic_run(base / "B", tag="B", queued="false")
            mpath = base / "manifest.json"
            mpath.write_text(json.dumps({"runs": {
                "A": {"variant": "A", "warmup_frames": 210, "queue_drained": True},
                "B": {"variant": "B", "warmup_frames": 210, "queue_drained": True},
            }}), encoding="utf-8")
            report = MOD.build_report([("A", a), ("B", b)], mpath)
            self.assertFalse(report["comparability"]["comparable"])
            self.assertEqual(report["comparability"]["design"], "single_round_ab")
            reasons = report["comparability"]["reasons"]
            self.assertTrue(any("non_abba_sequence:single_round_ab" in r for r in reasons))
            self.assertTrue(any("pending_apply_settings:A" in r for r in reasons))

    def test_incomparable_dh_bounces_budget_warmup_and_queue(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            a1 = write_synthetic_run(base / "A1", tag="A1", dh="off", max_b="3", budget=128, warmup=210, queued_end=0)
            b1 = write_synthetic_run(base / "B1", tag="B1", dh="on", max_b="2", budget=256, warmup=0, queued_end=5)
            b2 = write_synthetic_run(base / "B2", tag="B2", dh="on", max_b="2", budget=256, warmup=0, queued_end=5)
            a2 = write_synthetic_run(base / "A2", tag="A2", dh="off", max_b="3", budget=128, warmup=210, queued_end=0)
            mpath = base / "manifest.json"
            mpath.write_text(json.dumps({"runs": {l: {"variant": l[0]} for l in ("A1", "B1", "B2", "A2")}}), encoding="utf-8")
            report = MOD.build_report([("A1", a1), ("B1", b1), ("B2", b2), ("A2", a2)], mpath)
            self.assertFalse(report["comparability"]["comparable"])
            reasons = " ".join(report["comparability"]["reasons"])
            for expected in ("dh_mismatch", "path_max_bounces_mismatch", "lights_budget_mismatch", "zero_warmup:B1", "queue_not_drained:B1"):
                self.assertIn(expected, reasons)

    def test_abba_requires_independent_inputs_in_declared_round_order(self) -> None:
        manifest = FIXTURES / "synthetic_abba" / "manifest.json"
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            inputs = [(label, write_synthetic_run(base / label, tag=label, frames=[12_000_000, 16_000_000]))
                      for label in ("A1", "B1", "B2", "A2")]
            self.assertTrue(MOD.build_report(inputs, manifest)["comparability"]["comparable"])
            duplicate = [(label, inputs[0][1]) for label, _ in inputs]
            comparison = MOD.build_report(duplicate, manifest)["comparability"]
            self.assertFalse(comparison["comparable"])
            self.assertIn("duplicate_run_inputs", comparison["reasons"])
            inputs[1], inputs[2] = inputs[2], inputs[1]
            comparison = MOD.build_report(inputs, manifest)["comparability"]
            self.assertFalse(comparison["comparable"])
            self.assertIn("invalid_round_order", comparison["reasons"])

    def test_manifest_cannot_hide_mismatched_or_incomplete_rounds(self) -> None:
        manifest = FIXTURES / "synthetic_abba" / "manifest.json"
        faults = (
            ({"dh": "on"}, "dh_mismatch"),
            ({"queued_end": 4}, "queue_not_drained:B2"),
            ({"budget": 256}, "lights_budget_mismatch"),
            ({"warmup": 0}, "zero_warmup:B2"),
            ({"warmup": 99}, "warmup_frames_mismatch"),
            ({"frames": None}, "missing_measurement:B2"),
            ({"include_reset": True}, "counter_reset_detected:B2"),
            ({"depth_size": "960x540"}, "primary_depth_size_mismatch"),
        )
        for changes, reason in faults:
            with self.subTest(changes=changes), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                meta = json.loads(manifest.read_text(encoding="utf-8"))
                inputs = []
                for label in ("A1", "B1", "B2", "A2"):
                    meta["runs"][label]["primary_depth_size"] = "1707x960"
                    opts = {"frames": [10_000_000, 15_000_000]}
                    if label == "B2":
                        opts.update(changes)
                    inputs.append((label, write_synthetic_run(root / label, tag=label, **opts)))
                config = root / "manifest.json"
                config.write_text(json.dumps(meta), encoding="utf-8")
                comparison = MOD.build_report(inputs, config)["comparability"]
                self.assertFalse(comparison["comparable"], reason)
                self.assertIn(reason, " ".join(comparison["reasons"]))

    def test_each_measured_round_must_have_its_own_complete_evidence(self) -> None:
        manifest = FIXTURES / "synthetic_abba" / "manifest.json"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            inputs = [
                (label, write_synthetic_run(root / label, tag=label, frames=[10_000_000, 15_000_000]))
                for label in ("A1", "B1", "B2", "A2")
            ]
            log = root / "B2" / "fml-client-latest.log"
            original = log.read_text(encoding="utf-8-sig")
            absent = "\n".join(line for line in original.splitlines() if "primary depth" not in line)
            for text, reason in (
                (absent, "missing_primary_depth_size:B2"),
                (original.replace("scene=factory_606_synth", "scene=night_forest"), "scene_mismatch"),
                (original.replace("frames=2", "frames=3"), "invalid_measurement:B2"),
                (original.replace("MEASURED B2", "MEASURED nonexistent"), "invalid_measurement:B2"),
                (original.replace("from=1767326400000", "from=1767326406000"), "invalid_measurement:B2"),
                (original.replace("qualityDLSS=3", "qualityDLSS=n/a"), "missing_dlss_quality:B2"),
                (original.replace("MEASURED B2", "Reloading ResourceManager: changed\nMEASURED B2"),
                 "missing_primary_depth_size:B2"),
            ):
                with self.subTest(reason=reason):
                    log.write_text(text, encoding="utf-8")
                    report = MOD.build_report(inputs, manifest)
                    self.assertFalse(report["comparability"]["comparable"])
                    self.assertIn(reason, " ".join(report["comparability"]["reasons"]))
            log.write_text(original, encoding="utf-8")
            self.assertTrue(MOD.build_report(inputs, manifest)["comparability"]["comparable"])
            (root / "B2/B2.csv").write_text("frame,ns\n0,15000000\n0,10000000\n", encoding="utf-8")
            bad = MOD.build_report(inputs, manifest)
            self.assertFalse(bad["comparability"]["comparable"])
            self.assertFalse(bad["runs"][2]["measured_frames"][0]["valid"])

    def test_corrupt_csv_omits_fps_and_percentiles(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            d = write_synthetic_run(base / "C", tag="C", frames=[20_000_000, 21_000_000])
            (d / "C.csv").write_text("frame,ns\n0,20000000\n1,-5\n", encoding="utf-8")
            report = MOD.build_report([("C", d)], None)
            mf = report["runs"][0]["measured_frames"][0]
            self.assertFalse(mf["valid"])
            self.assertIsNone(mf["fps"])
            self.assertIsNone(mf["P50_ms"])
            self.assertIsNone(mf["P95_ms"])
            self.assertIsNone(mf["P99_ms"])

    def test_cli_help_and_utf8_outputs(self) -> None:
        help_res = subprocess.run(
            [sys.executable, str(TOOL_PATH), "--help"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            check=False,
        )
        self.assertEqual(help_res.returncode, 0)
        self.assertIn("--manifest", help_res.stdout)
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "中文输出"
            json_out = out_dir / "report.json"
            md_out = out_dir / "report.md"
            res = subprocess.run(
                [
                    sys.executable,
                    str(TOOL_PATH),
                    "--input",
                    str(FIXTURES / "missing_fields_sanitized"),
                    "--label",
                    "missing",
                    "--json-out",
                    str(json_out),
                    "--md-out",
                    str(md_out),
                    "--fail-incomparable",
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
                check=False,
            )
            self.assertEqual(res.returncode, 2)
            parsed = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertEqual(parsed["tool"], "Compare-P0Runtime.py")
            md = md_out.read_text(encoding="utf-8")
            self.assertIn("P0-2 Runtime Evidence Comparison", md)
            self.assertIn("`unknown`", md)


if __name__ == "__main__":
    unittest.main()
