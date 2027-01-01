#!/usr/bin/env python3
"""Assemble a universal APK from signed per-ABI APKs.

Every per-ABI host APK carries the host's own native libraries plus the builtin
addon APKs for that ABI. A universal APK is the same host payload with the
native entries of every ABI and rebuilt addon packages that carry every ABI's
payload. Both the addon packages and the host are then signed with the normal
release postprocessor.

Usage: assemble-universal.py <output.apk> <abi>=<host.apk> [<abi>=<host.apk> ...]
"""

from __future__ import annotations

import io
import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POSTPROCESS = ROOT / "scripts" / "postprocess-release.py"
NATIVE_PREFIXES = ("assets/lib/", "lib/")
ADDON_PREFIX = "assets/addons/"


def die(message: str) -> None:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def is_native(name: str) -> bool:
    return name.startswith(NATIVE_PREFIXES)


def is_addon_asset(name: str) -> bool:
    return name.startswith(ADDON_PREFIX) and name.endswith(".apk.lzma2")


def xz(args: list[str], data: bytes) -> bytes:
    return subprocess.run(
        ["xz", "--format=raw", "--lzma2=dict=8MiB", *args],
        input=data,
        stdout=subprocess.PIPE,
        check=True,
    ).stdout


def decompress_lzma2(data: bytes) -> bytes:
    return xz(["-dc"], data)


def compress_lzma2(data: bytes) -> bytes:
    # Match app/build.gradle.kts stageAddons: preset=9e,dict=8MiB.
    return subprocess.run(
        ["xz", "--format=raw", "--lzma2=preset=9e,dict=8MiB", "-c"],
        input=data,
        stdout=subprocess.PIPE,
        check=True,
    ).stdout


def read_zip_bytes(data: bytes) -> dict[str, bytes]:
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        return {
            info.filename: archive.read(info.filename)
            for info in archive.infolist()
            if not info.is_dir()
        }


def write_zip(path: Path, entries: list[tuple[str, bytes]]) -> None:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as dst:
        for name, data in entries:
            dst.writestr(name, data)


def postprocess(
    source: Path,
    target: Path,
    store_all: bool,
) -> None:
    env = os.environ.copy()
    if store_all:
        env["APK_STORE_ALL"] = "1"
    else:
        env.pop("APK_STORE_ALL", None)
    subprocess.run(
        [sys.executable, str(POSTPROCESS), str(source), str(target)],
        check=True,
        env=env,
    )


def assemble_addon(
    asset_name: str,
    per_abi: list[tuple[str, bytes]],
    tmpdir: Path,
) -> bytes:
    """Merge non-native entries from the first ABI with every ABI's native files."""
    base = read_zip_bytes(per_abi[0][1])
    non_native = [(name, data) for name, data in base.items() if not is_native(name)]
    native: list[tuple[str, bytes]] = []
    seen: set[str] = set()
    for abi, data in per_abi:
        entries = read_zip_bytes(data)
        for name, payload in entries.items():
            if not is_native(name) or name in seen:
                continue
            seen.add(name)
            native.append((name, payload))
    native.sort(key=lambda item: item[0])
    merged = tmpdir / f"{Path(asset_name).name}.unsigned.apk"
    signed = tmpdir / f"{Path(asset_name).name}.signed.apk"
    write_zip(merged, non_native + native)
    postprocess(merged, signed, store_all=True)
    return compress_lzma2(signed.read_bytes())


def main() -> None:
    if len(sys.argv) < 3:
        die("usage: assemble-universal.py <output.apk> <abi>=<host.apk> [...]")
    output = Path(sys.argv[1]).resolve()
    specs: list[tuple[str, Path]] = []
    for raw in sys.argv[2:]:
        if "=" not in raw:
            die(f"invalid ABI input (expected abi=path): {raw}")
        abi, path = raw.split("=", 1)
        apk = Path(path).resolve()
        if not apk.is_file():
            die(f"missing {abi} APK: {apk}")
        specs.append((abi, apk))
    names = [abi for abi, _ in specs]
    if len(set(names)) != len(names):
        die("duplicate ABI input")
    if not specs:
        die("no ABI APKs supplied")

    host_bytes = {abi: apk.read_bytes() for abi, apk in specs}
    host_entries: dict[str, dict[str, bytes]] = {}
    for abi, data in host_bytes.items():
        host_entries[abi] = read_zip_bytes(data)

    base_abi = specs[0][0]
    addon_assets = sorted(
        name for name in host_entries[base_abi] if is_addon_asset(name)
    )
    if not addon_assets:
        die(f"{specs[0][1]} carries no addon APK assets")
    for abi, entries in host_entries.items():
        found = sorted(name for name in entries if is_addon_asset(name))
        if found != addon_assets:
            die(f"{abi} addon asset list differs from {base_abi}")

    addon_payloads: dict[str, bytes] = {}
    with tempfile.TemporaryDirectory(prefix="assemble-universal-") as tmp:
        tmpdir = Path(tmp)
        for asset_name in addon_assets:
            per_abi: list[tuple[str, bytes]] = []
            for abi, entries in host_entries.items():
                packed = decompress_lzma2(entries[asset_name])
                per_abi.append((abi, packed))
            addon_payloads[asset_name] = assemble_addon(asset_name, per_abi, tmpdir)
            print(f"assembled {asset_name} ({', '.join(name for name, _ in per_abi)})", flush=True)

        base = host_entries[base_abi]
        merged_entries: list[tuple[str, bytes]] = []
        seen: set[str] = set()
        for name, data in base.items():
            if is_addon_asset(name) or is_native(name):
                continue
            if name in seen:
                continue
            seen.add(name)
            merged_entries.append((name, data))
        # Union the host's own native libraries from every ABI APK.
        for abi, entries in host_entries.items():
            for name, data in entries.items():
                if not is_native(name) or name in seen:
                    continue
                seen.add(name)
                merged_entries.append((name, data))
        for asset_name in addon_assets:
            merged_entries.append((asset_name, addon_payloads[asset_name]))

        merged_host = tmpdir / "host.unsigned.apk"
        write_zip(merged_host, merged_entries)
        output.parent.mkdir(parents=True, exist_ok=True)
        postprocess(merged_host, output, store_all=False)
    print(f"assembled universal APK: {output}")


if __name__ == "__main__":
    main()
