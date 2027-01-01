#!/usr/bin/env bash
# Verify that every native payload is packaged in its owning addon APK.
#
# Usage: scripts/verify-packaged-natives.sh <host.apk> <abi> [<abi> ...]
#
# Addons ship as `assets/addons/<applicationId>.apk.lzma2`. Each addon keeps
# its native payload under `assets/lib/<abi>/` (the Termux library under
# `lib/<abi>/`), and the host APK itself carries no addon executable. A
# universal build stages every ABI; a `-Pabi=<abi>` build stages only that one.
set -euo pipefail

host="${1:?usage: $0 <host.apk> <abi> [<abi> ...]}"
shift
if (( $# == 0 )); then
    echo "usage: $0 <host.apk> <abi> [<abi> ...]" >&2
    exit 1
fi
[[ -f "$host" ]] || { echo "missing APK: $host" >&2; exit 1; }

abis=("$@")
expected_abis="$(printf '%s\n' "${abis[@]}" | sort -u)"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# `grep -q` exits silently, so name the entry and the container on failure.
require() {
    local listing="$1" entry="$2" where="$3"
    if ! grep -Fxq "$entry" <<< "$listing"; then
        echo "missing $entry in $where" >&2
        exit 1
    fi
}

host_listing="$(unzip -Z1 "$host")"

addon_ids=(
    agent apk archive browser container daemon editor folder ftp hub image local
    pulse remote saf terminal utility wayland
)
for id in "${addon_ids[@]}"; do
    require "$host_listing" "assets/addons/io.furryr.addon.$id.apk.lzma2" "$host"
done

# A stale src/main/jniLibs entry (or an old merge output) must never smuggle a
# plugin binary into the host APK next to the addon packages.
plugin_libs=(
    libfiledaemon.so librun0.so libhere.so libagent.so libpulsehost.so
    libwayland_compositor.so libeglshim.so libproot.so libadblock.so
    libtermux.so libsevenzip.so
)
while IFS= read -r entry; do
    [[ "$entry" == lib/*/* ]] || continue
    name="${entry##*/}"
    for lib in "${plugin_libs[@]}"; do
        if [[ "$name" == "$lib" ]]; then
            echo "host APK carries addon payload $entry in $host" >&2
            exit 1
        fi
    done
done <<< "$host_listing"

declare -A addon_listings=()
# Decompress one builtin addon APK out of the host APK and return its entries.
entries_of() {
    local id="$1" archive="$tmp/$1.apk.lzma2" plain="$tmp/$1.apk"
    if [[ -z "${addon_listings[$id]:-}" ]]; then
        unzip -p "$host" "assets/addons/io.furryr.addon.$id.apk.lzma2" > "$archive"
        if [[ ! -s "$archive" ]]; then
            echo "empty addon package assets/addons/io.furryr.addon.$id.apk.lzma2 in $host" >&2
            exit 1
        fi
        # Same raw filter settings the host staging task uses (`preset=9e`).
        xz --format=raw --lzma2=dict=8MiB -dc "$archive" > "$plain"
        addon_listings[$id]="$(unzip -Z1 "$plain")"
    fi
    printf '%s' "${addon_listings[$id]}"
}

# Check one addon's native root (`assets/lib` or `lib`) for exactly the staged
# ABIs and for each expected entry in every one of them.
expect_native() {
    local id="$1" root="$2"
    shift 2
    local listing found payload name abi
    listing="$(entries_of "$id")"
    found="$(awk -v root="$root/" 'index($0, root) == 1 {
        rest = substr($0, length(root) + 1)
        split(rest, parts, "/")
        print parts[1]
    }' <<< "$listing" | sort -u)"
    if [[ "$found" != "$expected_abis" ]]; then
        echo "addon $id in $host ships ABIs [${found//$'\n'/, }], expected [${expected_abis//$'\n'/, }]" >&2
        exit 1
    fi
    for payload in "$@"; do
        for abi in "${abis[@]}"; do
            require "$listing" "$root/$abi/$payload" "addon $id ($host)"
        done
    done
}

expect_native daemon assets/lib libfiledaemon.so
expect_native container assets/lib libproot.so
expect_native pulse assets/lib libpulsehost.so
expect_native wayland assets/lib libwayland_compositor.so libeglshim.so
expect_native utility assets/lib run0 here
expect_native agent assets/lib agent
expect_native browser assets/lib libadblock.so
expect_native archive assets/lib libsevenzip.so
# Termux is an AAR-provided jniLib inside the terminal addon, not assets/lib.
expect_native terminal lib libtermux.so

wayland_listing="$(entries_of wayland)"
for entry in assets/xkb/rules/evdev assets/xkb/rules/evdev.xml assets/xkb/symbols/us; do
    require "$wayland_listing" "$entry" "addon wayland ($host)"
done

# The daemon must carry the chroot container policy backend (`file_container`
# comes from the sepolicy shim linked into the daemon); a stale binary otherwise
# ships a terminal with no SELinux injection.
entries_of daemon > /dev/null
if ! unzip -p "$tmp/daemon.apk" "assets/lib/${abis[0]}/libfiledaemon.so" \
    | strings | grep -F 'file_container' > /dev/null; then
    echo "libfiledaemon.so in $host has no container domain policy backend" >&2
    exit 1
fi
