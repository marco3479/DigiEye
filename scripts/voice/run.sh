#!/usr/bin/env bash
# macOS / Apple Silicon. Production phone and development AVD data are never copied.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$PWD"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
export EXPO_NO_TELEMETRY=1 PYTHONDONTWRITEBYTECODE=1 GRPC_VERBOSITY=ERROR
cache="$root/.voice-test-cache"
mkdir -p "$cache"
export DIGIEYE_BACKEND_PORT=18787
for port in 18081 18787 5586 5587 8566; do
  if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null; then
    echo "Test port $port is already in use. Close its development process before running the isolated suite." >&2
    exit 1
  fi
done
local_audio=false
if [[ "${1:-}" == "--local-audio" ]]; then
  local_audio=true
else
  test -f server/.env.local
  node --env-file=server/.env.local -e 'if (!process.env.OPENAI_API_KEY) throw Error("Configure the DigiEye project key first")'
fi
test -f "$ANDROID_HOME/system-images/android-36/default/arm64-v8a/system.img"
work="$(mktemp -d -t digieye-voice)"
children=()
cleanup() {
  for pid in "${children[@]:-}"; do
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
  done
  wait 2>/dev/null || true
  rm -rf -- "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
if [[ ! -x "$cache/venv/bin/python" ]]; then python3 -m venv "$cache/venv"; fi
"$cache/venv/bin/python" -m pip -q install -r scripts/voice/requirements.txt
if [[ ! -f "$cache/espeak.apk" ]]; then
  curl -fsSL --max-time 120 https://f-droid.org/repo/com.reecedunn.espeak_22.apk -o "$work/espeak.apk"
  mv "$work/espeak.apk" "$cache/espeak.apk"
fi
echo "0a7822fec54d7f7ae759ffedc9afeaa77f809587b171fb2101998787821ec790  $cache/espeak.apk" | shasum -a 256 -c -
export ANDROID_AVD_HOME="$work/avds"
avd="$ANDROID_AVD_HOME/DigiEye_Voice_QA.avd"
mkdir -p "$avd" "$work/server"
cat > "$avd/config.ini" <<'AVD'
AvdId=DigiEye_Voice_QA
avd.ini.displayname=DigiEye_Voice_QA
image.sysdir.1=system-images/android-36/default/arm64-v8a/
abi.type=arm64-v8a
tag.id=default
tag.display=Default
hw.cpu.arch=arm64
hw.audioInput=yes
hw.audioOutput=yes
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.ramSize=2048
disk.dataPartition.size=4G
AVD
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-36\n' "$avd" > "$ANDROID_AVD_HOME/DigiEye_Voice_QA.ini"
# Drive the guest audio clock without opening the Mac input/output devices.
# The speaker oracle records Android output over the emulator gRPC service.
QEMU_AUDIO_DRV=none "$ANDROID_HOME/emulator/emulator" -avd DigiEye_Voice_QA -port 5586 -grpc 8566 -grpc-use-token -read-only -no-snapshot -no-window > "$cache/emulator.log" 2>&1 &
children+=("$!")
emulator_pid=$!
export ANDROID_SERIAL=emulator-5586
cp server/*.mjs server/error-details.cjs "$work/server/"
ln -s "$root/server/node_modules" "$work/server/node_modules"
export DIGIEYE_TEST_TOKEN_FILE="$work/server/.env.device"
run_id="$(date -u +%Y%m%dT%H%M%SZ)"
export DIGIEYE_TEST_EVENT_LOG="$cache/run-$run_id-events.jsonl"
export DIGIEYE_TEST_AUDIO_DIR="$cache/audio/$run_id"
if [[ "$local_audio" == true ]]; then
  "$cache/venv/bin/python" -m pip -q install --only-binary=:all: -r scripts/voice/requirements-local.txt
  "$cache/venv/bin/python" scripts/voice/local_peer.py > "$cache/backend.log" 2>&1 &
else
  node --env-file=server/.env.local --import "$root/scripts/voice/observe.mjs" "$work/server/start.mjs" > "$cache/backend.log" 2>&1 &
fi
children+=("$!")
CI=1 node node_modules/expo/bin/cli start --localhost --port 18081 > "$cache/metro.log" 2>&1 &
children+=("$!")
npm run android:prebuild > "$cache/build.log" 2>&1
(cd android && ./gradlew :app:assembleDebug :accessibility-capture:assembleDebugAndroidTest -PreactNativeArchitectures=arm64-v8a >> "$cache/build.log" 2>&1)
for ((i=0; i<120; i++)); do
  kill -0 "$emulator_pid"
  if [[ "$(adb -s "$ANDROID_SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then break; fi
  sleep 1
done
[[ "$(adb -s "$ANDROID_SERIAL" shell getprop sys.boot_completed | tr -d '\r')" == "1" ]]
# Only configure the stock sound driver inside the userdebug AVD launched above.
# Keep its original speaker. Android and the synthetic caller share the guest
# input clock, even when the host is busy or the app changes recording modes.
# adbd can restart successfully even when the host client times out waiting for
# the first transport to return. Check the replacement daemon before proceeding.
adb -s "$ANDROID_SERIAL" root || true
for ((i=0; i<40; i++)); do
  if [[ "$(adb -s "$ANDROID_SERIAL" shell id -u 2>/dev/null | tr -d '\r')" == "0" ]]; then break; fi
  sleep 1
done
[[ "$(adb -s "$ANDROID_SERIAL" shell id -u | tr -d '\r')" == "0" ]]
adb -s "$ANDROID_SERIAL" shell insmod /vendor/lib/modules/snd-aloop.ko
adb -s "$ANDROID_SERIAL" shell 'test -c /dev/snd/pcmC1D0c && test -c /dev/snd/pcmC1D1p && mv /dev/snd/pcmC0D0c /dev/snd/digieye-original-mic && ln /dev/snd/pcmC1D0c /dev/snd/pcmC0D0c'
adb -s "$ANDROID_SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$ANDROID_SERIAL" shell wm dismiss-keyguard
adb -s "$ANDROID_SERIAL" install "$cache/espeak.apk"
adb -s "$ANDROID_SERIAL" shell settings put secure tts_default_synth com.reecedunn.espeak
adb -s "$ANDROID_SERIAL" shell am start -n com.reecedunn.espeak/.eSpeakActivity
adb -s "$ANDROID_SERIAL" install android/app/build/outputs/apk/debug/app-debug.apk
for permission in RECORD_AUDIO READ_CONTACTS WRITE_CONTACTS; do
  adb -s "$ANDROID_SERIAL" shell pm grant com.digieye "android.permission.$permission"
done
adb -s "$ANDROID_SERIAL" install -t modules/accessibility-capture/android/build/outputs/apk/androidTest/debug/accessibility-capture-debug-androidTest.apk
runner=(am instrument -w)
if [[ -n "${DIGIEYE_NATIVE_TEST_CLASS:-}" ]]; then
  runner+=(-e class "$DIGIEYE_NATIVE_TEST_CLASS")
fi
adb -s "$ANDROID_SERIAL" shell "${runner[@]}" com.digieye.accessibility.test/androidx.test.runner.AndroidJUnitRunner > "$cache/native.log"
if ! grep -Eq '^OK \([0-9]+ tests?\)' "$cache/native.log"; then cat "$cache/native.log"; exit 1; fi
cat "$cache/native.log"
node "$work/server/device.mjs" pair "$ANDROID_SERIAL"
adb -s "$ANDROID_SERIAL" reverse tcp:8081 tcp:18081
adb -s "$ANDROID_SERIAL" reverse tcp:18081 tcp:18081
if [[ "$local_audio" == true ]]; then
  "$cache/venv/bin/python" scripts/voice/acoustic.py
  exit $?
fi
"$cache/venv/bin/python" scripts/voice/acoustic.py --fixture
report="$cache/run-$run_id.json"
result=0
"$cache/venv/bin/python" scripts/voice/journeys.py --serial "$ANDROID_SERIAL" --report "$report" "$@" || result=$?
if [[ -f "$report" ]]; then cp "$report" "$cache/latest.json"; fi
if [[ -f "$work/server/provider-events.jsonl" ]]; then cp "$work/server/provider-events.jsonl" "$cache/run-$run_id-providers.jsonl"; fi
exit "$result"
