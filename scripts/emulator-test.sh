#!/usr/bin/env bash
# One-shot emulator test: boot an x86_64 AVD, build the x86_64 debug APK,
# install it, and launch MainActivity.
#
# Usage: scripts/emulator-test.sh [gradle args...]
# Env: AVD (default filemanager-api37), ABI (x86_64), NO_WINDOW=1,
#      NO_BUILD=1, SKIP_NATIVE=1, SKIP_DEVTOOLS=1
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/.local/share/android}}"
ADB="$SDK/platform-tools/adb"
EMULATOR="$SDK/emulator/emulator"
AVD="${AVD:-filemanager-api37}"
ABI="${ABI:-x86_64}"
APP_ID="io.furryr.file"
LOG="${TMPDIR:-/tmp}/emulator-${AVD}.log"

if [[ ! -x "$ADB" || ! -x "$EMULATOR" ]]; then
    echo "Android SDK not found at $SDK (set ANDROID_HOME)" >&2
    exit 1
fi

# Reuse a running emulator, otherwise boot the AVD.
SERIAL="$("$ADB" devices | awk '$2 == "device" && $1 ~ /^emulator-/ { print $1; exit }')"
fresh_boot=0
if [[ -z "$SERIAL" ]]; then
    fresh_boot=1
    args=(-avd "$AVD" -no-audio -no-boot-anim -no-snapshot-save -gpu "${GPU:-swiftshader_indirect}")
    if [[ "${NO_WINDOW:-0}" == 1 || ( -z "${DISPLAY:-}" && -z "${WAYLAND_DISPLAY:-}" ) ]]; then
        args+=(-no-window)
    fi
    echo "==> Booting $AVD (log: $LOG)"
    nohup "$EMULATOR" "${args[@]}" >"$LOG" 2>&1 &
    for _ in $(seq 1 60); do
        SERIAL="$("$ADB" devices | awk '$2 == "device" && $1 ~ /^emulator-/ { print $1; exit }')"
        [[ -n "$SERIAL" ]] && break
        sleep 2
    done
    if [[ -z "$SERIAL" ]]; then
        echo "emulator did not appear; see $LOG" >&2
        tail -20 "$LOG" >&2
        exit 1
    fi
fi

echo "==> Waiting for $SERIAL to finish booting"
deadline=$((SECONDS + 180))
until [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
    if (( SECONDS >= deadline )); then
        echo "boot timed out on $SERIAL" >&2
        exit 1
    fi
    sleep 2
done

# google_apis images are userdebug, so root adbd and /system/xbin/su work.
if [[ "$fresh_boot" == 1 ]]; then
    "$ADB" -s "$SERIAL" root >/dev/null 2>&1 || true
    sleep 1
    "$ADB" -s "$SERIAL" wait-for-device
fi

if [[ "${NO_BUILD:-0}" != 1 ]]; then
    gradle_args=(:app:assembleDebug "-Pabi=$ABI")
    [[ "${SKIP_NATIVE:-0}" == 1 ]] && gradle_args+=(-PskipNativeBuild=true)
    [[ "${SKIP_DEVTOOLS:-0}" == 1 ]] && gradle_args+=(-PskipDevToolsBuild=true)
    echo "==> Building debug APK ($ABI)"
    ./gradlew "${gradle_args[@]}" "$@"
fi

APK="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$APK" ]]; then
    echo "missing $APK (run without NO_BUILD=1)" >&2
    exit 1
fi

echo "==> Installing $APK on $SERIAL"
"$ADB" -s "$SERIAL" install -r -d "$APK" >/dev/null

echo "==> Launching $APP_ID"
"$ADB" -s "$SERIAL" logcat -c
"$ADB" -s "$SERIAL" shell am start -S -W -n "$APP_ID/.MainActivity" >/dev/null
sleep 1
echo "app pid: $("$ADB" -s "$SERIAL" shell pidof "$APP_ID" 2>/dev/null | tr -d '\r')"
echo "logcat:  $ADB -s $SERIAL logcat"
