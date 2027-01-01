#!/usr/bin/env python3
"""
Sandy OS — Autonomous Cloud QA Forensic Diagnostics & Android Vitals Collector.

Parses Maestro JUnit & output artifacts, `adb shell am start -W` cold-start timing,
`adb shell dumpsys meminfo`, and scrubbed `adb logcat` crash/ANR traces to produce
`qa-artifacts/ai-fix-summary.md` and `qa-artifacts/filtered-crash-logcat.txt`.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Optional

APP_ID = "com.sandyos.supermixed.app"
COLD_START_CEILING_MS = 5000
MEM_SAFE_MB = 350.0
MEM_WARN_MB = 512.0
MAX_CRASH_LINES = 40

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


def scrub_text(text: str) -> str:
    cleaned = text
    for rx, replacement in SCRUB_RULES:
        cleaned = rx.sub(replacement, cleaned)
    return cleaned


@dataclass
class FlowResult:
    name: str
    status: str
    duration_sec: float
    failure_detail: str = ""


@dataclass
class ColdStartMetrics:
    total_time_ms: Optional[int] = None
    this_time_ms: Optional[int] = None
    wait_time_ms: Optional[int] = None
    status_label: str = "N/A"


@dataclass
class MemoryMetrics:
    total_pss_mb: Optional[float] = None
    total_rss_mb: Optional[float] = None
    status_label: str = "N/A"


def parse_cold_start(path: Path) -> ColdStartMetrics:
    metrics = ColdStartMetrics()
    if not path.is_file():
        return metrics
    raw = path.read_text(encoding="utf-8", errors="replace")
    m_total = re.search(r"TotalTime:\s*(\d+)", raw)
    m_this = re.search(r"ThisTime:\s*(\d+)", raw)
    m_wait = re.search(r"WaitTime:\s*(\d+)", raw)
    if m_total:
        metrics.total_time_ms = int(m_total.group(1))
        metrics.status_label = (
            f"PASS (< {COLD_START_CEILING_MS} ms)"
            if metrics.total_time_ms < COLD_START_CEILING_MS
            else f"SLOW (>={COLD_START_CEILING_MS} ms)"
        )
    elif m_this:
        metrics.total_time_ms = int(m_this.group(1))
        metrics.status_label = (
            f"PASS (< {COLD_START_CEILING_MS} ms)"
            if metrics.total_time_ms < COLD_START_CEILING_MS
            else f"SLOW (>={COLD_START_CEILING_MS} ms)"
        )
    if m_this:
        metrics.this_time_ms = int(m_this.group(1))
    if m_wait:
        metrics.wait_time_ms = int(m_wait.group(1))
    return metrics


def parse_meminfo(path: Path) -> MemoryMetrics:
    metrics = MemoryMetrics()
    if not path.is_file():
        return metrics
    raw = path.read_text(encoding="utf-8", errors="replace")
    # Android dumpsys meminfo format: "TOTAL PSS:   128456            TOTAL RSS:   241920"
    m_pss = re.search(r"TOTAL PSS:\s*(\d+)", raw)
    m_rss = re.search(r"TOTAL RSS:\s*(\d+)", raw)
    if not m_pss:
        m_total = re.search(r"^\s*TOTAL\s+(\d+)\s+", raw, re.M)
        if m_total:
            m_pss = m_total
    if m_pss:
        metrics.total_pss_mb = round(int(m_pss.group(1)) / 1024.0, 1)
    if m_rss:
        metrics.total_rss_mb = round(int(m_rss.group(1)) / 1024.0, 1)

    if metrics.total_pss_mb is not None:
        if metrics.total_pss_mb < MEM_SAFE_MB:
            metrics.status_label = f"SAFE (< {int(MEM_SAFE_MB)} MB PSS)"
        elif metrics.total_pss_mb < MEM_WARN_MB:
            metrics.status_label = f"WARN ({int(MEM_SAFE_MB)}-{int(MEM_WARN_MB)} MB PSS)"
        else:
            metrics.status_label = f"HIGH (>= {int(MEM_WARN_MB)} MB PSS)"
    return metrics


def parse_junit(path: Path) -> list[FlowResult]:
    results: list[FlowResult] = []
    if not path.is_file():
        return results
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError as exc:
        return [FlowResult(name="junit_parse", status="FAIL", duration_sec=0.0, failure_detail=str(exc))]

    testcases = root.findall(".//testcase")
    for tc in testcases:
        name = tc.attrib.get("name") or tc.attrib.get("classname") or "unnamed_flow"
        try:
            dur = float(tc.attrib.get("time", "0") or 0.0)
        except ValueError:
            dur = 0.0
        failure = tc.find("failure")
        error = tc.find("error")
        skipped = tc.find("skipped")
        if failure is not None:
            detail = (failure.attrib.get("message") or failure.text or "Assertion/step failure").strip()
            results.append(FlowResult(name=name, status="FAIL", duration_sec=dur, failure_detail=scrub_text(detail)))
        elif error is not None:
            detail = (error.attrib.get("message") or error.text or "Execution error").strip()
            results.append(FlowResult(name=name, status="FAIL", duration_sec=dur, failure_detail=scrub_text(detail)))
        elif skipped is not None:
            results.append(FlowResult(name=name, status="SKIP", duration_sec=dur, failure_detail="Skipped"))
        else:
            results.append(FlowResult(name=name, status="PASS", duration_sec=dur))
    return results


def index_maestro_output(maestro_dir: Path) -> dict[str, object]:
    info: dict[str, object] = {
        "manifests": 0,
        "commands": 0,
        "screenshots": 0,
        "hierarchies": 0,
        "log_files": [],
        "hierarchy_cue": "",
        "maestro_crash_lines": [],
    }
    if not maestro_dir.exists():
        return info

    crash_lines: list[str] = []
    log_files: list[str] = []
    hierarchy_cue = ""

    for fp in sorted(maestro_dir.rglob("*")):
        if not fp.is_file():
            continue
        rel = fp.relative_to(maestro_dir).as_posix()
        name_lower = fp.name.lower()
        if name_lower == "manifest.json":
            info["manifests"] = int(info["manifests"]) + 1
        elif name_lower == "commands.json":
            info["commands"] = int(info["commands"]) + 1
            try:
                cmd_data = json.loads(fp.read_text(encoding="utf-8", errors="replace"))
                if isinstance(cmd_data, list):
                    for entry in cmd_data:
                        meta = entry.get("metadata") if isinstance(entry, dict) else None
                        if isinstance(meta, dict) and str(meta.get("status", "")).upper() == "FAILED":
                            cmd_obj = entry.get("command")
                            err_obj = meta.get("error") or {}
                            hierarchy_cue = scrub_text(
                                f"Failed Maestro command: {json.dumps(cmd_obj)[:180]} | error: {str(err_obj)[:180]}"
                            )
            except Exception:
                pass
        elif fp.suffix.lower() == ".png":
            info["screenshots"] = int(info["screenshots"]) + 1
        elif "screen-hierarchy" in rel or "hierarchy" in name_lower:
            info["hierarchies"] = int(info["hierarchies"]) + 1
            if not hierarchy_cue:
                hierarchy_cue = f"Screen hierarchy snapshot available: {rel}"
        elif name_lower in ("device-logcat.txt", "crash-report.txt", "anr-report.txt"):
            log_files.append(rel)
            txt = scrub_text(fp.read_text(encoding="utf-8", errors="replace"))
            fp.write_text(txt, encoding="utf-8")
            if name_lower in ("crash-report.txt", "anr-report.txt"):
                crash_lines.extend([ln for ln in txt.splitlines() if ln.strip()][:MAX_CRASH_LINES])

    info["log_files"] = log_files
    info["hierarchy_cue"] = hierarchy_cue
    info["maestro_crash_lines"] = crash_lines[:MAX_CRASH_LINES]
    return info


def extract_logcat_crashes(raw_logcat_path: Path, filtered_out_path: Path, scrub_in_place: bool = True) -> list[str]:
    if not raw_logcat_path.is_file():
        return []
    raw_txt = raw_logcat_path.read_text(encoding="utf-8", errors="replace")
    scrubbed_full = scrub_text(raw_txt)
    if scrub_in_place:
        raw_logcat_path.write_text(scrubbed_full, encoding="utf-8")

    lines = scrubbed_full.splitlines()
    selected: list[str] = []
    seen: set[int] = set()
    for idx, line in enumerate(lines):
        is_crash = any(kw in line for kw in CRASH_KEYWORDS)
        is_app_error = APP_ID in line and re.search(r"\b[EF]/|\bERROR\b|\bException\b", line) is not None
        if is_crash or is_app_error:
            start = max(0, idx - 1)
            end = min(len(lines), idx + 15)
            for j in range(start, end):
                if j not in seen:
                    seen.add(j)
                    selected.append(lines[j])

    if selected:
        filtered_out_path.parent.mkdir(parents=True, exist_ok=True)
        filtered_out_path.write_text("\n".join(selected) + "\n", encoding="utf-8")
    else:
        filtered_out_path.parent.mkdir(parents=True, exist_ok=True)
        filtered_out_path.write_text("No FATAL EXCEPTION, AndroidRuntime, ANR, or OutOfMemoryError entries detected.\n", encoding="utf-8")

    return selected[:MAX_CRASH_LINES]


def build_summary_markdown(
    flows: list[FlowResult],
    cold_start: ColdStartMetrics,
    mem: MemoryMetrics,
    maestro_info: dict[str, object],
    crash_excerpt: list[str],
    screenshot_count: int,
    maestro_exit_code: Optional[int],
) -> tuple[str, str]:
    failed_flows = [f for f in flows if f.status == "FAIL"]
    has_crash = len(crash_excerpt) > 0
    if failed_flows or has_crash or (maestro_exit_code is not None and maestro_exit_code != 0):
        verdict = "FAIL"
    elif flows or maestro_exit_code == 0:
        verdict = "PASS"
    else:
        verdict = "FAIL"

    lines: list[str] = [
        f"# Sandy OS Autonomous Cloud QA Forensic Report — Verdict: **{verdict}**",
        "",
        f"- **Application ID:** `{APP_ID}`",
        f"- **Maestro Exit Code:** `{maestro_exit_code if maestro_exit_code is not None else 'N/A'}`",
        f"- **Screenshots Captured:** `{screenshot_count}`",
        f"- **Maestro Output Indexed:** manifests=`{maestro_info['manifests']}`, commands=`{maestro_info['commands']}`, hierarchies=`{maestro_info['hierarchies']}`",
        "",
        "## 1. Maestro UI & Lifecycle Flow Results",
        "",
        "| Flow | Status | Duration (s) | Failure / Failing Step |",
        "| :--- | :--- | ---: | :--- |",
    ]

    if flows:
        for f in flows:
            detail = f.failure_detail.replace("\n", " ").replace("|", "\\|")[:200] if f.failure_detail else "—"
            lines.append(f"| `{f.name}` | **{f.status}** | {f.duration_sec:.2f} | {detail} |")
    else:
        lines.append("| *(no JUnit flow records found)* | **FAIL** | 0.00 | Missing or empty `maestro-junit.xml` |")

    cold_val = f"{cold_start.total_time_ms} ms" if cold_start.total_time_ms is not None else "N/A"
    pss_val = f"{mem.total_pss_mb:.1f} MB" if mem.total_pss_mb is not None else "N/A"
    rss_val = f"{mem.total_rss_mb:.1f} MB" if mem.total_rss_mb is not None else "N/A"

    lines.extend([
        "",
        "## 2. Android Vitals & 4 GB Device Safety Audit",
        "",
        "| Vital Metric | Observed | Threshold | Status |",
        "| :--- | :--- | :--- | :--- |",
        f"| **Cold Startup TTID (`TotalTime`)** | `{cold_val}` | `< {COLD_START_CEILING_MS} ms` | {cold_start.status_label} |",
        f"| **Memory (`TOTAL PSS` / `TOTAL RSS`)** | `{pss_val}` / `{rss_val}` | `< {int(MEM_SAFE_MB)} MB PSS` | {mem.status_label} |",
        f"| **Crash / ANR / OOM Lines** | `{len(crash_excerpt)}` | `0` | {'PASS' if not has_crash else 'FAIL'} |",
        "",
    ])

    if crash_excerpt:
        lines.extend([
            "## 3. Crash / ANR Stack Trace Excerpt (Top 40 Redacted Lines)",
            "",
            "```text",
            *crash_excerpt[:MAX_CRASH_LINES],
            "```",
            "",
        ])
    else:
        lines.extend([
            "## 3. Crash / ANR Check",
            "",
            "No `FATAL EXCEPTION`, `AndroidRuntime`, `ANR in`, or `OutOfMemoryError` events detected in logcat or Maestro crash logs.",
            "",
        ])

    # Copy-ready compact AI Forensic Fix Brief
    failing_names = ", ".join(f.name for f in failed_flows) if failed_flows else "None"
    first_error = failed_flows[0].failure_detail if failed_flows else (crash_excerpt[0] if crash_excerpt else "None — all checks passed")
    hierarchy_cue = str(maestro_info.get("hierarchy_cue") or "Inspect qa-artifacts/maestro-output/ & screenshots/")

    lines.extend([
        "## 4. Paste This Into Gemini / AI Studio To Fix",
        "",
        "```text",
        f"SANDY OS QA FORENSIC BRIEF ({verdict})",
        f"App: {APP_ID}",
        f"Failing Flows: {failing_names}",
        f"Primary Error: {first_error[:300]}",
        f"Cold Start: {cold_val} ({cold_start.status_label}) | Memory PSS: {pss_val} ({mem.status_label})",
        f"UI / Hierarchy Cue: {hierarchy_cue}",
    ])
    if crash_excerpt:
        lines.append("Crash Excerpt:")
        lines.extend(crash_excerpt[:12])
    else:
        lines.append("Crash Excerpt: None")
    lines.extend([
        "Action Requested: Inspect only the affected screen/component named above, preserve existing build-apk.yml & testTags, fix the root cause, and re-run Auto QA.",
        "```",
        "",
    ])

    return "\n".join(lines), verdict


def collect(
    artifacts_dir: Path,
    summary_out: Path,
    cold_start_file: Path,
    meminfo_file: Path,
    logcat_file: Path,
    junit_file: Path,
    maestro_output_dir: Path,
    maestro_exit_code: Optional[int],
    append_step_summary: bool = True,
) -> str:
    artifacts_dir.mkdir(parents=True, exist_ok=True)
    cold_start = parse_cold_start(cold_start_file)
    mem = parse_meminfo(meminfo_file)
    flows = parse_junit(junit_file)
    maestro_info = index_maestro_output(maestro_output_dir)

    filtered_crash_path = artifacts_dir / "filtered-crash-logcat.txt"
    crash_excerpt = extract_logcat_crashes(logcat_file, filtered_crash_path, scrub_in_place=True)
    for mline in maestro_info.get("maestro_crash_lines", []):  # type: ignore[union-attr]
        if mline not in crash_excerpt and len(crash_excerpt) < MAX_CRASH_LINES:
            crash_excerpt.append(str(mline))

    png_files: set[Path] = set()
    screenshots_dir = artifacts_dir / "screenshots"
    if screenshots_dir.exists():
        png_files.update(screenshots_dir.rglob("*.png"))
    if maestro_output_dir.exists():
        png_files.update(maestro_output_dir.rglob("*.png"))

    md, verdict = build_summary_markdown(
        flows=flows,
        cold_start=cold_start,
        mem=mem,
        maestro_info=maestro_info,
        crash_excerpt=crash_excerpt,
        screenshot_count=len(png_files),
        maestro_exit_code=maestro_exit_code,
    )

    summary_out.parent.mkdir(parents=True, exist_ok=True)
    summary_out.write_text(md, encoding="utf-8")

    if append_step_summary:
        step_summary = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
        if step_summary:
            with open(step_summary, "a", encoding="utf-8") as fh:
                fh.write("\n" + md + "\n")

    print(f"QA Forensic Collector complete: verdict={verdict}, summary={summary_out}")
    return verdict


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Collect Android Emulator + Maestro QA forensic telemetry")
    parser.add_argument("--artifacts-dir", type=Path, default=Path("qa-artifacts"))
    parser.add_argument("--summary-out", type=Path, default=Path("qa-artifacts/ai-fix-summary.md"))
    parser.add_argument("--cold-start-file", type=Path, default=Path("qa-artifacts/cold-start.txt"))
    parser.add_argument("--meminfo-file", type=Path, default=Path("qa-artifacts/meminfo.txt"))
    parser.add_argument("--logcat-file", type=Path, default=Path("qa-artifacts/raw-logcat.txt"))
    parser.add_argument("--junit-file", type=Path, default=Path("qa-artifacts/maestro-junit.xml"))
    parser.add_argument("--maestro-output-dir", type=Path, default=Path("qa-artifacts/maestro-output"))
    parser.add_argument("--maestro-exit-code", type=int, default=None)
    parser.add_argument("--no-step-summary", action="store_true")
    args = parser.parse_args(argv)

    collect(
        artifacts_dir=args.artifacts_dir,
        summary_out=args.summary_out,
        cold_start_file=args.cold_start_file,
        meminfo_file=args.meminfo_file,
        logcat_file=args.logcat_file,
        junit_file=args.junit_file,
        maestro_output_dir=args.maestro_output_dir,
        maestro_exit_code=args.maestro_exit_code,
        append_step_summary=not args.no_step_summary,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
