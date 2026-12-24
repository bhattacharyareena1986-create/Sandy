#!/usr/bin/env python3
"""
Sandy OS (CARBON FUSION OMNI-CORE) — Automated Forensic Invariant Guard
Pure Python 3 stdlib check. Exits 0 ONLY when every canonical invariant passes.
"""

from __future__ import annotations

import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

CANONICAL_APP_ID = "com.sandyos.supermixed.app"
CANONICAL_NAMESPACE = "com.example"
CANONICAL_PROJECT_ID = "sandeep-8cde3"
CANONICAL_MOBILESDK_APP_ID = "1:348151557212:android:86d6d876745eead0c90a99"
CANONICAL_WEB_CLIENT_ID = "348151557212-rai2b6c3dpa938mg8e37knoogk3mb27d.apps.googleusercontent.com"
CANONICAL_WORKER_NAME = "sandy"
CANONICAL_GATEWAY_URL = "https://sandy.bhattacharyareena1986.workers.dev"

failures: list[str] = []
passes: list[str] = []


def check(cond: bool, label: str, detail: str = "") -> None:
    if cond:
        passes.append(f"PASS: {label}")
    else:
        msg = f"FAIL: {label}" + (f" -> {detail}" if detail else "")
        failures.append(msg)


def read_text(rel_path: str) -> str:
    p = ROOT / rel_path
    if not p.exists():
        failures.append(f"FAIL: Missing required file {rel_path}")
        return ""
    return p.read_text(encoding="utf-8", errors="replace")


def main() -> int:
    # 1. Gradle build identity lock
    gradle = read_text("app/build.gradle.kts")
    check(f'applicationId = "{CANONICAL_APP_ID}"' in gradle, "Gradle applicationId matches canonical ID")
    check(f'namespace = "{CANONICAL_NAMESPACE}"' in gradle, "Gradle namespace matches com.example")
    check(CANONICAL_WEB_CLIENT_ID in gradle, "Gradle MANUAL_GOOGLE_WEB_CLIENT_ID matches canonical OAuth client")
    check(CANONICAL_GATEWAY_URL in gradle, "Gradle DEFAULT_SMART_GATEWAY_URL matches live Worker URL")

    # 2. Firebase google-services.json lock
    gs_raw = read_text("app/google-services.json")
    if gs_raw:
        try:
            gs = json.loads(gs_raw)
            proj_id = gs.get("project_info", {}).get("project_id")
            client0 = (gs.get("client") or [{}])[0]
            app_id = client0.get("client_info", {}).get("mobilesdk_app_id")
            pkg = client0.get("client_info", {}).get("android_client_info", {}).get("package_name")
            oauth_clients = client0.get("oauth_client") or []
            web_clients = [c.get("client_id") for c in oauth_clients if c.get("client_type") == 3]
            check(proj_id == CANONICAL_PROJECT_ID, "google-services.json project_id == sandeep-8cde3", str(proj_id))
            check(app_id == CANONICAL_MOBILESDK_APP_ID, "google-services.json mobilesdk_app_id matches canonical", str(app_id))
            check(pkg == CANONICAL_APP_ID, "google-services.json package_name matches applicationId", str(pkg))
            check(CANONICAL_WEB_CLIENT_ID in web_clients, "google-services.json client_type==3 matches canonical Web Client ID", str(web_clients))
        except Exception as exc:
            failures.append(f"FAIL: app/google-services.json JSON parse error -> {exc}")

    # 3. Room database version & non-destructive migration lock
    db_src = read_text("app/src/main/java/com/example/database/SuperMixedDatabase.kt")
    check("version = 7" in db_src, "SuperMixedDatabase strictly version = 7")
    for mig in ("MIGRATION_1_2", "MIGRATION_2_3", "MIGRATION_3_4", "MIGRATION_4_5", "MIGRATION_5_6", "MIGRATION_6_7"):
        check(mig in db_src, f"SuperMixedDatabase preserves {mig}")
    check("fallbackToDestructiveMigration" not in db_src, "SuperMixedDatabase contains ZERO fallbackToDestructiveMigration calls")

    # 4. Cloudflare Worker wrangler.toml & package.json checks
    wrangler = read_text("cloudflare-smart-gateway/wrangler.toml")
    check(re.search(r'^name\s*=\s*"' + CANONICAL_WORKER_NAME + r'"', wrangler, re.M) is not None, "wrangler.toml worker name == sandy")
    check(f'FIREBASE_PROJECT_ID = "{CANONICAL_PROJECT_ID}"' in wrangler, "wrangler.toml FIREBASE_PROJECT_ID == sandeep-8cde3")
    check(re.search(r'^binding\s*=\s*"AI"', wrangler, re.M) is not None, "wrangler.toml Workers AI binding == AI")
    active_allowed_pkg = [ln for ln in wrangler.splitlines() if ln.strip() and not ln.strip().startswith("#") and "ALLOWED_APP_PACKAGES" in ln]
    check(len(active_allowed_pkg) == 0, "wrangler.toml leaves ALLOWED_APP_PACKAGES unset/empty", str(active_allowed_pkg))

    # 5. ProGuard release keep rules
    pg = read_text("proguard-rules.pro") if (ROOT / "proguard-rules.pro").exists() else read_text("app/proguard-rules.pro")
    check("-keep class com.example.fusion.**" in pg, "proguard-rules.pro keeps com.example.fusion.**")
    check("-keep class com.example.multimodal.**" in pg, "proguard-rules.pro keeps com.example.multimodal.**")
    check("-keep class com.example.database.**" in pg, "proguard-rules.pro keeps com.example.database.**")

    # 6. Zero-Spend Billing Guard & Video Cancellation Lock
    vid_handler = read_text("cloudflare-smart-gateway/src/video/jobHandler.ts")
    img_handler = read_text("cloudflare-smart-gateway/src/image/jobHandler.ts")
    check("validatePaidRenderApproval" in vid_handler and "402" in vid_handler, "Worker video jobHandler enforces 402 Zero-Spend Billing Guard")
    check("validatePaidImageApproval" in img_handler and "402" in img_handler, "Worker image jobHandler enforces 402 Zero-Spend Billing Guard")
    check('cached.status === "CANCELLED"' in vid_handler, "Worker handleGetVideoJob preserves CANCELLED video state without upstream re-poll")

    # 7. UI & Wire Contract Parity
    fusion_models = read_text("app/src/main/java/com/example/fusion/CarbonFusionModels.kt")
    img_router = read_text("app/src/main/java/com/example/multimodal/image/ImageProviderRouter.kt")
    settings_screen = read_text("app/src/main/java/com/example/ui/screens/SettingsScreen.kt")
    check("carbon_fusion_omni_auto" in fusion_models and "omni_image_to_video" in fusion_models, "CarbonFusionModels maps live Worker engine & route wire IDs")
    check('item.optBoolean("ok", false)' in img_router, "ImageProviderRouter parses Worker boolean ok=true in /v1/images/multi")
    check("GatewayActivationStatusBanner" in settings_screen and "GatewayActivationBlue" in settings_screen, "SettingsScreen preserves blue GatewayActivationStatusBanner")

    # 8. XML / JSON structural validation
    xml_targets = [
        "app/src/main/AndroidManifest.xml",
        "app/src/main/res/values/strings.xml",
        "app/src/main/res/values/firebase_applet_config.xml",
    ]
    for xt in xml_targets:
        xp = ROOT / xt
        if xp.exists():
            try:
                ET.parse(xp)
                passes.append(f"PASS: Valid XML ({xt})")
            except ET.ParseError as exc:
                failures.append(f"FAIL: Malformed XML {xt} -> {exc}")

    for jp in ["app/google-services.json", "cloudflare-smart-gateway/package.json", "cloudflare-smart-gateway/tsconfig.json"]:
        jfp = ROOT / jp
        if jfp.exists():
            try:
                json.loads(jfp.read_text(encoding="utf-8"))
                passes.append(f"PASS: Valid JSON ({jp})")
            except Exception as exc:
                failures.append(f"FAIL: Malformed JSON {jp} -> {exc}")

    # 9. Runtime code hygiene: no secrets, no stubs, no unsupported CSS color functions
    secret_patterns = [
        ("Google API key literal", re.compile(r"AIza[0-9A-Za-z_-]{35}")),
        ("OpenAI sk literal", re.compile(r"\bsk-[A-Za-z0-9]{20,}\b")),
        ("Groq gsk literal", re.compile(r"\bgsk_[A-Za-z0-9]{20,}\b")),
    ]
    bad_css = re.compile(r"\b(oklch|oklab|color-mix)\s*\(|backdrop-blur")
    stub_pattern = re.compile(r"\bTODO\(|NotImplementedError")

    runtime_dirs = [ROOT / "app" / "src" / "main", ROOT / "cloudflare-smart-gateway" / "src"]
    scanned_files = 0
    for rdir in runtime_dirs:
        if not rdir.exists():
            continue
        for dirpath, _, filenames in os.walk(rdir):
            for fname in filenames:
                if not fname.endswith((".kt", ".java", ".ts", ".js", ".mjs", ".css")):
                    continue
                fp = Path(dirpath) / fname
                rel = fp.relative_to(ROOT).as_posix()
                txt = fp.read_text(encoding="utf-8", errors="replace")
                scanned_files += 1
                for sname, srx in secret_patterns:
                    if srx.search(txt):
                        failures.append(f"FAIL: Hardcoded {sname} detected in {rel}")
                if bad_css.search(txt):
                    failures.append(f"FAIL: Unsupported CSS function/backdrop-blur in {rel}")
                if stub_pattern.search(txt):
                    failures.append(f"FAIL: Unimplemented stub/TODO marker in {rel}")
    check(scanned_files > 20, f"Scanned {scanned_files} runtime source files for secrets/stubs/CSS hygiene")

    print(f"Sandy OS Forensic Guard: {len(passes)} passed, {len(failures)} failed")
    for p in passes:
        print(f"  [OK] {p}")
    for f in failures:
        print(f"  [ERR] {f}", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
