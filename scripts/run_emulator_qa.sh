#!/usr/bin/env bash
# Sandy OS — Cloud Android Emulator QA Harness
# Eliminates Maestro #3822/#3825 gRPC & stale-session crashes by running one flow per
# Maestro process, capturing baseline & post-QA meminfo/screenshots, bounding screenrecord
# strictly to Flow 04, and generating an audio-narrated MP4 + 5-Pillar Deep X-Ray Dossier.

set -uo pipefail

export PATH="$HOME/.maestro/bin:${ANDROID_HOME:-}/platform-tools:${ANDROID_SDK_ROOT:-}/platform-tools:$PATH"
export MAESTRO_DRIVER_STARTUP_TIMEOUT=180000
export MAESTRO_CLI_NO_ANALYTICS=1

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

SCREENREC_PID=""
SCREENREC_REMOTE="/sdcard/qa_flow04.mp4"

cleanup_on_exit() {
  adb shell pkill -INT screenrecord >/dev/null 2>&1 || true
  if [ -n "${SCREENREC_PID:-}" ] && kill -0 "$SCREENREC_PID" >/dev/null 2>&1; then
    kill -TERM "$SCREENREC_PID" >/dev/null 2>&1 || true
  fi
  pkill -TERM crashpad_handler >/dev/null 2>&1 || true
}
trap cleanup_on_exit EXIT

ensure_device_ready() {
  adb wait-for-device
  local state
  state="$(adb get-state 2>/dev/null | tr -d '\r\n ' || true)"
  if [ "$state" != "device" ]; then
    adb reconnect >/dev/null 2>&1 || true
    adb reconnect offline >/dev/null 2>&1 || true
    local tries=0
    while [ "$tries" -lt 15 ]; do
      sleep 2
      state="$(adb get-state 2>/dev/null | tr -d '\r\n ' || true)"
      if [ "$state" = "device" ] && [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n ')" = "1" ]; then
        break
      fi
      tries=$((tries + 1))
    done
  fi
}

clean_maestro_sessions() {
  if [ -f "$HOME/.maestro/sessions" ]; then
    sed -i '/^ANDROID_/d' "$HOME/.maestro/sessions" 2>/dev/null || true
  fi
}

echo "[1/7] Waiting for Android emulator boot completion..."
ensure_device_ready
BOOT_WAIT=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n ')" = "1" ] && adb shell pm path android >/dev/null 2>&1; do
  sleep 2
  BOOT_WAIT=$((BOOT_WAIT + 2))
  if [ "$BOOT_WAIT" -ge 120 ]; then
    echo "::warning::Timed out waiting for sys.boot_completed + pm path android after 120s; continuing anyway."
    break
  fi
done

adb shell settings put secure anr_show_background 0 >/dev/null 2>&1 || true
adb shell settings put global anr_show_background 0 >/dev/null 2>&1 || true
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 0 >/dev/null 2>&1 || true
adb shell settings put global animator_duration_scale 0 >/dev/null 2>&1 || true
adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell input keyevent 82 >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
adb logcat -c || true

dismiss_system_dialogs() {
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
  local _attempt
  for _attempt in 1 2 3; do
    if adb shell dumpsys window 2>/dev/null | grep -qiE "Application Not Responding|Not Responding|System UI isn't responding|aerr_wait"; then
      echo "[ANR-GUARD] Detected OS ANR dialog (attempt ${_attempt}); dismissing..."
      adb shell input keyevent KEYCODE_DPAD_DOWN >/dev/null 2>&1 || true
      adb shell input keyevent KEYCODE_ENTER >/dev/null 2>&1 || true
      sleep 2
    else
      break
    fi
  done
}

echo "[2/7] Installing Debug APK ($APK_PATH) & pre-granting runtime permissions..."
adb install -r -g "$APK_PATH"
for PERM in android.permission.CAMERA android.permission.RECORD_AUDIO android.permission.POST_NOTIFICATIONS; do
  adb shell pm grant "${APP_ID}" "${PERM}" >/dev/null 2>&1 || true
done

echo "[3/7] Measuring Cold Start TTID & capturing baseline meminfo + screenshot..."
dismiss_system_dialogs
adb shell am force-stop "${APP_ID}" || true
sleep 2
adb shell am start -W -n "${APP_ID}/${MAIN_ACTIVITY}" > "${ARTIFACTS_DIR}/cold-start.txt" 2>&1 || true
cat "${ARTIFACTS_DIR}/cold-start.txt" || true
sleep 3
adb shell dumpsys meminfo "${APP_ID}" > "${ARTIFACTS_DIR}/meminfo_baseline.txt" 2>&1 || true
adb exec-out screencap -p > "${ARTIFACTS_DIR}/screenshots/00_cold_start.png" 2>/dev/null || rm -f "${ARTIFACTS_DIR}/screenshots/00_cold_start.png"
adb shell am force-stop "${APP_ID}" || true

echo "[4/7] Preparing per-flow Maestro execution plan (TEST_SUITE=${TEST_SUITE})..."
FLOW_LIST=()
if [ "$TEST_SUITE" = "smoke" ]; then
  FLOW_LIST+=(".maestro/01_cold_start_and_crash_guard.yaml")
elif [ "$TEST_SUITE" = "recorded" ]; then
  FLOW_LIST+=(".maestro/04_full_journey_recorded.yaml")
else
  FLOW_LIST+=(
    ".maestro/01_cold_start_and_crash_guard.yaml"
    ".maestro/02_image_studio_e2e.yaml"
    ".maestro/03_video_studio_e2e.yaml"
    ".maestro/04_full_journey_recorded.yaml"
  )
fi

echo "[5/7] Executing isolated Maestro E2E flows (${#FLOW_LIST[@]} flows)..."
MAESTRO_EXIT=0
HEALTH_FILE="${ARTIFACTS_DIR}/emulator-health.txt"
echo "EMULATOR_HEALTHY" > "$HEALTH_FILE"

check_emulator_alive() {
  if adb get-state 2>/dev/null | grep -qx "device"; then
    return 0
  fi
  echo "::warning::ADB transport lost; attempting single bounded adb reconnect offline + wait-for-device (20s)..."
  adb reconnect offline >/dev/null 2>&1 || true
  timeout 20s adb wait-for-device >/dev/null 2>&1 || true
  if adb get-state 2>/dev/null | grep -qx "device"; then
    return 0
  fi
  echo "EMULATOR_DIED" > "$HEALTH_FILE"
  echo "::error::EMULATOR_DIED — emulator-5554 transport is unreachable after bounded reconnect."
  return 1
}

for FLOW_FILE in "${FLOW_LIST[@]}"; do
  FLOW_NAME="$(basename "$FLOW_FILE" .yaml)"
  JUNIT_OUT="${ARTIFACTS_DIR}/maestro-junit-${FLOW_NAME}.xml"
  LOG_OUT="${ARTIFACTS_DIR}/maestro-log-${FLOW_NAME}.txt"
  FLOW_OUT_DIR="${ARTIFACTS_DIR}/maestro-output/${FLOW_NAME}"
  mkdir -p "$FLOW_OUT_DIR"

  if ! check_emulator_alive; then
    MAESTRO_EXIT=1
    break
  fi

  clean_maestro_sessions
  ensure_device_ready
  dismiss_system_dialogs

  SCREENREC_PID=""
  SCREENREC_REMOTE="/sdcard/qa_flow04.mp4"
  if [ "$FLOW_NAME" = "04_full_journey_recorded" ]; then
    echo "Starting bounded 45s 1.5Mbps screenrecord for ${FLOW_NAME}..."
    adb shell rm -f "$SCREENREC_REMOTE" >/dev/null 2>&1 || true
    adb shell screenrecord --bit-rate 1500000 --time-limit 45 "$SCREENREC_REMOTE" >/dev/null 2>&1 &
    SCREENREC_PID=$!
  fi

  FLOW_RC=0
  timeout --kill-after=15s 240s maestro test \
    --test-output-dir "$FLOW_OUT_DIR" \
    --format junit \
    --output "$JUNIT_OUT" \
    "$FLOW_FILE" >"$LOG_OUT" 2>&1 || FLOW_RC=$?
  cat "$LOG_OUT" || true

  if [ "$FLOW_RC" -ne 0 ] && { [ "$FLOW_RC" -eq 124 ] || grep -Eq 'Device server died|StatusRuntimeException|UNAVAILABLE|not found|timeout' "$LOG_OUT"; }; then
    echo "::warning::${FLOW_NAME} hit Maestro disconnect/timeout (rc=${FLOW_RC}); running dead-emulator circuit breaker..."
    if ! check_emulator_alive; then
      MAESTRO_EXIT=$FLOW_RC
      break
    fi
    clean_maestro_sessions
    ensure_device_ready
    dismiss_system_dialogs
    sleep 3
    FLOW_RC=0
    timeout --kill-after=15s 240s maestro test \
      --test-output-dir "$FLOW_OUT_DIR" \
      --format junit \
      --output "$JUNIT_OUT" \
      "$FLOW_FILE" >"$LOG_OUT" 2>&1 || FLOW_RC=$?
    cat "$LOG_OUT" || true
  fi

  if [ -n "$SCREENREC_PID" ]; then
    adb shell pkill -INT screenrecord >/dev/null 2>&1 || true
    sleep 3
    if kill -0 "$SCREENREC_PID" >/dev/null 2>&1; then
      kill -INT "$SCREENREC_PID" >/dev/null 2>&1 || true
      wait "$SCREENREC_PID" 2>/dev/null || true
    fi
    LOCAL_FLOW04="${ARTIFACTS_DIR}/qa_flow04.mp4"
    adb pull "$SCREENREC_REMOTE" "$LOCAL_FLOW04" >/dev/null 2>&1 || true
    adb shell rm -f "$SCREENREC_REMOTE" >/dev/null 2>&1 || true
    if [ -f "$LOCAL_FLOW04" ] && command -v ffprobe >/dev/null 2>&1; then
      if ! ffprobe -v error -select_streams v:0 -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 "$LOCAL_FLOW04" | grep -Eq '^[0-9]+(\.[0-9]+)?$'; then
        echo "::warning::qa_flow04.mp4 failed ffprobe validation; narrator will use screenshot slideshow."
        rm -f "$LOCAL_FLOW04"
      fi
    fi
  fi

  adb exec-out screencap -p > "${ARTIFACTS_DIR}/screenshots/${FLOW_NAME}_after.png" 2>/dev/null || rm -f "${ARTIFACTS_DIR}/screenshots/${FLOW_NAME}_after.png"

  if [ "$FLOW_RC" -ne 0 ]; then
    MAESTRO_EXIT=$FLOW_RC
  fi
done

echo "[6/7] Collecting post-QA meminfo, logcat, and Maestro screenshots..."
adb shell dumpsys meminfo "${APP_ID}" > "${ARTIFACTS_DIR}/meminfo_post_qa.txt" 2>&1 || true
if [ -s "${ARTIFACTS_DIR}/meminfo_post_qa.txt" ]; then
  cp "${ARTIFACTS_DIR}/meminfo_post_qa.txt" "${ARTIFACTS_DIR}/meminfo.txt"
elif [ -s "${ARTIFACTS_DIR}/meminfo_baseline.txt" ]; then
  cp "${ARTIFACTS_DIR}/meminfo_baseline.txt" "${ARTIFACTS_DIR}/meminfo.txt"
fi
adb logcat -d -v time > "${ARTIFACTS_DIR}/raw-logcat.txt" 2>&1 || true

find . -maxdepth 2 -name "*.png" -exec mv {} "${ARTIFACTS_DIR}/screenshots/" \; 2>/dev/null || true
if [ -d "$HOME/.maestro/tests" ]; then
  find "$HOME/.maestro/tests" -maxdepth 4 -name "*.png" -exec cp -n {} "${ARTIFACTS_DIR}/screenshots/" \; 2>/dev/null || true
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

python3 scripts/sandy_deep_xray_engine.py \
  --repo-root . \
  --apk-path "$APK_PATH" \
  --artifacts-dir "$ARTIFACTS_DIR" \
  --maestro-exit-code "$MAESTRO_EXIT" || true

echo "Emulator QA harness finished with MAESTRO_EXIT=${MAESTRO_EXIT}"
exit "$MAESTRO_EXIT"
