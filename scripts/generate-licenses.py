#!/usr/bin/env python3
"""Regenerate app/src/main/assets/licenses.json.

Sources:
  * Gradle's resolved dependency inventory (host and every addon's
    `releaseRuntimeClasspath`), with licenses read from cached POMs
  * `cargo metadata` for the Rust daemon and utilities (normal deps only)
  * licenses/native.json for prebuilt C libraries that have no package manager

Run it through:
    ./gradlew :app:generateLicenses
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE_REPORT = ROOT / "app/build/reports/licenses/licenses.json"
NATIVE_MANIFEST = ROOT / "licenses/native.json"
CARGO_MANIFEST = ROOT / "native/Cargo.toml"
OUTPUT = ROOT / "app/src/main/assets/licenses.json"
GRADLE_CACHE = (
    Path(os.environ.get("GRADLE_USER_HOME", "~/.gradle")).expanduser()
    / "caches/modules-2/files-2.1"
)

# POMs are inconsistent: normalise the common spellings to SPDX names.
LICENSE_ALIASES = {
    "the apache software license, version 2.0": "Apache-2.0",
    "the apache license, version 2.0": "Apache-2.0",
    "apache license, version 2.0": "Apache-2.0",
    "apache software license, version 2.0": "Apache-2.0",
    "apache 2.0": "Apache-2.0",
    "apache-2.0": "Apache-2.0",
    "mit": "MIT",
    "mit license": "MIT",
    "the mit license": "MIT",
    "lgpl v2.1": "LGPL-2.1-only",
    "eclipse public license version 2.0": "EPL-2.0",
    "eclipse public license - v 2.0": "EPL-2.0",
    "eclipse public license 2.0": "EPL-2.0",
    "cc0 1.0 universal": "CC0-1.0",
    "cc0 1.0": "CC0-1.0",
    "cc0": "CC0-1.0",
    "bsd-3-clause": "BSD-3-Clause",
    "bsd 3-clause": "BSD-3-Clause",
    "bsd-2-clause": "BSD-2-Clause",
    "bsd 2-clause": "BSD-2-Clause",
    "revised bsd": "BSD-3-Clause",
}

# Artifacts whose POM does not describe the actual distribution license (or is
# absent, for JitPack artifacts). The tuple is (license, project URL).
OVERRIDES = {
    "com.termux.termux-app:terminal-emulator": (
        "GPL-3.0-only",
        "https://github.com/termux/termux-app",
    ),
    "com.termux.termux-app:terminal-view": (
        "GPL-3.0-only",
        "https://github.com/termux/termux-app",
    ),
    "io.github.Rosemoe.sora-editor:editor": (
        "LGPL-2.1-or-later",
        "https://github.com/Rosemoe/sora-editor/tree/0.23.5",
    ),
    "io.github.Rosemoe.sora-editor:language-textmate": (
        "LGPL-2.1-or-later",
        "https://github.com/Rosemoe/sora-editor/tree/0.23.5",
    ),
    "org.jruby.jcodings:jcodings": (
        "MIT",
        "https://github.com/jruby/jcodings",
    ),
    "org.jruby.joni:joni": (
        "MIT",
        "https://github.com/jruby/joni",
    ),
    "com.github.mwiede:jsch": (
        "BSD-3-Clause / ISC",
        "https://github.com/mwiede/jsch",
    ),
    "net.i2p.crypto:eddsa": (
        "CC0-1.0",
        "https://github.com/str4d/ed25519-java",
    ),
    "org.lsposed.hiddenapibypass:hiddenapibypass": (
        "Apache-2.0",
        "https://github.com/LSPosed/AndroidHiddenApiBypass",
    ),
    "com.google.guava:listenablefuture": (
        "Apache-2.0",
        "https://github.com/google/guava",
    ),
    "com.google.protobuf:protobuf-javalite": (
        "BSD-3-Clause",
        "https://github.com/protocolbuffers/protobuf",
    ),
    "commons-io:commons-io": (
        "Apache-2.0",
        "https://commons.apache.org/proper/commons-io/",
    ),
    "commons-net:commons-net": (
        "Apache-2.0",
        "https://commons.apache.org/proper/commons-net/",
    ),
    "org.snakeyaml:snakeyaml-engine": (
        "Apache-2.0",
        "https://bitbucket.org/snakeyaml/snakeyaml-engine",
    ),
    "com.google.code.gson:gson": (
        "Apache-2.0",
        "https://github.com/google/gson",
    ),
    "com.google.errorprone:error_prone_annotations": (
        "Apache-2.0",
        "https://github.com/google/error-prone",
    ),
}

# Fallbacks for modules whose metadata has no POM license in the local cache.
GROUP_FALLBACKS = {
    "androidx": ("Apache-2.0", "https://developer.android.com/jetpack/androidx"),
    "org.jetbrains.kotlin": ("Apache-2.0", "https://kotlinlang.org"),
    "org.jetbrains.kotlinx": ("Apache-2.0", "https://github.com/Kotlin"),
    "org.jspecify": ("Apache-2.0", "https://jspecify.dev"),
}


def normalize_license(value: str | None) -> str:
    if not value:
        return "Unknown"
    value = value.strip()
    lower = value.lower()
    if lower in LICENSE_ALIASES:
        return LICENSE_ALIASES[lower]
    if lower.startswith("revised bsd"):
        return "BSD-3-Clause"
    return value


def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def pom_metadata(
    group: str,
    artifact: str,
    version: str,
    seen: set[tuple[str, str, str]] | None = None,
) -> tuple[str | None, str | None]:
    """Read the license and project URL from a cached Maven POM.

    Resolves <parent> POMs as Maven does (listenablefuture and protobuf-javalite
    declare their license on the parent).
    """
    key = (group, artifact, version)
    if seen is None:
        seen = set()
    if key in seen:
        return None, None
    seen.add(key)
    module_dir = GRADLE_CACHE / group / artifact / version
    for pom in sorted(module_dir.glob("*/*.pom")):
        try:
            root = ET.parse(pom).getroot()
        except (ET.ParseError, OSError):
            continue
        licenses: list[str] = []
        project_url: str | None = None
        parent: tuple[str, str, str] | None = None
        for child in root:
            name = local_name(child.tag)
            text = (child.text or "").strip()
            if name == "url" and text and project_url is None:
                project_url = text
            elif name == "parent":
                values = {
                    local_name(field.tag): (field.text or "").strip()
                    for field in child
                }
                if all(values.get(field) for field in ("groupId", "artifactId", "version")):
                    parent = (
                        values["groupId"],
                        values["artifactId"],
                        values["version"],
                    )
            elif name == "licenses":
                for license_node in child:
                    if local_name(license_node.tag) != "license":
                        continue
                    license_name = None
                    for field in license_node:
                        if local_name(field.tag) == "name":
                            license_name = (field.text or "").strip()
                            break
                    if license_name:
                        licenses.append(license_name)
        if licenses:
            return " / ".join(dict.fromkeys(licenses)), project_url
        if parent is not None:
            parent_license, parent_url = pom_metadata(*parent, seen)
            if parent_license:
                return parent_license, project_url or parent_url
    return None, None


def group_fallback(group: str) -> tuple[str | None, str | None]:
    for prefix, (license_name, url) in GROUP_FALLBACKS.items():
        if group == prefix or group.startswith(f"{prefix}."):
            return license_name, url
    return None, None


def gradle_components() -> list[dict]:
    if not GRADLE_REPORT.is_file():
        raise SystemExit(
            f"missing {GRADLE_REPORT}; run ./gradlew :app:generateLicenseReport first"
        )
    report = json.loads(GRADLE_REPORT.read_text())
    result: list[dict] = []
    for item in report.get("dependencies", []):
        name = item.get("moduleName") or ""
        if not name:
            continue
        version = item.get("moduleVersion")
        override = OVERRIDES.get(name)
        if override is not None:
            license_name, url = override
        else:
            group, _, artifact = name.partition(":")
            pom_license, pom_url = (
                pom_metadata(group, artifact, version)
                if group and artifact and version
                else (None, None)
            )
            license_name = normalize_license(pom_license)
            url = pom_url
            if license_name == "Unknown":
                fallback_license, fallback_url = group_fallback(group)
                if fallback_license:
                    license_name = fallback_license
                    url = url or fallback_url
        if license_name == "Unknown":
            raise SystemExit(f"no license found for Gradle dependency {name}:{version}")
        result.append(
            {
                "group": "Android / JVM",
                "name": name,
                "version": version,
                "license": license_name,
                "url": url,
            }
        )
    return result


def cargo_metadata() -> dict:
    command = [
        "cargo",
        "metadata",
        "--manifest-path",
        str(CARGO_MANIFEST),
        "--format-version",
        "1",
        "--locked",
        "--filter-platform",
        "aarch64-linux-android",
    ]
    try:
        return json.loads(
            subprocess.check_output([*command, "--offline"], stderr=subprocess.DEVNULL)
        )
    except (subprocess.CalledProcessError, FileNotFoundError):
        pass
    try:
        return json.loads(subprocess.check_output(command, stderr=subprocess.DEVNULL))
    except (subprocess.CalledProcessError, FileNotFoundError) as error:
        raise SystemExit(f"cargo metadata failed: {error}")


def rust_components() -> list[dict]:
    metadata = cargo_metadata()
    packages = {package["id"]: package for package in metadata["packages"]}
    nodes = {node["id"]: node for node in metadata["resolve"]["nodes"]}
    roots = [pid for pid, package in packages.items() if package.get("source") is None]

    # Follow only normal dependencies: build tools (prost-build, syn, ...) are
    # not distributed in the APK and would drown the list.
    used: set[str] = set()
    pending = list(roots)
    while pending:
        current = pending.pop()
        if current in used:
            continue
        used.add(current)
        for dependency in nodes.get(current, {}).get("deps", []):
            kinds = dependency.get("dep_kinds", [])
            if any(kind.get("kind") is None for kind in kinds):
                pending.append(dependency["pkg"])

    result: list[dict] = []
    for package_id in used:
        package = packages[package_id]
        if package.get("source") is None:
            continue
        name = package.get("name") or ""
        if not name:
            continue
        url = (
            package.get("repository")
            or package.get("homepage")
            or f"https://crates.io/crates/{name}"
        )
        result.append(
            {
                "group": "Rust",
                "name": name,
                "version": package.get("version"),
                "license": normalize_license(package.get("license")),
                "url": url,
            }
        )
    return result


def native_components() -> list[dict]:
    entries = json.loads(NATIVE_MANIFEST.read_text())
    return [
        {
            "group": entry.get("group", "Native"),
            "name": entry["name"],
            "version": entry.get("version"),
            "license": entry.get("license", "Unknown"),
            "url": entry.get("url"),
        }
        for entry in entries
    ]


def main() -> None:
    group_order = {"Android / JVM": 0, "Rust": 1, "Bundled web": 2, "Native": 3}
    components = gradle_components() + rust_components() + native_components()
    unique: dict[tuple, dict] = {}
    for component in components:
        key = (
            component["group"],
            component["name"],
            component.get("version") or "",
            component["license"],
        )
        unique.setdefault(key, component)
    ordered = sorted(
        unique.values(),
        key=lambda item: (
            group_order.get(item["group"], 99),
            item["name"].lower(),
            item.get("version") or "",
        ),
    )
    if any(item["license"] == "Unknown" for item in ordered):
        missing = [item["name"] for item in ordered if item["license"] == "Unknown"]
        raise SystemExit(f"components without a license: {', '.join(missing)}")
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(
        json.dumps({"components": ordered}, ensure_ascii=False, indent=2) + "\n"
    )
    counts = {group: 0 for group in group_order}
    for component in ordered:
        counts[component["group"]] = counts.get(component["group"], 0) + 1
    print(f"wrote {OUTPUT.relative_to(ROOT)}: {len(ordered)} components {counts}")


if __name__ == "__main__":
    main()
