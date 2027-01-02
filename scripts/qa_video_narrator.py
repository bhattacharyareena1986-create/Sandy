#!/usr/bin/env python3
"""
Sandy OS — QA Audio-Narrated Video Synthesizer (Pure Python 3 Stdlib + espeak-ng + ffmpeg).

Guarantees a non-zero, ffprobe-validated H.264/AAC MP4 (>10 KB) at <artifacts-dir>/qa-narrated-video.mp4:
  1. Validates any captured MP4 via ffprobe (duration > 1.0s, video stream present, size > 10 KB).
  2. Falls back deterministically to a 4.5s/slide 720x1280 H.264 slideshow built from all QA PNGs.
  3. Falls back deterministically to a 10-second 720x1280 Slate Summary video if no PNGs exist.
  4. Muxes spoken `espeak-ng` WAV narration (or clean AAC silence fallback if espeak-ng fails).
"""

from __future__ import annotations

import argparse
import json
import math
import shutil
import struct
import subprocess
import tempfile
import wave
from pathlib import Path
from typing import Any, Optional

try:
    from sandy_deep_xray_engine import scrub_text
except ImportError:
    from scripts.sandy_deep_xray_engine import scrub_text

MIN_VALID_MP4_BYTES = 10_240
MIN_VALID_MP4_DURATION_SEC = 1.0


def build_narration_script(dossier: dict[str, Any]) -> str:
    p2 = dossier.get("pillar_2_wiring_and_zero_stub", {})
    p3 = dossier.get("pillar_3_apk_binary_and_16kb", {})
    p4 = dossier.get("pillar_4_emulator_e2e_and_vitals", {})
    p5 = dossier.get("pillar_5_owasp_masvs_security", {})

    flows = p4.get("flows", [])
    passed = sum(1 for f in flows if f.get("status") == "PASS")
    total = len(flows)
    cold_ms = (p4.get("cold_start") or {}).get("total_time_ms")
    pss_mb = (p4.get("memory") or {}).get("total_pss_mb")
    crashes = int(p4.get("crash_anr_line_count") or 0)
    page_16kb = p3.get("page_16kb_compliant")
    sec_status = p5.get("security_status", "UNKNOWN")

    parts = [
        "Sandy OS Automated Cloud QA and Deep X-Ray Report.",
    ]
    if total > 0:
        parts.append(f"Maestro executed {total} end-to-end flows with {passed} passed.")
    else:
        parts.append("Visual verification slideshow assembled from QA screenshots.")
    if cold_ms is not None:
        parts.append(f"Measured cold start time was {cold_ms} milliseconds.")
    if pss_mb is not None:
        parts.append(f"Application memory footprint was {pss_mb} megabytes total PSS.")
    if p3.get("apk_present"):
        parts.append(
            f"APK binary size is {p3.get('apk_size_mb')} megabytes with 16 kilobyte ELF alignment "
            f"{'verified' if page_16kb else 'requiring attention'}."
        )
    parts.append(
        f"Static wiring scanned {p2.get('composable_count', 0)} composables with security status {sec_status}."
    )
    if crashes > 0:
        parts.append(f"Warning: {crashes} crash or ANR log lines were detected. Inspect the Deep X-Ray summary.")
    else:
        parts.append("Zero fatal crashes or ANRs were detected during the run.")
    return scrub_text(" ".join(parts))


def synthesize_audio_wav(narration: str, wav_path: Path) -> str:
    wav_path.parent.mkdir(parents=True, exist_ok=True)
    if shutil.which("espeak-ng"):
        res = subprocess.run(
            ["espeak-ng", "-s", "162", "-v", "en", "-w", str(wav_path), narration],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0 and wav_path.is_file() and wav_path.stat().st_size > 100:
            return "espeak-ng"

    # Pure stdlib PCM WAV fallback when espeak-ng binary is absent or fails
    sample_rate = 16000
    duration_sec = 4.0
    n_samples = int(sample_rate * duration_sec)
    with wave.open(str(wav_path), "w") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        frames = bytearray()
        for i in range(n_samples):
            t = i / sample_rate
            freq = 440.0 if t < 1.5 else (523.25 if t < 3.0 else 659.25)
            amp = 0.08 * math.sin(2.0 * math.pi * freq * t)
            frames.extend(struct.pack("<h", int(amp * 32767)))
        wf.writeframes(bytes(frames))
    return "stdlib_pcm_fallback"


def probe_duration_sec(media_path: Path) -> float:
    if not shutil.which("ffprobe") or not media_path.is_file():
        return 0.0
    res = subprocess.run(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            str(media_path),
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    try:
        return max(0.0, float(res.stdout.strip()))
    except ValueError:
        return 0.0


def is_valid_mp4(mp4_path: Path) -> bool:
    if not mp4_path.is_file() or mp4_path.stat().st_size <= MIN_VALID_MP4_BYTES:
        return False
    if shutil.which("ffprobe"):
        res = subprocess.run(
            [
                "ffprobe",
                "-v",
                "error",
                "-select_streams",
                "v:0",
                "-show_entries",
                "stream=codec_name",
                "-show_entries",
                "format=duration",
                "-of",
                "json",
                str(mp4_path),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode != 0:
            return False
        try:
            info = json.loads(res.stdout or "{}")
            streams = info.get("streams") or []
            duration = float((info.get("format") or {}).get("duration") or 0.0)
            return len(streams) > 0 and duration > MIN_VALID_MP4_DURATION_SEC
        except (ValueError, TypeError, json.JSONDecodeError):
            return False
    data = mp4_path.read_bytes()
    return b"ftyp" in data[:64] and b"moov" in data


def find_source_video(artifacts_dir: Path) -> Optional[Path]:
    candidates = sorted(
        [
            p
            for p in artifacts_dir.rglob("*.mp4")
            if p.name != "qa-narrated-video.mp4"
            and not p.name.startswith("_")
            and is_valid_mp4(p)
        ],
        key=lambda p: (0 if ("qa_flow04" in p.name or "qa-journey" in p.name) else 1, -p.stat().st_size),
    )
    return candidates[0] if candidates else None


def build_slideshow_from_screenshots(screenshots: list[Path], out_mp4: Path, target_duration_sec: float) -> bool:
    if not screenshots or not shutil.which("ffmpeg"):
        return False
    per_slide = max(4.5, target_duration_sec / max(1, len(screenshots)))
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as tf:
        concat_path = Path(tf.name)
        for img in screenshots:
            tf.write(f"file '{img.resolve().as_posix()}'\n")
            tf.write(f"duration {per_slide:.2f}\n")
        tf.write(f"file '{screenshots[-1].resolve().as_posix()}'\n")
    try:
        res = subprocess.run(
            [
                "ffmpeg",
                "-y",
                "-f",
                "concat",
                "-safe",
                "0",
                "-i",
                str(concat_path),
                "-vf",
                "scale=720:1280:force_original_aspect_ratio=decrease,pad=720:1280:(ow-iw)/2:(oh-ih)/2:color=#0f172a,format=yuv420p",
                "-r",
                "24",
                "-c:v",
                "libx264",
                "-preset",
                "fast",
                "-pix_fmt",
                "yuv420p",
                str(out_mp4),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        return res.returncode == 0 and out_mp4.is_file() and out_mp4.stat().st_size > 0
    finally:
        concat_path.unlink(missing_ok=True)


def build_slate_summary_video(ffmpeg_bin: str, out_mp4: Path, duration_sec: float) -> bool:
    res = subprocess.run(
        [
            ffmpeg_bin,
            "-y",
            "-f",
            "lavfi",
            "-i",
            f"color=c=#0f172a:s=720x1280:d={max(10.0, duration_sec):.2f}",
            "-r",
            "24",
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-pix_fmt",
            "yuv420p",
            str(out_mp4),
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    return res.returncode == 0 and out_mp4.is_file() and out_mp4.stat().st_size > 0


def generate_narrated_video(artifacts_dir: Path, dossier_path: Path, output_video: Path) -> dict[str, Any]:
    artifacts_dir.mkdir(parents=True, exist_ok=True)
    dossier: dict[str, Any] = {}
    if dossier_path.is_file():
        try:
            dossier = json.loads(dossier_path.read_text(encoding="utf-8"))
        except Exception:
            dossier = {}

    narration_text = build_narration_script(dossier)
    (artifacts_dir / "qa-narration-script.txt").write_text(narration_text + "\n", encoding="utf-8")

    wav_path = artifacts_dir / "qa-narration.wav"
    tts_engine = synthesize_audio_wav(narration_text, wav_path)
    audio_dur = probe_duration_sec(wav_path) or 8.0

    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
        return {"ok": False, "reason": "ffmpeg not installed", "tts_engine": tts_engine}

    src_video = find_source_video(artifacts_dir)
    temp_slideshow: Optional[Path] = None
    video_source_kind = "recorded_mp4"

    if src_video is None:
        screenshots = sorted(
            {p for p in artifacts_dir.rglob("*.png") if p.is_file() and p.stat().st_size > 100},
            key=lambda p: p.name,
        )
        if screenshots:
            video_source_kind = "screenshot_slideshow"
            temp_slideshow = artifacts_dir / "_screenshots_slideshow.mp4"
            if build_slideshow_from_screenshots(screenshots, temp_slideshow, max(audio_dur, len(screenshots) * 4.5)):
                src_video = temp_slideshow
        if src_video is None:
            video_source_kind = "telemetry_slate_fallback"
            temp_slideshow = artifacts_dir / "_telemetry_slate.mp4"
            if build_slate_summary_video(ffmpeg_bin, temp_slideshow, max(10.0, audio_dur)):
                src_video = temp_slideshow

    if src_video is None or not src_video.is_file():
        return {"ok": False, "reason": "no video/screenshot source available", "tts_engine": tts_engine}

    video_dur = probe_duration_sec(src_video) or audio_dur
    pad_sec = max(0.0, audio_dur - video_dur)
    vf_filter = (
        f"scale=trunc(iw/2)*2:trunc(ih/2)*2,tpad=stop_mode=clone:stop_duration={pad_sec:.2f},format=yuv420p"
        if pad_sec > 0.25
        else "scale=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p"
    )

    tmp_output = artifacts_dir / "_qa-narrated-video.tmp.mp4"
    tmp_output.unlink(missing_ok=True)
    mux_cmd = [
        ffmpeg_bin,
        "-y",
        "-i",
        str(src_video),
        "-i",
        str(wav_path),
        "-vf",
        vf_filter,
        "-c:v",
        "libx264",
        "-preset",
        "fast",
        "-pix_fmt",
        "yuv420p",
        "-c:a",
        "aac",
        "-b:a",
        "128k",
        "-movflags",
        "+faststart",
        str(tmp_output),
    ]
    res = subprocess.run(mux_cmd, capture_output=True, text=True, check=False)

    if res.returncode != 0 or not is_valid_mp4(tmp_output):
        # Fallback mux using synthetic AAC anullsrc audio if WAV input failed
        tmp_output.unlink(missing_ok=True)
        silent_cmd = [
            ffmpeg_bin,
            "-y",
            "-i",
            str(src_video),
            "-f",
            "lavfi",
            "-i",
            "anullsrc=channel_layout=mono:sample_rate=16000",
            "-shortest",
            "-vf",
            "scale=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p",
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-pix_fmt",
            "yuv420p",
            "-c:a",
            "aac",
            "-b:a",
            "96k",
            "-movflags",
            "+faststart",
            str(tmp_output),
        ]
        res = subprocess.run(silent_cmd, capture_output=True, text=True, check=False)
        if res.returncode == 0:
            tts_engine = f"{tts_engine}+aac_silent_fallback"

    if temp_slideshow is not None:
        temp_slideshow.unlink(missing_ok=True)

    ok = res.returncode == 0 and is_valid_mp4(tmp_output)
    if ok:
        tmp_output.replace(output_video)
    else:
        tmp_output.unlink(missing_ok=True)

    meta = {
        "ok": ok,
        "output_video": output_video.as_posix(),
        "size_bytes": output_video.stat().st_size if output_video.is_file() else 0,
        "duration_sec": round(probe_duration_sec(output_video), 2) if output_video.is_file() else 0.0,
        "video_source_kind": video_source_kind,
        "tts_engine": tts_engine,
        "audio_duration_sec": round(audio_dur, 2),
    }
    if not ok:
        meta["ffmpeg_stderr"] = (res.stderr or "")[-400:]
    print(f"QA Video Narrator result: {json.dumps(meta)}")
    return meta


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Synthesize audio-narrated QA MP4 video")
    parser.add_argument("--artifacts-dir", type=Path, default=Path("qa-artifacts"))
    parser.add_argument("--dossier-path", type=Path, default=Path("qa-artifacts/sandy-deep-xray-dossier.json"))
    parser.add_argument("--output-video", type=Path, default=Path("qa-artifacts/qa-narrated-video.mp4"))
    args = parser.parse_args(argv)

    res = generate_narrated_video(args.artifacts_dir, args.dossier_path, args.output_video)
    return 0 if res.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
