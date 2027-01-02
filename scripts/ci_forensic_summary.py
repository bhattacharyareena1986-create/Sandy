#!/usr/bin/env python3
"""
Sandy OS — Zero-Dependency CI/CD & Cloud Emulator Forensic Summary Engine.

Pure Python 3 stdlib (zero pip install required).
Supports:
  --mode build : Gradle / Kotlin / Java compilation & JUnit test diagnostics
  --mode qa    : Maestro E2E, UIAutomator hierarchy blocker & Deep X-Ray diagnostics

Always writes bounded UTF-8 Markdown (< 240 KB) safely into $GITHUB_STEP_SUMMARY
and embeds a ready-to-copy Gemini / Google AI Studio fix prompt on failures.
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, Optional

MAX_SUMMARY_BYTES = 240_000
MAX_STACKTRACE_LINES = 15
MAX_PROMPT_EXCERPT_LINES = 40

EXPECTED_MAESTRO_FLOWS_BY_SUITE: dict[str, list[str]] = {
    "smoke": ["01_cold_start_and_crash_guard"],
    "recorded": ["04_full_journey_recorded"],
    "full": [
        "01_cold_start_and_crash_guard",
        "02_image_studio_e2e",
        "03_video_studio_e2e",
        "04_full_journey_recorded",
    ],
}

SCRUB_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"AIza[0-9A-Za-z_-]{20,}"), "[REDACTED_GOOGLE_API_KEY]"),
    (re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_OPENAI_KEY]"),
    (re.compile(r"\bgsk_[A-Za-z0-9_-]{16,}\b"), "[REDACTED_GROQ_KEY]"),
    (re.compile(r"\bgh[pousr]_[A-Za-z0-9_-]{16,}\b"), "[REDACTED_GITHUB_TOKEN]"),
    (re.compile(r"\bnvapi-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_NVIDIA_KEY]"),
    (re.compile(r"\bcsk-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_CEREBRAS_KEY]"),
    (re.compile(r"(?i)(Authorization\s*:\s*Bearer\s+)[^\s\"']+"), r"\1[REDACTED_TOKEN]"),
    (re.compile(r"(?i)(Bearer\s+)[A-Za-z0-9._-]{16,}"), r"\1[REDACTED_TOKEN]"),
    (re.compile(r"(?i)(DEBUG_KEYSTORE_BASE64\s*[:=]\s*)\S+"), r"\1[REDACTED_SECRET]"),
    (re.compile(r"(?i)(GOOGLE_SERVICES_JSON(?:_BASE64)?\s*[:=]\s*)\S+"), r"\1[REDACTED_SECRET]"),
    (re.compile(r"-----BEGIN [A-Z ]+PRIVATE KEY-----[\s\S]*?-----END [A-Z ]+PRIVATE KEY-----"), "[REDACTED_PRIVATE_KEY]"),
]

OS_ANR_INDICATORS = (
    "System UI isn't responding",
    "Process system isn't responding",
    "isn't responding",
    "Application Not Responding",
    "android:id/aerr_wait",
    "android:id/aerr_close",
    "android:id/alertTitle",
)


def scrub(text: str) -> str:
    out = text
    for rx, repl in SCRUB_PATTERNS:
        out = rx.sub(repl, out)
    return out


def safe_md_cell(text: str, max_len: int = 180) -> str:
    cleaned = scrub(text).replace("\r\n", " ").replace("\n", " ").replace("|", "\\|").strip()
    if len(cleaned) > max_len:
        cleaned = cleaned[: max_len - 3] + "..."
    return cleaned or "—"


def enforce_byte_limit(markdown: str, max_bytes: int = MAX_SUMMARY_BYTES) -> str:
    encoded = markdown.encode("utf-8", errors="replace")
    if len(encoded) <= max_bytes:
        return markdown

    notice = (
        "\n\n---\n"
        f"> ⚠️ **Summary truncated safely at `{max_bytes}` UTF-8 bytes** to stay well under "
        "GitHub Actions' 1 MiB `$GITHUB_STEP_SUMMARY` limit.\n"
    )
    notice_bytes = len(notice.encode("utf-8"))
    keep_bytes = max(4096, max_bytes - notice_bytes)
    trimmed = encoded[:keep_bytes].decode("utf-8", errors="ignore")

    # Close any open triple-backtick code block cleanly before appending the notice.
    if trimmed.count("```") % 2 == 1:
        trimmed += "\n```"
    return trimmed + notice


@dataclasses.dataclass
class GitHubContext:
    repository: str
    branch: str
    commit_sha: str
    short_sha: str
    run_id: str
    run_number: str
    run_attempt: str
    server_url: str
    workflow_name: str

    @property
    def run_url(self) -> str:
        if self.run_id and self.repository and "/" in self.repository:
            return f"{self.server_url}/{self.repository}/actions/runs/{self.run_id}"
        return "(local execution — no GitHub Run URL)"

    @classmethod
    def from_env(cls) -> "GitHubContext":
        repo = os.environ.get("GITHUB_REPOSITORY", "bhattacharyatanmoy1986-create/Sandy").strip() or "unknown/repo"
        ref_name = os.environ.get("GITHUB_REF_NAME", "").strip()
        if not ref_name:
            raw_ref = os.environ.get("GITHUB_REF", "main").strip()
            ref_name = raw_ref.removeprefix("refs/heads/") or "main"
        sha = os.environ.get("GITHUB_SHA", "local").strip() or "local"
        return cls(
            repository=repo,
            branch=ref_name,
            commit_sha=sha,
            short_sha=sha[:7] if sha != "local" else "local",
            run_id=os.environ.get("GITHUB_RUN_ID", "").strip(),
            run_number=os.environ.get("GITHUB_RUN_NUMBER", "0").strip() or "0",
            run_attempt=os.environ.get("GITHUB_RUN_ATTEMPT", "1").strip() or "1",
            server_url=os.environ.get("GITHUB_SERVER_URL", "https://github.com").rstrip("/"),
            workflow_name=os.environ.get("GITHUB_WORKFLOW", "Sandy OS CI").strip() or "Sandy OS CI",
        )


@dataclasses.dataclass
class JUnitFailure:
    classname: str
    name: str
    failure_type: str
    message: str
    stack_lines: list[str]


@dataclasses.dataclass
class JUnitSummary:
    suites: int = 0
    total: int = 0
    failures: int = 0
    errors: int = 0
    skipped: int = 0
    failed_cases: list[JUnitFailure] = dataclasses.field(default_factory=list)
    parse_errors: list[str] = dataclasses.field(default_factory=list)

    @property
    def passed(self) -> int:
        return max(0, self.total - self.failures - self.errors - self.skipped)


def parse_junit_dir(junit_dir: Path) -> JUnitSummary:
    summary = JUnitSummary()
    if not junit_dir.exists():
        return summary

    xml_files = sorted(junit_dir.glob("TEST-*.xml"))
    if not xml_files:
        xml_files = sorted(junit_dir.glob("*.xml"))

    for xml_path in xml_files:
        summary.suites += 1
        try:
            root = ET.parse(xml_path).getroot()
        except ET.ParseError as exc:
            summary.parse_errors.append(f"{xml_path.name}: XML parse error ({exc})")
            continue

        suites_nodes = [root] if root.tag == "testsuite" else root.findall(".//testsuite")
        if suites_nodes:
            for ts in suites_nodes:
                summary.total += int(ts.attrib.get("tests", 0) or 0)
                summary.failures += int(ts.attrib.get("failures", 0) or 0)
                summary.errors += int(ts.attrib.get("errors", 0) or 0)
                summary.skipped += int(ts.attrib.get("skipped", 0) or 0)

        for tc in root.findall(".//testcase"):
            if not suites_nodes:
                summary.total += 1
            fail_node = tc.find("failure")
            err_node = tc.find("error")
            skip_node = tc.find("skipped")
            if not suites_nodes:
                if fail_node is not None:
                    summary.failures += 1
                elif err_node is not None:
                    summary.errors += 1
                elif skip_node is not None:
                    summary.skipped += 1

            bad_node = fail_node if fail_node is not None else err_node
            if bad_node is not None:
                raw_trace = scrub((bad_node.text or "").strip())
                trace_lines = [ln.rstrip() for ln in raw_trace.splitlines() if ln.strip()][:MAX_STACKTRACE_LINES]
                msg = scrub((bad_node.attrib.get("message") or "").strip())
                if not msg and trace_lines:
                    msg = trace_lines[0]
                summary.failed_cases.append(
                    JUnitFailure(
                        classname=tc.attrib.get("classname") or xml_path.stem,
                        name=tc.attrib.get("name") or "(unknown)",
                        failure_type=bad_node.attrib.get("type") or ("Error" if err_node is not None else "AssertionFailure"),
                        message=msg or "Test failed without message",
                        stack_lines=trace_lines,
                    )
                )

    return summary


@dataclasses.dataclass
class GradleLogAnalysis:
    kotlin_errors: list[str] = dataclasses.field(default_factory=list)
    java_errors: list[str] = dataclasses.field(default_factory=list)
    failed_tasks: list[str] = dataclasses.field(default_factory=list)
    what_went_wrong: list[str] = dataclasses.field(default_factory=list)
    guard_errors: list[str] = dataclasses.field(default_factory=list)
    excerpt_lines: list[str] = dataclasses.field(default_factory=list)


def analyze_gradle_log(gradle_log: Path) -> GradleLogAnalysis:
    result = GradleLogAnalysis()
    if not gradle_log.is_file():
        return result

    raw_text = scrub(gradle_log.read_text(encoding="utf-8", errors="replace"))
    lines = raw_text.splitlines()

    rx_kt = re.compile(r"^e:\s+file://.*|^\s*e:\s+.*\.kt:\d+:\d+.*")
    rx_java = re.compile(r".*\.java:\d+:\s*error:.*")
    rx_task = re.compile(r"(Execution failed for task\s+'[^']+'\.?)")
    rx_guard = re.compile(r"\[ERR\]\s+FAIL:.*|Sandy OS Forensic Guard:.*failed")

    i = 0
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if rx_kt.match(stripped):
            result.kotlin_errors.append(stripped)
            # Capture next line if compiler message continues
            if i + 1 < len(lines) and lines[i + 1].strip() and not lines[i + 1].strip().startswith(("e:", ">", "*", "Execution failed")):
                result.kotlin_errors.append("  " + lines[i + 1].strip())
        elif rx_java.match(stripped):
            result.java_errors.append(stripped)
        if rx_guard.search(stripped):
            result.guard_errors.append(stripped)

        m_task = rx_task.search(stripped)
        if m_task:
            result.failed_tasks.append(m_task.group(1))

        if stripped.startswith("* What went wrong:") or stripped.startswith("FAILURE:"):
            block: list[str] = [line.rstrip()]
            j = i + 1
            while j < len(lines) and j < i + 25:
                nxt = lines[j].rstrip()
                if nxt.strip().startswith("* Try:"):
                    break
                block.append(nxt)
                j += 1
            result.what_went_wrong.extend(block)
            i = j
            continue
        i += 1

    # Build clean excerpt prioritizing compiler/what-went-wrong blocks, falling back to tail 60 lines
    curated: list[str] = []
    if result.kotlin_errors:
        curated.extend(result.kotlin_errors[:25])
    if result.java_errors:
        curated.extend(result.java_errors[:25])
    if result.what_went_wrong:
        if curated:
            curated.append("")
        curated.extend(result.what_went_wrong[:40])
    if result.guard_errors:
        curated.extend(result.guard_errors[:20])

    if not curated:
        non_empty = [ln.rstrip() for ln in lines if ln.strip()]
        curated = non_empty[-60:]

    result.excerpt_lines = curated[:80]
    return result


def classify_build_failure(status: str, junit: JUnitSummary, glog: GradleLogAnalysis) -> tuple[str, str, list[str]]:
    joined = "\n".join(
        glog.failed_tasks + glog.what_went_wrong + glog.kotlin_errors + glog.java_errors + glog.guard_errors + glog.excerpt_lines
    )

    if status.lower() == "cancelled":
        return (
            "Job Cancelled",
            "Workflow run was cancelled manually or superseded by a newer push (`concurrency.cancel-in-progress: true`).",
            [
                "Open the latest active run on the same branch instead of debugging a superseded run.",
                "If timed out near the 20m/30m limit, check Gradle dependency download latency in the runner log.",
            ],
        )

    if glog.guard_errors or "sandy_forensic_guard.py" in joined:
        return (
            "Forensic Guard Error",
            "`scripts/sandy_forensic_guard.py` flagged a repository invariant violation before compilation.",
            [
                "Inspect the `[ERR] FAIL:` lines in the log excerpt above.",
                "Restore the violated invariant without weakening `scripts/sandy_forensic_guard.py`.",
            ],
        )

    if glog.kotlin_errors or glog.java_errors or any("compile" in t.lower() or "ksp" in t.lower() for t in glog.failed_tasks):
        return (
            "Kotlin/Java Compilation Error",
            "Kotlin, Java, or KSP compilation failed before unit tests or APK packaging could finish.",
            [
                "Open the exact `file:line:column` cited under Compiler & Gradle Errors.",
                "Fix type mismatches, missing imports, or unresolved KSP symbols in the cited file.",
                "Re-run `./gradlew :app:testDebugUnitTest :app:assembleDebug` locally before pushing.",
            ],
        )

    if junit.failed_cases or junit.failures > 0 or junit.errors > 0 or any("testDebugUnitTest" in t for t in glog.failed_tasks):
        return (
            "Unit Test Failure",
            f"JVM unit suite `:app:testDebugUnitTest` failed ({junit.failures} failures, {junit.errors} errors across {junit.suites} suites).",
            [
                "Inspect each failing `<testcase>` in the JUnit table and top stacktrace above.",
                "Verify unit tests do not rely on live network, local secrets, `google-services.json`, or host timezone/locale.",
                "Run `./gradlew :app:testDebugUnitTest --info` to confirm 0 failed and 0 errored tests.",
            ],
        )

    if any(k in joined for k in ("processDebugManifest", "mergeDebugResources", "AAPT", "Manifest merger failed")):
        return (
            "Resource/Manifest Merge Error",
            "Android resource compilation (`AAPT2`) or `AndroidManifest.xml` merging failed.",
            [
                "Check duplicate resources, invalid XML attributes, or conflicting `<uses-permission>`/`<application>` attributes.",
                "Re-run `./gradlew :app:processDebugResources :app:processDebugManifest`.",
            ],
        )

    if any(k in joined for k in ("Could not resolve", "ModuleVersionResolveException", "Connection timed out", "Read timed out", "Received status code")):
        return (
            "Gradle Dependency/Network Error",
            "Gradle failed to resolve or download a dependency from Maven Central / Google Maven.",
            [
                "Check whether the library coordinate/version in `gradle/libs.versions.toml` exists on Google/Maven Central.",
                "Re-run the GitHub Actions job if Maven returned a transient 5xx/timeout.",
            ],
        )

    return (
        "Build Failure (Other Stage)",
        "A build or packaging step failed prior to APK release.",
        [
            "Inspect the Gradle/CI log excerpt above for the earliest error line.",
            "Reproduce locally with `./gradlew :app:testDebugUnitTest :app:assembleDebug --stacktrace`.",
        ],
    )


def render_build_summary(
    ctx: GitHubContext,
    status: str,
    junit: JUnitSummary,
    glog: GradleLogAnalysis,
    apk_path: Optional[Path],
) -> str:
    norm_status = status.strip().lower()
    has_test_failures = junit.failures > 0 or junit.errors > 0 or bool(junit.failed_cases)
    is_pass = norm_status == "success" and not has_test_failures

    apk_size_str = "N/A"
    if apk_path and apk_path.is_file() and apk_path.stat().st_size > 0:
        apk_size_str = f"{apk_path.stat().st_size / (1024.0 * 1024.0):.2f} MB"

    if is_pass:
        test_summary = (
            f"{junit.passed} passed, {junit.failures} failed, {junit.errors} errors, {junit.skipped} skipped ({junit.suites} suites)"
            if junit.suites > 0
            else "No JUnit XML files found"
        )
        return "\n".join([
            "## ✅ Sandy OS Build & JVM Unit Test Summary — PASSED",
            "",
            "| Field | Value |",
            "| :--- | :--- |",
            f"| **Repository / Branch** | `{ctx.repository}` (`{ctx.branch}`) |",
            f"| **Commit / Run** | `{ctx.short_sha}` (`#{ctx.run_number}`, attempt `{ctx.run_attempt}`) |",
            f"| **Run URL** | {ctx.run_url} |",
            f"| **JVM Unit Tests** | `{test_summary}` |",
            f"| **Debug APK Size** | `{apk_size_str}` |",
            "",
        ])

    stage, root_explanation, fix_checklist = classify_build_failure(status, junit, glog)
    lines: list[str] = [
        f"## ❌ Sandy OS CI Build Failure Report — `{stage}`",
        "",
        "### 1. Failure Header & Metadata",
        "",
        "| Field | Detail |",
        "| :--- | :--- |",
        f"| **Workflow / Job Status** | `{ctx.workflow_name}` / `{status}` |",
        f"| **Failing Stage** | **{stage}** |",
        f"| **Repository & Branch** | `{ctx.repository}` (`{ctx.branch}`) |",
        f"| **Commit SHA** | `{ctx.commit_sha}` (`{ctx.short_sha}`) |",
        f"| **Run URL** | {ctx.run_url} |",
        "",
        "### 2. Java / Kotlin JUnit Test Breakdown",
        "",
        f"- **Suites:** `{junit.suites}` | **Total:** `{junit.total}` | **Passed:** `{junit.passed}` | **Failed:** `{junit.failures}` | **Errors:** `{junit.errors}` | **Skipped:** `{junit.skipped}`",
        "",
    ]

    if junit.failed_cases:
        lines.extend([
            "| Test Class | Test Method | Type | Message |",
            "| :--- | :--- | :--- | :--- |",
        ])
        for fc in junit.failed_cases[:20]:
            lines.append(
                f"| `{safe_md_cell(fc.classname, 90)}` | `{safe_md_cell(fc.name, 90)}` | `{safe_md_cell(fc.failure_type, 45)}` | {safe_md_cell(fc.message, 160)} |"
            )
        lines.append("")
        for idx, fc in enumerate(junit.failed_cases[:10], start=1):
            lines.append(f"#### Failing Test #{idx}: `{fc.classname}.{fc.name}`")
            lines.append("```text")
            if fc.stack_lines:
                lines.extend(fc.stack_lines[:MAX_STACKTRACE_LINES])
            else:
                lines.append(fc.message)
            lines.append("```")
            lines.append("")
    elif junit.parse_errors:
        lines.append(f"- JUnit XML parse errors: {', '.join(junit.parse_errors)}")
        lines.append("")
    else:
        lines.append("- No failed `<testcase>` entries recorded in JUnit XML (failure likely occurred before or outside test execution).")
        lines.append("")

    lines.extend([
        "### 3. Gradle / Compiler / Exception Log Excerpt",
        "",
        "```text",
    ])
    if glog.excerpt_lines:
        lines.extend(glog.excerpt_lines)
    else:
        lines.append("(No Gradle log file captured or log was empty.)")
    lines.extend([
        "```",
        "",
        "### 4. Auto-Classified Root Cause & Concrete Fix Checklist",
        "",
        f"- **Root Cause (`{stage}`):** {root_explanation}",
        *[f"- [ ] {step}" for step in fix_checklist],
        "",
    ])

    # Section 5: Ready-to-Copy Gemini / AI Studio Prompt
    prompt_lines: list[str] = [
        f"Fix ONLY the CI/build/test failure in repository `{ctx.repository}` (branch `{ctx.branch}`, commit `{ctx.commit_sha}`).",
        f"Run URL: {ctx.run_url}",
        f"Failing Stage: {stage}",
        "",
        "STRICT SCOPE LOCK:",
        "- Fix ONLY this CI/test/build failure; do NOT alter unrelated app features, UI layouts, or production business logic unless required to resolve the exact compiler error.",
        "- Do NOT disable tests (`-x test`) and do NOT weaken `scripts/sandy_forensic_guard.py`.",
        "",
    ]
    if junit.failed_cases:
        prompt_lines.append("Failing JUnit Test(s):")
        for fc in junit.failed_cases[:8]:
            prompt_lines.append(f"- {fc.classname}#{fc.name} ({fc.failure_type}): {fc.message[:220]}")
            for st in fc.stack_lines[:8]:
                prompt_lines.append(f"    {st}")
        prompt_lines.append("")
    if glog.kotlin_errors or glog.java_errors:
        prompt_lines.append("Exact Compiler Errors:")
        for cerr in (glog.kotlin_errors + glog.java_errors)[:20]:
            prompt_lines.append(f"  {cerr}")
        prompt_lines.append("")
    if glog.excerpt_lines:
        prompt_lines.append("Trimmed Gradle Log Excerpt:")
        for ln in glog.excerpt_lines[:MAX_PROMPT_EXCERPT_LINES]:
            prompt_lines.append(f"  {ln}")
        prompt_lines.append("")
    prompt_lines.append("Verify your fix with `./gradlew :app:testDebugUnitTest :app:assembleDebug` (0 failed, 0 errored) and `python3 scripts/sandy_forensic_guard.py`.")

    lines.extend([
        "### 5. Ready-to-Copy Gemini / Google AI Studio Fix Prompt",
        "",
        "```text",
        *[scrub(pl) for pl in prompt_lines],
        "```",
        "",
    ])
    return "\n".join(lines)


@dataclasses.dataclass
class MaestroFlowReport:
    flow_id: str
    status: str  # PASS, FAIL, NOT_EXECUTED
    duration_sec: float
    detail: str
    log_excerpt: list[str]


def _extract_hierarchy_findings(maestro_out_dir: Path) -> tuple[list[str], list[str], list[str]]:
    """
    Walk screen-hierarchy/*.json recursively.
    Returns (os_modal_hits, visible_node_samples, scanned_files).
    """
    os_modal_hits: list[str] = []
    visible_nodes: list[str] = []
    scanned: list[str] = []
    if not maestro_out_dir.exists():
        return os_modal_hits, visible_nodes, scanned

    json_files = sorted(
        fp for fp in maestro_out_dir.rglob("*.json")
        if fp.is_file() and ("screen-hierarchy" in fp.as_posix().lower() or "hierarchy" in fp.name.lower())
    )

    def walk_node(obj: Any, file_label: str) -> None:
        if isinstance(obj, dict):
            attrs = obj.get("attributes") if isinstance(obj.get("attributes"), dict) else obj
            rid = str(attrs.get("resource-id") or attrs.get("resourceId") or attrs.get("id") or "").strip()
            txt = str(attrs.get("text") or attrs.get("accessibilityText") or attrs.get("content-desc") or "").strip()

            combined = f"{rid} {txt}".strip()
            for ind in OS_ANR_INDICATORS:
                if ind.lower() in combined.lower():
                    hit = f"{file_label}: id='{rid or '-'}' | text='{scrub(txt[:80])}'"
                    if hit not in os_modal_hits:
                        os_modal_hits.append(hit)
                    break

            if (rid or txt) and len(visible_nodes) < 40:
                entry = f"id='{rid or '-'}' | text='{scrub(txt[:60])}'"
                if entry not in visible_nodes:
                    visible_nodes.append(entry)

            for v in obj.values():
                if isinstance(v, (dict, list)):
                    walk_node(v, file_label)
        elif isinstance(obj, list):
            for item in obj:
                walk_node(item, file_label)

    for jf in json_files[:30]:
        rel = jf.relative_to(maestro_out_dir).as_posix()
        scanned.append(rel)
        raw = jf.read_text(encoding="utf-8", errors="replace")
        try:
            parsed = json.loads(raw)
            walk_node(parsed, rel)
        except json.JSONDecodeError:
            for ind in OS_ANR_INDICATORS:
                if ind.lower() in raw.lower():
                    os_modal_hits.append(f"{rel}: raw text contains '{ind}'")
                    break

    return os_modal_hits, visible_nodes[:15], scanned


def _parse_maestro_matrix(qa_dir: Path, expected_flows: list[str]) -> list[MaestroFlowReport]:
    matrix: list[MaestroFlowReport] = []
    junit_map: dict[str, Path] = {}
    for p in sorted(qa_dir.glob("maestro-junit-*.xml")):
        flow_key = p.stem.removeprefix("maestro-junit-")
        junit_map[flow_key] = p

    # Fallback single JUnit if named maestro-junit.xml
    single_junit = qa_dir / "maestro-junit.xml"
    if not junit_map and single_junit.is_file():
        junit_map["01_cold_start_and_crash_guard"] = single_junit

    seen_keys = set(expected_flows)
    ordered_keys = list(expected_flows) + sorted(k for k in junit_map if k not in seen_keys)

    for flow_id in ordered_keys:
        junit_file = junit_map.get(flow_id)
        log_file = qa_dir / f"maestro-log-{flow_id}.txt"
        log_lines: list[str] = []
        if log_file.is_file():
            log_lines = [
                scrub(ln.rstrip())
                for ln in log_file.read_text(encoding="utf-8", errors="replace").splitlines()
                if ln.strip()
            ][-20:]

        if junit_file is None or not junit_file.is_file():
            detail = "NOT EXECUTED — TIMEOUT/EMULATOR DIED before this flow started"
            if log_lines:
                detail = f"NOT EXECUTED / ABORTED — {' | '.join(log_lines[-3:])}"
            matrix.append(
                MaestroFlowReport(
                    flow_id=flow_id,
                    status="NOT_EXECUTED",
                    duration_sec=0.0,
                    detail=detail,
                    log_excerpt=log_lines,
                )
            )
            continue

        try:
            root = ET.parse(junit_file).getroot()
            tcs = root.findall(".//testcase")
            if not tcs:
                status_str = "FAIL" if any("DEADLINE_EXCEEDED" in ln or "Device server died" in ln or "Failed" in ln for ln in log_lines) else "PASS"
                matrix.append(
                    MaestroFlowReport(
                        flow_id=flow_id,
                        status=status_str,
                        duration_sec=0.0,
                        detail=" | ".join(log_lines[-3:]) if log_lines else "Empty JUnit testcase list",
                        log_excerpt=log_lines,
                    )
                )
                continue

            tc = tcs[0]
            dur = float(tc.attrib.get("time", "0") or 0.0)
            fail = tc.find("failure")
            err = tc.find("error")
            bad = fail if fail is not None else err
            if bad is not None:
                msg = scrub((bad.attrib.get("message") or bad.text or "Flow failed").strip())
                matrix.append(
                    MaestroFlowReport(
                        flow_id=flow_id,
                        status="FAIL",
                        duration_sec=dur,
                        detail=msg,
                        log_excerpt=log_lines,
                    )
                )
            else:
                matrix.append(
                    MaestroFlowReport(
                        flow_id=flow_id,
                        status="PASS",
                        duration_sec=dur,
                        detail="Passed",
                        log_excerpt=log_lines,
                    )
                )
        except ET.ParseError as exc:
            matrix.append(
                MaestroFlowReport(
                    flow_id=flow_id,
                    status="FAIL",
                    duration_sec=0.0,
                    detail=f"JUnit XML parse error: {exc}",
                    log_excerpt=log_lines,
                )
            )

    return matrix


def render_qa_summary(ctx: GitHubContext, status: str, qa_dir: Path) -> str:
    xray_md_path = qa_dir / "sandy-deep-xray-summary.md"
    dossier_path = qa_dir / "sandy-deep-xray-dossier.json"
    cold_start_path = qa_dir / "cold-start.txt"
    emu_health_path = qa_dir / "emulator-health.txt"
    crash_logcat_path = qa_dir / "filtered-crash-logcat.txt"

    parts: list[str] = []
    if xray_md_path.is_file():
        parts.append(scrub(xray_md_path.read_text(encoding="utf-8", errors="replace").strip()))
    else:
        parts.append(f"# Sandy OS Deep X-Ray Forensic Summary — Status: `{status}`")

    dossier: dict[str, Any] = {}
    if dossier_path.is_file():
        try:
            dossier = json.loads(dossier_path.read_text(encoding="utf-8", errors="replace"))
        except json.JSONDecodeError:
            dossier = {}

    suite_name = os.environ.get("TEST_SUITE", "full").strip().lower() or "full"
    expected_flows = EXPECTED_MAESTRO_FLOWS_BY_SUITE.get(suite_name, EXPECTED_MAESTRO_FLOWS_BY_SUITE["full"])
    matrix = _parse_maestro_matrix(qa_dir, expected_flows)

    cold_raw = cold_start_path.read_text(encoding="utf-8", errors="replace") if cold_start_path.is_file() else ""
    cold_failed = "Status: timeout" in cold_raw or "LaunchState: UNKNOWN" in cold_raw
    health_raw = emu_health_path.read_text(encoding="utf-8", errors="replace") if emu_health_path.is_file() else ""
    emulator_died = "EMULATOR_DIED" in health_raw

    crash_raw = crash_logcat_path.read_text(encoding="utf-8", errors="replace") if crash_logcat_path.is_file() else ""
    has_logcat_crashes = bool(
        crash_raw.strip()
        and "Zero FATAL EXCEPTION" not in crash_raw
        and any(k in crash_raw for k in ("FATAL EXCEPTION", "AndroidRuntime", "ANR in", "Fatal signal", "OutOfMemoryError"))
    )

    flow_04_missing = any(f.flow_id == "04_full_journey_recorded" and f.status == "NOT_EXECUTED" for f in matrix)
    any_flow_bad = any(f.status != "PASS" for f in matrix)
    needs_forensic = (
        status.strip().lower() != "success"
        or any_flow_bad
        or flow_04_missing
        or cold_failed
        or emulator_died
        or has_logcat_crashes
    )

    if not needs_forensic:
        return "\n\n".join(parts) + "\n"

    os_modal_hits, visible_nodes, scanned_hierarchies = _extract_hierarchy_findings(qa_dir / "maestro-output")

    all_logs_blob = "\n".join(
        [f.detail for f in matrix]
        + [ln for f in matrix for ln in f.log_excerpt]
        + [health_raw, cold_raw]
    )

    # Root-cause classification
    causes: list[str] = []
    if os_modal_hits:
        causes.append("OS_ANR_DIALOG_BLOCKING_UI")
    if emulator_died or any(k in all_logs_blob for k in ("DEADLINE_EXCEEDED", "Device server died", "not found", "EMULATOR_DIED")):
        causes.append("EMULATOR_TRANSPORT_DIED")
    if any("NOT_EXECUTED" == f.status or "timed out" in f.detail.lower() or "timeout" in f.detail.lower() for f in matrix):
        causes.append("FLOW_OR_STEP_TIMEOUT")
    if any("Assertion is false" in f.detail or "not visible" in f.detail.lower() for f in matrix) and not os_modal_hits:
        causes.append("MISSING_OR_RENAMED_TEST_TAG")
    if has_logcat_crashes:
        causes.append("APP_CRASH_OR_ANR_IN_LOGCAT")
    if cold_failed:
        causes.append("COLD_START_TIMEOUT")
    if not causes:
        causes.append("FLOW_OR_STEP_TIMEOUT" if status.lower() == "cancelled" else "APP_CRASH_OR_ANR_IN_LOGCAT")

    checklist: list[str] = []
    if "OS_ANR_DIALOG_BLOCKING_UI" in causes:
        checklist.append("Switch CI emulator to lightweight `api-level: 34` + `google_atd` (`aosp_atd` fallback) and keep 3-layer ANR dismissal active.")
    if "EMULATOR_TRANSPORT_DIED" in causes:
        checklist.append("Keep bounded `timeout 240s` per Maestro flow + `adb reconnect offline` circuit breaker and inspect host RAM/SwiftShader pressure.")
    if "MISSING_OR_RENAMED_TEST_TAG" in causes:
        checklist.append("Compare failed Maestro `id:` assertions against the visible `resource-id` nodes captured below (verify `testTagsAsResourceId = true` on parent window).")
    if "APP_CRASH_OR_ANR_IN_LOGCAT" in causes:
        checklist.append("Fix the exception/ANR stacktrace in `filtered-crash-logcat.txt`.")
    if "COLD_START_TIMEOUT" in causes:
        checklist.append("Check `cold-start.txt` `WaitTime` / `TotalTime` and ensure OS ANR modals did not hold window focus during launch.")
    if not checklist:
        checklist.append("Inspect the Maestro flow failure messages and attached `qa-artifacts/` logs.")

    forensic_lines: list[str] = [
        "",
        "---",
        "",
        f"## 🚨 Sandy OS Cloud Emulator QA Forensic Failure Report (`{', '.join(causes)}`)",
        "",
        f"- **Workflow / Job Status:** `{ctx.workflow_name}` / `{status}`",
        f"- **Repository & Branch:** `{ctx.repository}` (`{ctx.branch}`) | **Commit:** `{ctx.commit_sha}` (`{ctx.short_sha}`)",
        f"- **Run URL:** {ctx.run_url}",
        "",
        "### 1. Exact Maestro Flow Failure Matrix",
        "",
        "| Flow | Status | Duration (s) | Detail |",
        "| :--- | :--- | ---: | :--- |",
    ]
    for f in matrix:
        badge = "✅ PASS" if f.status == "PASS" else ("⏭️ NOT EXECUTED" if f.status == "NOT_EXECUTED" else "❌ FAIL")
        forensic_lines.append(f"| `{f.flow_id}` | **{badge}** | {f.duration_sec:.2f} | {safe_md_cell(f.detail, 200)} |")

    forensic_lines.extend([
        "",
        "### 2. Automated UIAutomator Screen-Hierarchy OS-Dialog & Blocker Detector",
        "",
        f"- **Hierarchy JSON files scanned:** `{len(scanned_hierarchies)}`",
    ])
    if os_modal_hits:
        forensic_lines.append(f"- **🚨 OS Modal / ANR Dialog Detected Blocking UI (`{len(os_modal_hits)}` hits):**")
        for hit in os_modal_hits[:10]:
            forensic_lines.append(f"  - `{hit}`")
    else:
        forensic_lines.append("- **OS Modal / ANR Dialog Detected:** None found in captured hierarchy JSONs.")

    if visible_nodes:
        forensic_lines.append("")
        forensic_lines.append("**Top Visible UIAutomator Nodes Captured at Failure Time:**")
        forensic_lines.append("```text")
        forensic_lines.extend(visible_nodes[:15])
        forensic_lines.append("```")

    if cold_raw.strip():
        forensic_lines.extend([
            "",
            "**Cold Start (`cold-start.txt`):**",
            "```text",
            scrub(cold_raw.strip()),
            "```",
        ])

    forensic_lines.extend([
        "",
        "### 3. Auto-Classified Root Cause & Concrete Fix Checklist",
        "",
        f"- **Classified Root Cause(s):** `{', '.join(causes)}`",
        *[f"- [ ] {item}" for item in checklist],
        "",
    ])

    # Section 4: Ready-to-Copy Gemini / Google AI Studio Fix Prompt
    prompt_lines: list[str] = [
        f"Fix ONLY the Cloud Android Emulator QA / Maestro failure in `{ctx.repository}` (branch `{ctx.branch}`, commit `{ctx.commit_sha}`).",
        f"Run URL: {ctx.run_url}",
        f"Classified Root Cause(s): {', '.join(causes)}",
        "",
        "STRICT SCOPE LOCK:",
        "- Fix ONLY the CI emulator, ANR-guard, timeout, testTag semantics, or crash defect below; do NOT alter unrelated app features.",
        "- Do NOT weaken Maestro assertions or delete flows.",
        "",
        "Maestro Flow Results:",
    ]
    for f in matrix:
        prompt_lines.append(f"- {f.flow_id}: {f.status} ({f.duration_sec:.2f}s) -> {f.detail[:220]}")
    if os_modal_hits:
        prompt_lines.append("")
        prompt_lines.append("OS Blocking Dialogs Detected in Screen Hierarchy:")
        for hit in os_modal_hits[:8]:
            prompt_lines.append(f"- {hit}")
    elif visible_nodes:
        prompt_lines.append("")
        prompt_lines.append("Visible UI Nodes at Failure:")
        for vn in visible_nodes[:15]:
            prompt_lines.append(f"- {vn}")
    if has_logcat_crashes:
        prompt_lines.append("")
        prompt_lines.append("Logcat Crash/ANR Excerpt:")
        for ln in scrub(crash_raw).splitlines()[:20]:
            prompt_lines.append(f"  {ln}")
    if cold_failed and cold_raw.strip():
        prompt_lines.append("")
        prompt_lines.append("Cold Start Output:")
        prompt_lines.append("  " + scrub(cold_raw.strip()).replace("\n", " | "))

    forensic_lines.extend([
        "### 4. Ready-to-Copy Gemini / Google AI Studio Fix Prompt",
        "",
        "```text",
        *[scrub(pl) for pl in prompt_lines],
        "```",
        "",
    ])

    return "\n\n".join(parts) + "\n" + "\n".join(forensic_lines)


def write_summary(summary_path: Optional[Path], markdown: str) -> str:
    bounded = enforce_byte_limit(scrub(markdown), MAX_SUMMARY_BYTES)
    if summary_path:
        summary_path.parent.mkdir(parents=True, exist_ok=True)
        with open(summary_path, "a", encoding="utf-8") as fh:
            fh.write(bounded + ("\n" if not bounded.endswith("\n") else ""))
    return bounded


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Sandy OS CI & Emulator Forensic Summary Generator")
    parser.add_argument("--mode", required=True, choices=("build", "qa"))
    parser.add_argument("--status", default="failure")
    parser.add_argument("--summary-file", default=os.environ.get("GITHUB_STEP_SUMMARY", ""))
    parser.add_argument("--gradle-log", default="/tmp/gradle-build.log")
    parser.add_argument("--junit-dir", default="app/build/test-results/testDebugUnitTest")
    parser.add_argument("--qa-dir", default="qa-artifacts")
    parser.add_argument("--apk-path", default="")
    args = parser.parse_args(argv)

    ctx = GitHubContext.from_env()
    summary_file = Path(args.summary_file).expanduser() if args.summary_file.strip() else None

    if args.mode == "build":
        junit = parse_junit_dir(Path(args.junit_dir))
        glog = analyze_gradle_log(Path(args.gradle_log))
        apk = Path(args.apk_path) if args.apk_path.strip() else None
        md = render_build_summary(ctx, args.status, junit, glog, apk)
    else:
        md = render_qa_summary(ctx, args.status, Path(args.qa_dir))

    written = write_summary(summary_file, md)
    print(f"CI forensic summary generated ({args.mode}, status={args.status}, bytes={len(written.encode('utf-8'))})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
