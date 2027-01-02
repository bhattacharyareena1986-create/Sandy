#!/usr/bin/env python3
"""
Sandy OS — 5-Pillar Deep X-Ray Forensic Dossier Engine (Pure Python 3 Stdlib).

Produces:
  - <artifacts-dir>/sandy-deep-xray-dossier.json
  - <artifacts-dir>/sandy-deep-xray-summary.md
  - <artifacts-dir>/filtered-crash-logcat.txt
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any, Optional

APP_ID = "com.sandyos.supermixed.app"
COLD_START_TARGET_MS = 5000
EMULATOR_COLD_START_CEILING_MS = 15000
MEMORY_4GB_CEILING_MB = 2048.0
MEMORY_HEALTHY_PSS_MB = 350.0
ELF_16KB_ALIGN = 0x4000
MAX_CRASH_LINES = 50

SKIP_DIRS = {
    ".git",
    ".gradle",
    "build",
    "node_modules",
    "qa-artifacts",
    ".idea",
    ".kotlin",
    "__pycache__",
}

SCRUB_RULES: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"AIza[0-9A-Za-z_-]{20,}"), "[REDACTED_GOOGLE_API_KEY]"),
    (re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_OPENAI_KEY]"),
    (re.compile(r"\bgsk_[A-Za-z0-9_-]{16,}\b"), "[REDACTED_GROQ_KEY]"),
    (re.compile(r"\bgh[pousr]_[A-Za-z0-9_-]{16,}\b"), "[REDACTED_GITHUB_TOKEN]"),
    (re.compile(r"\bnvapi-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_NVIDIA_KEY]"),
    (re.compile(r"\bcsk-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_CEREBRAS_KEY]"),
    (re.compile(r"(?i)(Authorization\s*:\s*Bearer\s+)[^\s\"']+"), r"\1[REDACTED_TOKEN]"),
    (re.compile(r"(?i)(Bearer\s+)[A-Za-z0-9._-]{16,}"), r"\1[REDACTED_TOKEN]"),
    (re.compile(r"(?i)([?&](?:key|token|api_key|access_token)=)[^&\s]+"), r"\1[REDACTED]"),
    (re.compile(r"-----BEGIN [A-Z ]+PRIVATE KEY-----[\s\S]*?-----END [A-Z ]+PRIVATE KEY-----"), "[REDACTED_PRIVATE_KEY]"),
    (re.compile(r"\b[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}\b"), "[REDACTED_EMAIL]"),
]

CRASH_KEYWORDS = (
    "FATAL EXCEPTION",
    "AndroidRuntime",
    "ANR in",
    "OutOfMemoryError",
    "Fatal signal",
    "backtrace:",
    "CrashGuard",
)


def scrub_text(value: str) -> str:
    cleaned = value
    for rx, repl in SCRUB_RULES:
        cleaned = rx.sub(repl, cleaned)
    return cleaned


def scrub_recursive(obj: Any) -> Any:
    if isinstance(obj, str):
        return scrub_text(obj)
    if isinstance(obj, list):
        return [scrub_recursive(item) for item in obj]
    if isinstance(obj, dict):
        return {str(k): scrub_recursive(v) for k, v in obj.items()}
    return obj


def _iter_repo_files(repo_root: Path):
    for dirpath, dirnames, filenames in os.walk(repo_root):
        dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
        for fname in sorted(filenames):
            yield Path(dirpath) / fname


def _run_git(repo_root: Path, args: list[str]) -> Optional[str]:
    if not (repo_root / ".git").exists():
        return None
    try:
        res = subprocess.run(
            ["git", *args],
            cwd=repo_root,
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode == 0:
            return res.stdout
    except Exception:
        return None
    return None


def _classify_commit(subject: str) -> str:
    s = subject.lower()
    if any(k in s for k in ("maestro", "emulator", "qa", "workflow", "ci", "apk", "build-apk")):
        return "CI / QA Automation"
    if any(k in s for k in ("lumina", "image", "flux", "imagen")):
        return "Image Studio (LUMINA)"
    if any(k in s for k in ("chronos", "video", "veo", "storyboard", "mp4", "vfx")):
        return "Video Studio (CHRONOS)"
    if any(k in s for k in ("worker", "cloudflare", "gateway", "wrangler")):
        return "Cloudflare Smart Gateway"
    if any(k in s for k in ("auth", "security", "keystore", "firebase", "appcheck")):
        return "Security & Auth"
    if any(k in s for k in ("compose", "ui", "screen", "navigation", "theme")):
        return "Android UI / Compose"
    return "Core / Multi-Module"


# ---------------------------------------------------------------------------
# PILLAR 1: Day-1-to-HEAD Evolution & Prompt-Worthiness Audit
# ---------------------------------------------------------------------------
def build_pillar_1(repo_root: Path) -> dict[str, Any]:
    git_raw = _run_git(repo_root, ["log", "--reverse", "--format=%H|%cI|%s"])
    if git_raw is not None:
        commits = [ln.split("|", 2) for ln in git_raw.splitlines() if ln.count("|") >= 2]
        areas: Counter[str] = Counter()
        for _, _, subj in commits:
            areas[_classify_commit(subj)] += 1
        git_evolution = {
            "git_available": True,
            "total_commits": len(commits),
            "first_commit_sha": commits[0][0][:12] if commits else None,
            "first_commit_date": commits[0][1] if commits else None,
            "head_commit_sha": commits[-1][0][:12] if commits else None,
            "head_commit_date": commits[-1][1] if commits else None,
            "feature_area_breakdown": dict(areas.most_common()),
            "recent_milestones": [
                {"sha": c[0][:8], "date": c[1], "subject": c[2][:120]}
                for c in commits[-10:]
            ],
        }
    else:
        git_evolution = {
            "git_available": False,
            "note": "No .git directory in sandbox; GitHub Actions checkout must use fetch-depth: 0 for full Day-1 history.",
        }

    buckets: dict[str, dict[str, int]] = defaultdict(lambda: {"files": 0, "loc": 0})
    total_files = 0
    total_loc = 0
    for fp in _iter_repo_files(repo_root):
        rel = fp.relative_to(repo_root).as_posix()
        ext = fp.suffix.lower()
        if ext in (".kt", ".kts") and "app/src/main" in rel:
            bucket = "Android Main Kotlin"
        elif ext in (".kt", ".kts") and "app/src/test" in rel:
            bucket = "Android Unit & Robolectric Tests"
        elif ext in (".ts", ".tsx", ".js", ".mjs") and "cloudflare" in rel:
            bucket = "Cloudflare Worker Gateway"
        elif rel.startswith(".maestro/") and ext in (".yaml", ".yml"):
            bucket = "Maestro E2E Flows"
        elif rel.startswith(".github/workflows/") and ext in (".yaml", ".yml"):
            bucket = "GitHub Actions Workflows"
        elif rel.startswith("scripts/") and ext in (".py", ".sh", ".mjs"):
            bucket = "Automation & QA Scripts"
        elif ext == ".xml" and "app/src/main/res" in rel:
            bucket = "Android XML Resources & Manifest"
        else:
            continue

        try:
            lines = fp.read_text(encoding="utf-8", errors="replace").splitlines()
            non_blank = sum(1 for ln in lines if ln.strip())
        except OSError:
            non_blank = 0
        buckets[bucket]["files"] += 1
        buckets[bucket]["loc"] += non_blank
        total_files += 1
        total_loc += non_blank

    return {
        "git_evolution": git_evolution,
        "codebase_inventory": {
            "total_tracked_source_files": total_files,
            "total_non_blank_loc": total_loc,
            "modules": dict(sorted(buckets.items())),
        },
        "prompt_worthiness_verdict": "GENUINE_MULTI_MODULE_PRODUCTION_CODEBASE" if total_loc > 5000 else "INSUFFICIENT_SOURCE",
    }


# ---------------------------------------------------------------------------
# PILLAR 2: Zero-Stub, Zero-Fake-Button & Wiring Integrity Map
# ---------------------------------------------------------------------------
def build_pillar_2(repo_root: Path) -> dict[str, Any]:
    main_java = repo_root / "app" / "src" / "main" / "java"
    composables: list[str] = []
    test_tags: list[dict[str, Any]] = []
    viewmodels: list[str] = []
    repositories: list[str] = []
    ai_models: set[str] = set()

    todos: list[str] = []
    empty_clicks: list[str] = []
    swallowed_catches: list[str] = []

    rx_composable = re.compile(r"@Composable\s+(?:private\s+|internal\s+)?fun\s+([A-Za-z0-9_]+)")
    rx_test_tag = re.compile(r'\.testTag\(\s*"([^"]+)"\s*\)')
    rx_vm = re.compile(r"\bclass\s+([A-Za-z0-9_]*(?:ViewModel|Controller))\b")
    rx_repo = re.compile(r"\bclass\s+([A-Za-z0-9_]*(?:Repository|Engine|Router))\b")
    rx_models = re.compile(r'"((?:gemini|imagen|veo)-[A-Za-z0-9._-]+|@cf/[A-Za-z0-9._/-]+|(?:lumina|chronos)_[a-z0-9_]+)"')
    rx_todo = re.compile(r"\bTODO\s*\(|\bFIXME\b|\bNotImplementedError\b")
    rx_empty_click = re.compile(r"\bonClick\s*=\s*\{\s*\}")
    rx_empty_catch = re.compile(r"\bcatch\s*\([^)]*\)\s*\{\s*\}")

    for fp in sorted(main_java.rglob("*.kt")) if main_java.exists() else []:
        rel = fp.relative_to(repo_root).as_posix()
        txt = fp.read_text(encoding="utf-8", errors="replace")

        for m in rx_composable.finditer(txt):
            composables.append(m.group(1))
        for m in rx_vm.finditer(txt):
            viewmodels.append(f"{m.group(1)} ({rel})")
        for m in rx_repo.finditer(txt):
            repositories.append(f"{m.group(1)} ({rel})")
        for m in rx_models.finditer(txt):
            ai_models.add(m.group(1))

        for line_no, line in enumerate(txt.splitlines(), start=1):
            for tm in rx_test_tag.finditer(line):
                test_tags.append({"tag": tm.group(1), "location": f"{rel}:{line_no}"})
            if rx_todo.search(line):
                todos.append(f"{rel}:{line_no}: {line.strip()[:120]}")
            if rx_empty_click.search(line):
                empty_clicks.append(f"{rel}:{line_no}: {line.strip()[:120]}")
            if rx_empty_catch.search(line):
                swallowed_catches.append(f"{rel}:{line_no}: {line.strip()[:120]}")

    # Multi-line empty onClick/catch scan
    for fp in sorted(main_java.rglob("*.kt")) if main_java.exists() else []:
        rel = fp.relative_to(repo_root).as_posix()
        txt = fp.read_text(encoding="utf-8", errors="replace")
        for rx, target in ((rx_empty_click, empty_clicks), (rx_empty_catch, swallowed_catches)):
            for m in rx.finditer(txt):
                ln = txt[: m.start()].count("\n") + 1
                coord = f"{rel}:{ln}:"
                if not any(existing.startswith(coord) for existing in target):
                    target.append(f"{coord} {m.group(0).replace(chr(10), ' ')}")

    return {
        "composable_count": len(composables),
        "sample_composables": sorted(set(composables))[:40],
        "test_tag_count": len(test_tags),
        "test_tags_sample": test_tags[:50],
        "viewmodels_and_controllers": sorted(set(viewmodels)),
        "repositories_and_engines": sorted(set(repositories)),
        "wired_ai_model_ids": sorted(ai_models),
        "defects": {
            "todo_or_not_implemented_count": len(todos),
            "todo_or_not_implemented": todos[:30],
            "empty_onclick_count": len(empty_clicks),
            "empty_onclick": empty_clicks[:30],
            "swallowed_catch_count": len(swallowed_catches),
            "swallowed_catch": swallowed_catches[:30],
        },
        "wiring_status": "CLEAN" if (len(todos) == 0 and len(empty_clicks) == 0) else "DEFECTS_FOUND",
    }


# ---------------------------------------------------------------------------
# PILLAR 3: APK Binary, 16 KB Page-Size (ELF64 PT_LOAD) & SDK Compliance
# ---------------------------------------------------------------------------
def _inspect_elf_alignment(raw: bytes) -> dict[str, Any]:
    if len(raw) < 64 or raw[:4] != b"\x7fELF":
        return {"is_elf": False}
    ei_class = raw[4]  # 1 = ELF32, 2 = ELF64
    ei_data = raw[5]   # 1 = LE, 2 = BE
    endian = "<" if ei_data == 1 else ">"
    if ei_class != 2:
        return {"is_elf": True, "bits": 32, "page_16kb_compliant": True, "note": "32-bit ABI"}

    e_phoff = struct.unpack_from(f"{endian}Q", raw, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", raw, 54)
    load_aligns: list[int] = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + 56 > len(raw):
            break
        p_type = struct.unpack_from(f"{endian}I", raw, off)[0]
        if p_type == 1:  # PT_LOAD
            p_align = struct.unpack_from(f"{endian}Q", raw, off + 48)[0]
            load_aligns.append(p_align)

    min_align = min(load_aligns) if load_aligns else 0
    return {
        "is_elf": True,
        "bits": 64,
        "pt_load_count": len(load_aligns),
        "min_p_align_hex": hex(min_align),
        "page_16kb_compliant": min_align >= ELF_16KB_ALIGN,
    }


def _parse_gradle_sdks(repo_root: Path) -> dict[str, Any]:
    gradle_path = repo_root / "app" / "build.gradle.kts"
    if not gradle_path.is_file():
        return {}
    txt = gradle_path.read_text(encoding="utf-8", errors="replace")
    m_compile = re.search(r"compileSdk\s*=\s*(\d+)|release\((\d+)\)", txt)
    m_min = re.search(r"minSdk\s*=\s*(\d+)", txt)
    m_target = re.search(r"targetSdk\s*=\s*(\d+)", txt)
    m_app_id = re.search(r'applicationId\s*=\s*"([^"]+)"', txt)
    m_ver_code = re.search(r"versionCode\s*=\s*(\d+)", txt)
    m_ver_name = re.search(r'versionName\s*=\s*"([^"]+)"', txt)
    compile_sdk = (m_compile.group(1) or m_compile.group(2)) if m_compile else None
    return {
        "applicationId": m_app_id.group(1) if m_app_id else None,
        "compileSdk": int(compile_sdk) if compile_sdk else None,
        "minSdk": int(m_min.group(1)) if m_min else None,
        "targetSdk": int(m_target.group(1)) if m_target else None,
        "versionCode": int(m_ver_code.group(1)) if m_ver_code else None,
        "versionName": m_ver_name.group(1) if m_ver_name else None,
    }


def build_pillar_3(repo_root: Path, apk_path: Path) -> dict[str, Any]:
    sdk_info = _parse_gradle_sdks(repo_root)
    if not apk_path.is_file():
        return {
            "apk_present": False,
            "apk_path": apk_path.as_posix(),
            "sdk_config": sdk_info,
            "status": "APK_NOT_BUILT",
        }

    apk_bytes = apk_path.stat().st_size
    dex_files: list[str] = []
    dex_uncompressed_bytes = 0
    abi_inventory: dict[str, list[dict[str, Any]]] = defaultdict(list)
    unaligned_64bit_libs: list[dict[str, Any]] = []
    total_64bit_libs = 0

    with zipfile.ZipFile(apk_path, "r") as zf:
        for info in zf.infolist():
            fn = info.filename
            if fn.endswith(".dex") and "/" not in fn:
                dex_files.append(fn)
                dex_uncompressed_bytes += info.file_size
            elif fn.startswith("lib/") and fn.endswith(".so"):
                parts = fn.split("/")
                abi = parts[1] if len(parts) >= 3 else "unknown"
                so_name = parts[-1]
                elf_meta = _inspect_elf_alignment(zf.read(info))
                entry = {
                    "name": so_name,
                    "size_kb": round(info.file_size / 1024.0, 1),
                    **elf_meta,
                }
                abi_inventory[abi].append(entry)
                if elf_meta.get("bits") == 64:
                    total_64bit_libs += 1
                    if not elf_meta.get("page_16kb_compliant", False):
                        unaligned_64bit_libs.append({"abi": abi, **entry})

    return {
        "apk_present": True,
        "apk_path": apk_path.as_posix(),
        "apk_size_bytes": apk_bytes,
        "apk_size_mb": round(apk_bytes / (1024.0 * 1024.0), 2),
        "dex_count": len(dex_files),
        "dex_files": sorted(dex_files),
        "dex_total_mb": round(dex_uncompressed_bytes / (1024.0 * 1024.0), 2),
        "sdk_config": sdk_info,
        "native_abis": sorted(abi_inventory.keys()),
        "total_64bit_so_count": total_64bit_libs,
        "unaligned_16kb_so_count": len(unaligned_64bit_libs),
        "unaligned_16kb_so_details": unaligned_64bit_libs[:30],
        "page_16kb_compliant": len(unaligned_64bit_libs) == 0,
        "so_inventory_summary": {abi: len(items) for abi, items in sorted(abi_inventory.items())},
    }


# ---------------------------------------------------------------------------
# PILLAR 4: Live Cloud Emulator E2E Execution & Android Vitals Telemetry
# ---------------------------------------------------------------------------
def build_pillar_4(artifacts_dir: Path, maestro_exit_code: Optional[int]) -> dict[str, Any]:
    cold_file = artifacts_dir / "cold-start.txt"
    total_ms: Optional[int] = None
    this_ms: Optional[int] = None
    wait_ms: Optional[int] = None
    cold_source: Optional[str] = None
    cold_status_raw: Optional[str] = None
    if cold_file.is_file():
        craw = cold_file.read_text(encoding="utf-8", errors="replace")
        m_t = re.search(r"TotalTime:\s*(\d+)", craw)
        m_th = re.search(r"ThisTime:\s*(\d+)", craw)
        m_w = re.search(r"WaitTime:\s*(\d+)", craw)
        m_st = re.search(r"Status:\s*([A-Za-z0-9_-]+)", craw)
        cold_status_raw = m_st.group(1) if m_st else None
        this_ms = int(m_th.group(1)) if m_th else None
        wait_ms = int(m_w.group(1)) if m_w else None
        if m_t:
            total_ms = int(m_t.group(1))
            cold_source = "TotalTime"
        elif m_th:
            total_ms = int(m_th.group(1))
            cold_source = "ThisTime (TotalTime absent)"
        elif m_w:
            total_ms = int(m_w.group(1))
            cold_source = f"WaitTime fallback (TotalTime absent{', Status: ' + cold_status_raw if cold_status_raw else ''})"

    mem_candidates = [
        artifacts_dir / "meminfo_post_qa.txt",
        artifacts_dir / "meminfo.txt",
        artifacts_dir / "meminfo_baseline.txt",
    ]
    mem_file = next((p for p in mem_candidates if p.is_file() and p.stat().st_size > 0), None)
    pss_mb: Optional[float] = None
    rss_mb: Optional[float] = None
    mem_source: Optional[str] = None
    for candidate in mem_candidates:
        if not candidate.is_file() or candidate.stat().st_size == 0:
            continue
        mraw = candidate.read_text(encoding="utf-8", errors="replace")
        m_pss = re.search(r"TOTAL PSS:\s*(\d+)", mraw) or re.search(r"^\s*TOTAL:?\s+(\d+)\b", mraw, re.M)
        m_rss = re.search(r"TOTAL RSS:\s*(\d+)", mraw)
        if m_pss:
            pss_mb = round(int(m_pss.group(1)) / 1024.0, 1)
            mem_source = candidate.name
            if m_rss:
                rss_mb = round(int(m_rss.group(1)) / 1024.0, 1)
            break

    junit_files = sorted(artifacts_dir.glob("maestro-junit-*.xml"))
    if not junit_files and (artifacts_dir / "maestro-junit.xml").is_file():
        junit_files = [artifacts_dir / "maestro-junit.xml"]
    flows: list[dict[str, Any]] = []
    for junit_file in junit_files:
        try:
            root = ET.parse(junit_file).getroot()
            for tc in root.findall(".//testcase"):
                name = tc.attrib.get("name") or tc.attrib.get("classname") or junit_file.stem
                dur = float(tc.attrib.get("time", "0") or 0.0)
                fail = tc.find("failure")
                err = tc.find("error")
                skip = tc.find("skipped")
                if fail is not None or err is not None:
                    node = fail if fail is not None else err
                    msg = scrub_text((node.attrib.get("message") or node.text or "Failure").strip())
                    flows.append({"name": name, "status": "FAIL", "duration_sec": dur, "detail": msg[:300]})
                elif skip is not None:
                    flows.append({"name": name, "status": "SKIP", "duration_sec": dur, "detail": "Skipped"})
                else:
                    flows.append({"name": name, "status": "PASS", "duration_sec": dur, "detail": ""})
        except ET.ParseError as exc:
            flows.append({"name": junit_file.stem, "status": "FAIL", "duration_sec": 0.0, "detail": str(exc)})

    maestro_out = artifacts_dir / "maestro-output"
    maestro_files = {
        "manifests": 0,
        "commands": 0,
        "hierarchies": 0,
        "crash_reports": 0,
        "anr_reports": 0,
        "mp4_recordings": [],
    }
    if maestro_out.exists():
        for fp in sorted(maestro_out.rglob("*")):
            if not fp.is_file():
                continue
            nl = fp.name.lower()
            rel = fp.relative_to(artifacts_dir).as_posix()
            if nl == "manifest.json":
                maestro_files["manifests"] += 1
            elif nl == "commands.json":
                maestro_files["commands"] += 1
            elif "hierarchy" in nl or "screen-hierarchy" in rel:
                maestro_files["hierarchies"] += 1
            elif nl == "crash-report.txt":
                maestro_files["crash_reports"] += 1
            elif nl == "anr-report.txt":
                maestro_files["anr_reports"] += 1
            elif fp.suffix.lower() == ".mp4":
                maestro_files["mp4_recordings"].append(rel)
            if nl in ("device-logcat.txt", "crash-report.txt", "anr-report.txt"):
                fp.write_text(scrub_text(fp.read_text(encoding="utf-8", errors="replace")), encoding="utf-8")

    # Scrub raw-logcat.txt in place & extract crashes/ANRs
    raw_logcat = artifacts_dir / "raw-logcat.txt"
    crash_lines: list[str] = []
    if raw_logcat.is_file():
        scrubbed_log = scrub_text(raw_logcat.read_text(encoding="utf-8", errors="replace"))
        raw_logcat.write_text(scrubbed_log, encoding="utf-8")
        lines = scrubbed_log.splitlines()
        seen: set[int] = set()
        for idx, line in enumerate(lines):
            is_crash = any(k in line for k in CRASH_KEYWORDS)
            is_app_err = APP_ID in line and re.search(r"\b[EF]/|\bERROR\b|\bException\b", line) is not None
            if is_crash or is_app_err:
                for j in range(max(0, idx - 1), min(len(lines), idx + 12)):
                    if j not in seen:
                        seen.add(j)
                        crash_lines.append(lines[j])

    filtered_path = artifacts_dir / "filtered-crash-logcat.txt"
    filtered_path.parent.mkdir(parents=True, exist_ok=True)
    if crash_lines:
        filtered_path.write_text("\n".join(crash_lines[:200]) + "\n", encoding="utf-8")
    else:
        filtered_path.write_text("Zero FATAL EXCEPTION, AndroidRuntime, ANR, or OOM entries detected.\n", encoding="utf-8")

    screenshots = sorted(
        {
            fp.relative_to(artifacts_dir).as_posix()
            for fp in artifacts_dir.rglob("*.png")
            if fp.is_file()
        }
    )
    narrated_video = artifacts_dir / "qa-narrated-video.mp4"

    cold_verdict = (
        "UNKNOWN"
        if total_ms is None
        else (
            "PASS"
            if total_ms < COLD_START_TARGET_MS
            else (
                "PASS (EMULATOR_SW_GPU_CALIBRATED)"
                if total_ms <= EMULATOR_COLD_START_CEILING_MS
                else "SLOW (>15000 ms)"
            )
        )
    )

    return {
        "emulator_telemetry_present": any(
            p.is_file() for p in (cold_file, raw_logcat)
        ) or mem_file is not None or bool(junit_files),
        "maestro_exit_code": maestro_exit_code,
        "flows": flows,
        "cold_start": {
            "total_time_ms": total_ms,
            "this_time_ms": this_ms,
            "wait_time_ms": wait_ms,
            "source": cold_source,
            "status_raw": cold_status_raw,
            "target_ms": COLD_START_TARGET_MS,
            "emulator_ceiling_ms": EMULATOR_COLD_START_CEILING_MS,
            "within_target": (total_ms < COLD_START_TARGET_MS) if total_ms is not None else None,
            "within_emulator_ceiling": (total_ms <= EMULATOR_COLD_START_CEILING_MS) if total_ms is not None else None,
            "verdict": cold_verdict,
        },
        "memory": {
            "source_file": mem_source,
            "total_pss_mb": pss_mb,
            "total_rss_mb": rss_mb,
            "device_4gb_ceiling_mb": MEMORY_4GB_CEILING_MB,
            "within_4gb_ceiling": (pss_mb <= MEMORY_4GB_CEILING_MB) if pss_mb is not None else None,
            "healthy_footprint": (pss_mb < MEMORY_HEALTHY_PSS_MB) if pss_mb is not None else None,
        },
        "maestro_output_index": maestro_files,
        "screenshots_count": len(screenshots),
        "screenshots": screenshots,
        "crash_anr_line_count": len(crash_lines),
        "crash_anr_excerpt": crash_lines[:MAX_CRASH_LINES],
        "narrated_video": {
            "present": narrated_video.is_file() and narrated_video.stat().st_size > 10_240,
            "path": narrated_video.as_posix(),
            "size_bytes": narrated_video.stat().st_size if narrated_video.is_file() else 0,
        },
    }


# ---------------------------------------------------------------------------
# PILLAR 5: OWASP MASVS v2.1 Static Security Scan & Secret Masking
# ---------------------------------------------------------------------------
def build_pillar_5(repo_root: Path) -> dict[str, Any]:
    manifest_path = repo_root / "app" / "src" / "main" / "AndroidManifest.xml"
    manifest_txt = manifest_path.read_text(encoding="utf-8", errors="replace") if manifest_path.is_file() else ""

    allow_backup_false = 'android:allowBackup="false"' in manifest_txt
    cleartext_false = 'android:usesCleartextTraffic="false"' in manifest_txt
    exported_true_components = len(re.findall(r'android:exported="true"', manifest_txt))

    http_cleartext_hits: list[str] = []
    insecure_crypto_hits: list[str] = []
    trust_all_hits: list[str] = []
    secret_hits: list[str] = []

    rx_http = re.compile(r'"http://(?!localhost\b|127\.0\.0\.1\b|schemas\.android\.com|www\.w3\.org)[^"]+"')
    rx_weak_crypto = re.compile(r'"AES/ECB|"DES/|"RC4"')
    rx_trust_all = re.compile(r"TrustAll|ALLOW_ALL_HOSTNAME_VERIFIER|HostnameVerifier\s*\{[^}]*\btrue\b")

    main_java = repo_root / "app" / "src" / "main" / "java"
    for fp in sorted(main_java.rglob("*.kt")) if main_java.exists() else []:
        rel = fp.relative_to(repo_root).as_posix()
        txt = fp.read_text(encoding="utf-8", errors="replace")
        for line_no, line in enumerate(txt.splitlines(), start=1):
            if rx_http.search(line):
                http_cleartext_hits.append(f"{rel}:{line_no}")
            if rx_weak_crypto.search(line):
                insecure_crypto_hits.append(f"{rel}:{line_no}")
            if rx_trust_all.search(line):
                trust_all_hits.append(f"{rel}:{line_no}")
            for rx, _ in SCRUB_RULES[:6]:
                if rx.search(line):
                    secret_hits.append(f"{rel}:{line_no}")

    findings_count = len(http_cleartext_hits) + len(insecure_crypto_hits) + len(trust_all_hits) + len(secret_hits)
    return {
        "masvs_standard": "OWASP MASVS v2.1 Static Baseline",
        "masvs_storage_1_allow_backup_false": allow_backup_false,
        "masvs_network_1_cleartext_disabled": cleartext_false,
        "masvs_platform_1_exported_components": exported_true_components,
        "cleartext_http_literals": http_cleartext_hits[:20],
        "weak_crypto_literals": insecure_crypto_hits[:20],
        "permissive_tls_hits": trust_all_hits[:20],
        "hardcoded_secret_hits": secret_hits[:20],
        "security_status": "PASS" if (allow_backup_false and cleartext_false and findings_count == 0) else "REVIEW_REQUIRED",
    }


def render_markdown_summary(dossier: dict[str, Any]) -> str:
    p1 = dossier["pillar_1_evolution_and_worthiness"]
    p2 = dossier["pillar_2_wiring_and_zero_stub"]
    p3 = dossier["pillar_3_apk_binary_and_16kb"]
    p4 = dossier["pillar_4_emulator_e2e_and_vitals"]
    p5 = dossier["pillar_5_owasp_masvs_security"]

    flows = p4["flows"]
    failed_flows = [f for f in flows if f["status"] == "FAIL"]
    has_crashes = p4["crash_anr_line_count"] > 0
    bad_16kb = p3.get("apk_present") and not p3.get("page_16kb_compliant", True)
    has_secrets = len(p5.get("hardcoded_secret_hits", [])) > 0
    missing_video = p4["emulator_telemetry_present"] and not p4["narrated_video"]["present"]
    cold = p4["cold_start"]
    if not p4["emulator_telemetry_present"]:
        overall = "STATIC_AUDIT_ONLY"
    elif failed_flows or has_crashes or (p4["maestro_exit_code"] not in (None, 0)) or bad_16kb or has_secrets or missing_video:
        overall = "FAIL"
    elif cold.get("verdict") == "PASS (EMULATOR_SW_GPU_CALIBRATED)":
        overall = "PASS (EMULATOR_SW_GPU_CALIBRATED)"
    else:
        overall = "PASS"

    mem = p4["memory"]
    cold_src = cold.get("source")
    cold_str = (
        (
            f"{cold['total_time_ms']} ms [{cold_src}]"
            if cold_src and cold_src != "TotalTime"
            else f"{cold['total_time_ms']} ms"
        )
        if cold["total_time_ms"] is not None
        else "N/A"
    )
    pss_str = f"{mem['total_pss_mb']} MB" if mem["total_pss_mb"] is not None else "N/A"
    rss_str = f"{mem['total_rss_mb']} MB" if mem["total_rss_mb"] is not None else "N/A"
    apk_str = f"{p3.get('apk_size_mb', 'N/A')} MB ({p3.get('dex_count', 0)} DEX)" if p3.get("apk_present") else "Not Built"
    page16 = "PASS (0 unaligned 64-bit .so)" if p3.get("page_16kb_compliant") else f"FAIL ({p3.get('unaligned_16kb_so_count', 0)} unaligned)"

    md: list[str] = [
        f"# Sandy OS Deep X-Ray Forensic Summary — Verdict: **{overall}**",
        "",
        f"- **App ID:** `{APP_ID}` | **Generated (UTC):** `{dossier['generated_utc']}`",
        f"- **Pillar 1 (Codebase):** `{p1['codebase_inventory']['total_tracked_source_files']}` files / `{p1['codebase_inventory']['total_non_blank_loc']}` LOC",
        f"- **Pillar 2 (Wiring & Stubs):** `{p2['composable_count']}` Composables, `{p2['test_tag_count']}` testTags, `{len(p2['wired_ai_model_ids'])}` AI models, TODOs=`{p2['defects']['todo_or_not_implemented_count']}`, Empty onClick=`{p2['defects']['empty_onclick_count']}`",
        f"- **Pillar 3 (APK & 16 KB ELF64):** `{apk_str}` | `{p3.get('total_64bit_so_count', 0)}` 64-bit `.so` | 16 KB Align: **{page16}**",
        f"- **Pillar 4 (Emulator Vitals):** Cold Start `{cold_str}` (real-device `< 5000 ms`, SwiftShader ceiling `<= 15000 ms`: **{cold.get('verdict', 'UNKNOWN')}**) | Memory PSS `{pss_str}` / RSS `{rss_str}` (4 GB ceiling `<= 2048 MB`) | Crashes/ANRs: `{p4['crash_anr_line_count']}`",
        f"- **Pillar 4 (Video & Screenshots):** `qa-narrated-video.mp4` (`{p4['narrated_video']['size_bytes']}` bytes) | Screenshots: `{p4['screenshots_count']}`",
        f"- **Pillar 5 (OWASP MASVS v2.1):** **{p5['security_status']}** (`allowBackup=false`: `{p5['masvs_storage_1_allow_backup_false']}`, `usesCleartextTraffic=false`: `{p5['masvs_network_1_cleartext_disabled']}`, Secrets: `{len(p5['hardcoded_secret_hits'])}`)",
        "",
        "## Maestro E2E Flow Results",
        "",
        "| Flow | Status | Duration (s) | Detail |",
        "| :--- | :--- | ---: | :--- |",
    ]

    if flows:
        for f in flows:
            det = str(f["detail"]).replace("\n", " ").replace("|", "\\|")[:160] or "—"
            md.append(f"| `{f['name']}` | **{f['status']}** | {f['duration_sec']:.2f} | {det} |")
    else:
        md.append("| *(no Maestro JUnit execution data in this run)* | — | 0.00 | Run via GitHub Actions Cloud Emulator |")

    if p4["crash_anr_excerpt"]:
        md.extend([
            "",
            "## Crash / ANR Stack Trace Excerpt (Scrubbed)",
            "",
            "```text",
            *p4["crash_anr_excerpt"][:MAX_CRASH_LINES],
            "```",
        ])

    return "\n".join(md) + "\n"


def generate_dossier(
    repo_root: Path,
    apk_path: Path,
    artifacts_dir: Path,
    maestro_exit_code: Optional[int],
    append_step_summary: bool = True,
) -> dict[str, Any]:
    artifacts_dir.mkdir(parents=True, exist_ok=True)
    raw_dossier = {
        "schema_version": "sandy-deep-xray-v1",
        "generated_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "app_id": APP_ID,
        "pillar_1_evolution_and_worthiness": build_pillar_1(repo_root),
        "pillar_2_wiring_and_zero_stub": build_pillar_2(repo_root),
        "pillar_3_apk_binary_and_16kb": build_pillar_3(repo_root, apk_path),
        "pillar_4_emulator_e2e_and_vitals": build_pillar_4(artifacts_dir, maestro_exit_code),
        "pillar_5_owasp_masvs_security": build_pillar_5(repo_root),
    }

    dossier = scrub_recursive(raw_dossier)
    summary_md = scrub_text(render_markdown_summary(dossier))

    dossier_path = artifacts_dir / "sandy-deep-xray-dossier.json"
    summary_path = artifacts_dir / "sandy-deep-xray-summary.md"
    dossier_path.write_text(json.dumps(dossier, indent=2), encoding="utf-8")
    summary_path.write_text(summary_md, encoding="utf-8")

    if append_step_summary:
        step_summary = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
        if step_summary:
            with open(step_summary, "a", encoding="utf-8") as fh:
                fh.write("\n" + summary_md + "\n")

    print(f"Deep X-Ray generated: {dossier_path} & {summary_path}")
    return dossier


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Sandy OS 5-Pillar Deep X-Ray Forensic Dossier Engine")
    parser.add_argument("--repo-root", type=Path, default=Path("."))
    parser.add_argument("--apk-path", type=Path, default=Path("app/build/outputs/apk/debug/app-debug.apk"))
    parser.add_argument("--artifacts-dir", type=Path, default=Path("qa-artifacts"))
    parser.add_argument("--maestro-exit-code", type=int, default=None)
    parser.add_argument("--no-step-summary", action="store_true")
    args = parser.parse_args(argv)

    generate_dossier(
        repo_root=args.repo_root.resolve(),
        apk_path=(args.repo_root / args.apk_path).resolve() if not args.apk_path.is_absolute() else args.apk_path,
        artifacts_dir=args.artifacts_dir,
        maestro_exit_code=args.maestro_exit_code,
        append_step_summary=not args.no_step_summary,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
