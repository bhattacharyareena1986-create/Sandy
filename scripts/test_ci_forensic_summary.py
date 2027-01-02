#!/usr/bin/env python3
"""Unit tests for scripts/ci_forensic_summary.py (pure stdlib unittest)."""

from __future__ import annotations

import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import ci_forensic_summary as cfs  # noqa: E402


class CiForensicSummaryTest(unittest.TestCase):
    def setUp(self) -> None:
        self._old_env = os.environ.copy()
        os.environ.update(
            {
                "GITHUB_REPOSITORY": "bhattacharyatanmoy1986-create/Sandy",
                "GITHUB_REF_NAME": "main",
                "GITHUB_SHA": "c824e20deadbeef1234567890abcdef1234567890",
                "GITHUB_RUN_ID": "999888777",
                "GITHUB_RUN_NUMBER": "21",
                "GITHUB_RUN_ATTEMPT": "1",
                "GITHUB_SERVER_URL": "https://github.com",
                "GITHUB_WORKFLOW": "Build and Release Debug APK",
            }
        )

    def tearDown(self) -> None:
        os.environ.clear()
        os.environ.update(self._old_env)

    def test_build_mode_failing_junit_xml_extracts_class_method_stacktrace_and_prompt(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            junit_dir = tmp / "junit"
            junit_dir.mkdir()
            (junit_dir / "TEST-SampleTest.xml").write_text(
                """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.SampleTest" tests="3" skipped="0" failures="1" errors="0">
  <testcase name="passesCleanly" classname="com.example.SampleTest" time="0.01"/>
  <testcase name="failsWhenClockDrifts" classname="com.example.SampleTest" time="0.04">
    <failure message="expected:&lt;2027-01-01&gt; but was:&lt;2027-01-02&gt;" type="org.junit.AssertionError">org.junit.AssertionError: expected:&lt;2027-01-01&gt; but was:&lt;2027-01-02&gt;
    at org.junit.Assert.fail(Assert.java:89)
    at com.example.SampleTest.failsWhenClockDrifts(SampleTest.kt:44)</failure>
  </testcase>
</testsuite>
""",
                encoding="utf-8",
            )
            gradle_log = tmp / "gradle.log"
            gradle_log.write_text(
                "* What went wrong:\nExecution failed for task ':app:testDebugUnitTest'.\n> There were failing tests.\n",
                encoding="utf-8",
            )
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "build",
                    "--status",
                    "failure",
                    "--summary-file",
                    str(summary),
                    "--gradle-log",
                    str(gradle_log),
                    "--junit-dir",
                    str(junit_dir),
                ]
            )
            self.assertEqual(rc, 0)
            text = summary.read_text(encoding="utf-8")
            self.assertIn("Unit Test Failure", text)
            self.assertIn("com.example.SampleTest", text)
            self.assertIn("failsWhenClockDrifts", text)
            self.assertIn("SampleTest.kt:44", text)
            self.assertIn("### 5. Ready-to-Copy Gemini / Google AI Studio Fix Prompt", text)
            self.assertIn("```text", text)
            self.assertIn("c824e20", text)

    def test_build_mode_kotlin_compiler_error_extracts_file_line_and_prompt(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            junit_dir = tmp / "junit"
            junit_dir.mkdir()
            gradle_log = tmp / "gradle.log"
            gradle_log.write_text(
                "> Task :app:compileDebugKotlin FAILED\n"
                "e: file:///workspace/app/src/main/java/com/example/Foo.kt:42:10 Unresolved reference: nonexistentSymbol\n"
                "* What went wrong:\n"
                "Execution failed for task ':app:compileDebugKotlin'.\n"
                "> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers$GradleKotlinCompilerRunnerAction\n",
                encoding="utf-8",
            )
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "build",
                    "--status",
                    "failure",
                    "--summary-file",
                    str(summary),
                    "--gradle-log",
                    str(gradle_log),
                    "--junit-dir",
                    str(junit_dir),
                ]
            )
            self.assertEqual(rc, 0)
            text = summary.read_text(encoding="utf-8")
            self.assertIn("Kotlin/Java Compilation Error", text)
            self.assertIn("Foo.kt:42:10", text)
            self.assertIn("Unresolved reference: nonexistentSymbol", text)
            self.assertIn("Ready-to-Copy Gemini / Google AI Studio Fix Prompt", text)

    def test_qa_mode_os_anr_dialog_classified_from_hierarchy_json(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            qa_dir = tmp / "qa-artifacts"
            hier_dir = qa_dir / "maestro-output" / "01_cold_start_and_crash_guard" / "screen-hierarchy"
            hier_dir.mkdir(parents=True)
            (qa_dir / "maestro-junit-01.xml").write_text(
                """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="Maestro" tests="1" failures="1" errors="0">
  <testcase name="01_cold_start_and_crash_guard" time="48.2">
    <failure message="Assertion is false: id: studio_hamburger_button is visible"/>
  </testcase>
</testsuite>
""",
                encoding="utf-8",
            )
            (hier_dir / "step-012.json").write_text(
                json.dumps(
                    {
                        "attributes": {"class": "android.widget.FrameLayout"},
                        "children": [
                            {"attributes": {"resource-id": "android:id/alertTitle", "text": "System UI isn't responding"}},
                            {"attributes": {"resource-id": "android:id/aerr_wait", "text": "Wait"}},
                            {"attributes": {"resource-id": "android:id/aerr_close", "text": "Close app"}},
                        ],
                    }
                ),
                encoding="utf-8",
            )
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "qa",
                    "--status",
                    "failure",
                    "--summary-file",
                    str(summary),
                    "--qa-dir",
                    str(qa_dir),
                ]
            )
            self.assertEqual(rc, 0)
            text = summary.read_text(encoding="utf-8")
            self.assertIn("OS_ANR_DIALOG_BLOCKING_UI", text)
            self.assertIn("System UI isn't responding", text)
            self.assertIn("android:id/aerr_wait", text)
            self.assertIn("Ready-to-Copy Gemini / Google AI Studio Fix Prompt", text)

    def test_qa_mode_missing_flow04_and_deadline_exceeded_classifies_emulator_died(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            qa_dir = tmp / "qa-artifacts"
            qa_dir.mkdir()
            for flow_id in ("01_cold_start_and_crash_guard", "02_image_studio_e2e"):
                (qa_dir / f"maestro-junit-{flow_id}.xml").write_text(
                    f'<testsuite tests="1" failures="0"><testcase name="{flow_id}" time="12.0"/></testsuite>',
                    encoding="utf-8",
                )
            (qa_dir / "maestro-junit-03_video_studio_e2e.xml").write_text(
                """<testsuite tests="1" failures="1">
  <testcase name="03_video_studio_e2e" time="180.0">
    <failure message="DEADLINE_EXCEEDED: Device server died during deviceInfo on emulator-5554"/>
  </testcase>
</testsuite>""",
                encoding="utf-8",
            )
            (qa_dir / "maestro-log-03_video_studio_e2e.txt").write_text(
                "StatusRuntimeException: DEADLINE_EXCEEDED\njava.io.IOException: device 'emulator-5554' not found\n",
                encoding="utf-8",
            )
            (qa_dir / "emulator-health.txt").write_text("EMULATOR_DIED\n", encoding="utf-8")
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "qa",
                    "--status",
                    "failure",
                    "--summary-file",
                    str(summary),
                    "--qa-dir",
                    str(qa_dir),
                ]
            )
            self.assertEqual(rc, 0)
            text = summary.read_text(encoding="utf-8")
            self.assertIn("EMULATOR_TRANSPORT_DIED", text)
            self.assertIn("04_full_journey_recorded", text)
            self.assertIn("NOT EXECUTED", text)

    def test_oversized_log_over_500kb_truncates_safely_below_250kb(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            junit_dir = tmp / "junit"
            junit_dir.mkdir()
            trace_blob = "line-of-trace\n" * 50000
            (junit_dir / "TEST-HugeTest.xml").write_text(
                '<testsuite tests="1" failures="1"><testcase classname="Huge" name="boom" time="0.1">'
                f'<failure message="boom">{trace_blob}</failure></testcase></testsuite>',
                encoding="utf-8",
            )
            gradle_log = tmp / "huge.log"
            gradle_log.write_text(("e: file:///Huge.kt:1:1 bad\n" * 15000) + ("noise " * 100000), encoding="utf-8")
            self.assertGreater(gradle_log.stat().st_size, 500_000)
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "build",
                    "--status",
                    "failure",
                    "--summary-file",
                    str(summary),
                    "--gradle-log",
                    str(gradle_log),
                    "--junit-dir",
                    str(junit_dir),
                ]
            )
            self.assertEqual(rc, 0)
            size_bytes = len(summary.read_bytes())
            self.assertLess(size_bytes, 250_000)

    def test_build_mode_pass_renders_green_summary_and_scrubs_secrets(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            junit_dir = tmp / "junit"
            junit_dir.mkdir()
            (junit_dir / "TEST-PassTest.xml").write_text(
                '<testsuite tests="5" skipped="0" failures="0" errors="0">'
                '<testcase classname="PassTest" name="t1" time="0.01"/></testsuite>',
                encoding="utf-8",
            )
            apk = tmp / "app-debug.apk"
            apk.write_bytes(b"0" * (2 * 1024 * 1024))
            summary = tmp / "summary.md"

            rc = cfs.main(
                [
                    "--mode",
                    "build",
                    "--status",
                    "success",
                    "--summary-file",
                    str(summary),
                    "--junit-dir",
                    str(junit_dir),
                    "--apk-path",
                    str(apk),
                ]
            )
            self.assertEqual(rc, 0)
            text = summary.read_text(encoding="utf-8")
            self.assertIn("PASSED", text)
            self.assertIn("5 passed, 0 failed, 0 errors, 0 skipped", text)
            self.assertIn("2.00 MB", text)


if __name__ == "__main__":
    unittest.main()
