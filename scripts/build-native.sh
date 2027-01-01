#!/usr/bin/env bash
# Build every native artifact the APK packages.
#
# Debug builds pass their single ABI (arm64-v8a by default); release builds
# pass all four. Every artifact lands in native/build/owners/<owner>/<abi> and
# each plugin stages its own directory; the ad-block engine belongs to the
# browser plugin.
#
# Usage: bash scripts/build-native.sh [abi ...]
#   abi: arm64-v8a, armeabi-v7a, x86, x86_64
#
# NATIVE_OWNERS=daemon,wayland builds only those owners (and their
# prerequisites); the default is every owner.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

ALL_ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
if (( $# == 0 )); then
    ABIS=("${ALL_ABIS[@]}")
else
    ABIS=("$@")
fi

for abi in "${ABIS[@]}"; do
    case "$abi" in
        arm64-v8a|armeabi-v7a|x86|x86_64) ;;
        *) echo "unsupported ABI: $abi" >&2; exit 1 ;;
    esac
done

# One owner per native payload. The Rust step emits daemon, agent, utility,
# wayland and app artifacts from a single cargo run, so any of those selects it.
OWNERS="${NATIVE_OWNERS:-all}"
want() { [[ "$OWNERS" == "all" || ",$OWNERS," == *",$1,"* ]]; }
export NATIVE_OWNERS="$OWNERS"

if want daemon; then
    echo "==> [1/7] libsepol + container policy shim (${ABIS[*]})"
    for abi in "${ABIS[@]}"; do
        case "$abi" in
            arm64-v8a) native_abi=aarch64 ;;
            armeabi-v7a) native_abi=armv7 ;;
            x86) native_abi=x86 ;;
            x86_64) native_abi=x86_64 ;;
        esac
        bash native/build-libsepol.sh "$native_abi"
    done
else
    echo "==> [1/7] libsepol skipped (owner not selected)"
fi

if want wayland; then
    echo "==> [2/7] libxkbcommon (${ABIS[*]})"
    native_abis=()
    for abi in "${ABIS[@]}"; do
        case "$abi" in
            arm64-v8a) native_abis+=(aarch64) ;;
            armeabi-v7a) native_abis+=(armv7) ;;
            x86) native_abis+=(x86) ;;
            x86_64) native_abis+=(x86_64) ;;
        esac
    done
    bash native/build-xkbcommon.sh "${native_abis[@]}"

    echo "==> [3/7] xkeyboard-config data"
    bash scripts/fetch-xkbdata.sh
else
    echo "==> [2/7] libxkbcommon + xkeyboard-config skipped (owner not selected)"
fi

if want daemon || want agent || want utility || want wayland || want browser; then
    echo "==> [4/7] file daemon, compositor, ad blocker and CLI utilities"
    bash native/build-android.sh "${ABIS[@]}"
else
    echo "==> [4/7] Rust workspace skipped (owner not selected)"
fi

if want container; then
    echo "==> [5/7] proot"
    bash native/build-proot.sh "${ABIS[@]}"
else
    echo "==> [5/7] proot skipped (owner not selected)"
fi

if want pulse; then
    echo "==> [6/7] PulseAudio host"
    bash native/build-pulse.sh "${ABIS[@]}"
else
    echo "==> [6/7] PulseAudio host skipped (owner not selected)"
fi

if want archive; then
    echo "==> [7/7] 7-Zip JNI (${ABIS[*]})"
    bash native/build-7zip.sh "${ABIS[@]}"
else
    echo "==> [7/7] 7-Zip JNI skipped (owner not selected)"
fi
