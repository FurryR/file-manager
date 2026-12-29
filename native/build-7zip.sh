#!/usr/bin/env bash
# Use the official 7-Zip release. For local builds behind a mirror, set
# GH_PROXY=https://gh-proxy.com/ just as for build-libsepol.sh.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cache="$root/cache/file-manager"
src="$root/cache/native/7zip-26.06"
tarball=7z2606-src.tar.xz
digest=a4e374c8f864f51df48c2cfd0e1413ec3b2ea030deae852d6a655402ebb61ac4
mkdir -p "$cache" "$src" "$root/app/src/main/assets/native-licenses"
if [[ ! -f "$cache/$tarball" ]]; then
    url="https://github.com/ip7z/7zip/releases/download/26.06/$tarball"
    if [[ -n "${GH_PROXY-}" ]]; then url="${GH_PROXY%/}/$url"; fi
    curl -fL --retry 3 --connect-timeout 20 --max-time 600 "$url" -o "$cache/$tarball.part"
    echo "$digest  $cache/$tarball.part" | sha256sum -c -
    mv "$cache/$tarball.part" "$cache/$tarball"
fi
echo "$digest  $cache/$tarball" | sha256sum -c -
if [[ ! -f "$src/.extracted" ]]; then
    tar -xf "$cache/$tarball" -C "$src"
    touch "$src/.extracted"
fi
cp "$src/DOC/License.txt" "$root/app/src/main/assets/native-licenses/LICENSE-7zip"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/.local/share/android}}"
ndk="${ANDROID_NDK_HOME:-}"
if [[ -z "$ndk" ]]; then
    ndk="$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
fi
bin="$ndk/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64/bin"
for abi in "$@"; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android ;;
        armeabi-v7a) triple=armv7a-linux-androideabi ;;
        x86) triple=i686-linux-android ;;
        x86_64) triple=x86_64-linux-android ;;
        *) echo "Unsupported ABI: $abi" >&2; exit 1 ;;
    esac
    out="$root/native/build/owners/archive/$abi"
    obj="$src/out/$abi"
    mkdir -p "$out" "$obj"
    make -s -j"${JOBS:-$(getconf _NPROCESSORS_ONLN)}" -C "$src/CPP/7zip/Bundles/Format7zF" \
        -f "$root/native/7zip/archive.mk" O="$obj" PROG=libsevenzip \
        CC="$bin/${triple}26-clang" CXX="$bin/${triple}26-clang++" \
        LIB2='-static-libstdc++ -ldl -Wl,-z,defs,-z,max-page-size=16384,--gc-sections,--icf=all' all
    cp "$obj/libsevenzip.so" "$out/"
done
