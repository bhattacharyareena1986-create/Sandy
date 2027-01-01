#!/usr/bin/env bash
# Sandy OS — Cloud Android Emulator QA Harness
# Installs Debug APK, captures Cold Start TTID, runs Maestro E2E + screen recording,
# captures dumpsys meminfo & logcat, generates Narrated QA MP4 & 5-Pillar Deep X-Ray Dossier.

set -uo pipefail

export PATH="$HOME/.maestro/bin:${ANDROID_HOME:-}/platform-tools:${ANDROID_SDK_ROOT:-}/platform-tools:$PATH"

command -v adb >/dev/null 2>&1 || { echo "::error::adb not found in PATH=$PATH"; exit 1; }
command -v maestro >/dev/null 2>&1 || { echo "::error::maestro not found in PATH=$PATH"; exit 1; }
maestro --version

APP_ID="com.sandyos.supermixed.app"
MAIN_ACTIVITY="com.example.MainActivity"
APK_PATH="${APK_PATH:-app/build/outputs/apk/debug/app-debug.apk}"
ARTIFACTS_DIR="${ARTIFACTS_DIR:-qa-artifacts}"
TEST_SUITE="${TEST_SUITE:-full}"

mkdir -p "$ARTIFACTS_DIR/screenshots" "$ARTIFACTS_DIR/maestro-output"

if [ ! -s "$APK_PATH" ]; then
  echo "::error::APK not found or empty at $APK_PATH"
  exit 1
fi

echo "[1/7] Waiting for Android emulator boot completion..."
adb wait-for-device
BOOT_WAIT=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n ')" = "1" ]; do
  sleep 2
  BOOT_WAIT=$((BOOT_WAIT + 2))
  if [ "$BOOT_WAIT" -ge 120 ]; then
    echo "::warning::Timed out waiting for sys.boot_completed after 120s; continuing anyway."
    break
  fi
done

adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell input keyevent 82 >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb logcat -c || true

echo "[2/7] Installing Debug APK ($APK_PATH)..."
adb install -r -g "$APK_PATH"

echo "[3/7] Measuring Cold Start TTID via adb shell am start -W..."
adb shell am start -W -n "${APP_ID}/${MAIN_ACTIVITY}" > "${ARTIFACTS_DIR}/cold-start.txt" 2>&1 || true
cat "${ARTIFACTS_DIR}/cold-start.txt" || true
sleep 2
adb shell am force-stop "${APP_ID}" || true

echo "[4/7] Starting background screenrecord fallback..."
SCREENREC_REMOTE="/sdcard/sandy-qa-fallback.mp4"
adb shell rm -f "$SCREENREC_REMOTE" >/dev/null 2>&1 || true
adb shell screenrecord --bit-rate 2000000 --time-limit 180 "$SCREENREC_REMOTE" >/dev/null 2>&1 &
SCREENREC_PID=$!

echo "[5/7] Executing Maestro E2E suite (TEST_SUITE=${TEST_SUITE})..."
MAESTRO_EXIT=0
if [ "$TEST_SUITE" = "smoke" ]; then
  maestro test .maestro/01_cold_start_and_crash_guard.yaml \
    --test-output-dir "${ARTIFACTS_DIR}/maestro-output" \
    --format junit \
    --output "${ARTIFACTS_DIR}/maestro-junit.xml" || MAESTRO_EXIT=$?
elif [ "$TEST_SUITE" = "recorded" ]; then
  maestro test .maestro/04_full_journey_recorded.yaml \
    --test-output-dir "${ARTIFACTS_DIR}/maestro-output" \
    --format junit \
    --output "${ARTIFACTS_DIR}/maestro-junit.xml" || MAESTRO_EXIT=$?
else
  maestro test .maestro \
    --test-output-dir "${ARTIFACTS_DIR}/maestro-output" \
    --format junit \
    --output "${ARTIFACTS_DIR}/maestro-junit.xml" || MAESTRO_EXIT=$?
fi

echo "[6/7] Stopping screenrecord & collecting meminfo, logcat, screenshots..."
adb shell pkill -INT screenrecord >/dev/null 2>&1 || true
for _wait_sr in 1 2 3 4 5 6; do
  if [ -z "$(adb shell pidof screenrecord 2>/dev/null | tr -d '\r\n ')" ] && ! kill -0 "$SCREENREC_PID" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
if kill -0 "$SCREENREC_PID" >/dev/null 2>&1; then
  kill -INT "$SCREENREC_PID" >/dev/null 2>&1 || true
  wait "$SCREENREC_PID" 2>/dev/null || true
fi
LOCAL_SCREENREC="${ARTIFACTS_DIR}/emulator-screenrecord.mp4"
adb pull "$SCREENREC_REMOTE" "$LOCAL_SCREENREC" >/dev/null 2>&1 || true
adb shell rm -f "$SCREENREC_REMOTE" >/dev/null 2>&1 || true
if [ -f "$LOCAL_SCREENREC" ] && command -v ffprobe >/dev/null 2>&1; then
  if ! ffprobe -v error -select_streams v:0 -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 "$LOCAL_SCREENREC" | grep -Eq '^[0-9]+(\.[0-9]+)?$'; then
    echo "::warning::Pulled screenrecord MP4 failed ffprobe validation; discarding corrupt file so narrator uses screenshot slideshow fallback."
    rm -f "$LOCAL_SCREENREC"
  fi
fi

adb shell dumpsys meminfo "${APP_ID}" > "${ARTIFACTS_DIR}/meminfo.txt" 2>&1 || true
adb logcat -d -v time > "${ARTIFACTS_DIR}/raw-logcat.txt" 2>&1 || true

find . -maxdepth 2 -name "*.png" -exec mv {} "${ARTIFACTS_DIR}/screenshots/" \; 2>/dev/null || true
find . -maxdepth 2 -name "qa-journey-recording*.mp4" -exec mv {} "${ARTIFACTS_DIR}/" \; 2>/dev/null || true
if [ -d "$HOME/.maestro/tests" ]; then
  find "$HOME/.maestro/tests" -maxdepth 4 -name "*.png" -exec cp -n {} "${ARTIFACTS_DIR}/screenshots/" \; 2>/dev/null || true
  find "$HOME/.maestro/tests" -maxdepth 4 -name "*.mp4" -exec cp -n {} "${ARTIFACTS_DIR}/" \; 2>/dev/null || true
fi
find "${ARTIFACTS_DIR}/maestro-output" -name "*.png" -exec cp -n {} "${ARTIFACTS_DIR}/screenshots/" \; 2>/dev/null || true

echo "[7/7] Generating 5-Pillar Deep X-Ray Dossier & Audio-Narrated QA MP4..."
python3 scripts/sandy_deep_xray_engine.py \
  --repo-root . \
  --apk-path "$APK_PATH" \
  --artifacts-dir "$ARTIFACTS_DIR" \
  --maestro-exit-code "$MAESTRO_EXIT" \
  --no-step-summary || true

python3 scripts/qa_video_narrator.py \
  --artifacts-dir "$ARTIFACTS_DIR" \
  --dossier-path "${ARTIFACTS_DIR}/sandy-deep-xray-dossier.json" \
  --output-video "${ARTIFACTS_DIR}/qa-narrated-video.mp4" || true

# Re-run X-Ray engine briefly to refresh narrated video metadata & append final summary to GitHub Step Summary
python3 scripts/sandy_deep_xray_engine.py \
  --repo-root . \
  --apk-path "$APK_PATH" \
  --artifacts-dir "$ARTIFACTS_DIR" \
  --maestro-exit-code "$MAESTRO_EXIT" || true

echo "Emulator QA harness finished with MAESTRO_EXIT=${MAESTRO_EXIT}"
exit "$MAESTRO_EXIT"
