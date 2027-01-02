# File

English | [简体中文](README.zh-CN.md)

**A privacy-first power-user file manager for Android.** Kotlin + Jetpack Compose UI, a Rust native daemon, signed addons, and no ads, tracking, or bundled API keys.

[![GitHub Release](https://img.shields.io/github/v/release/FurryR/file-manager?display_name=tag&logo=github)](https://github.com/FurryR/file-manager/releases/latest)
[![Build APKs](https://github.com/FurryR/file-manager/actions/workflows/build-apk.yml/badge.svg)](https://github.com/FurryR/file-manager/actions/workflows/build-apk.yml)
[![License: GPL-3.0-only](https://img.shields.io/badge/license-GPL--3.0--only-blue.svg)](LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#faq)
[![Add to Obtainium](https://img.shields.io/badge/Add%20to-Obtainium-3DDC84?logo=android&logoColor=white)](obtainium://add/https://github.com/FurryR/file-manager)

File is a file manager, archive editor, remote client, terminal, and Linux container host in one tabbed app. Use it as a clean everyday file manager, or turn on the optional addons for root access, SFTP/SSH, archives, a browser, an editor, a terminal, and an AI agent.

## Install

| Source | Best for | Notes |
| --- | --- | --- |
| **Obtainium** | Latest GitHub release with automatic updates | Tracks `v*` tags and picks the APK you choose |
| **GitHub Releases** | Direct download | Per-ABI APKs and a universal APK |
| **F-Droid** | F-Droid builds | Submission is in progress; metadata and screenshots are prepared in [`fdroid/`](fdroid/) and [`fastlane/`](fastlane/) |

### Obtainium

Tap the badge above on a device with Obtainium installed, or open Obtainium, tap **Add App**, and paste:

```text
https://github.com/FurryR/file-manager
```

Use **GitHub Releases** as the source. The release assets contain `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`, and `universal` APKs. Most modern phones should use `arm64-v8a`; the universal APK works on any supported ABI.

### GitHub Releases

Download the latest APK from [Releases](https://github.com/FurryR/file-manager/releases/latest). Release APKs require Android 8.0 (API 26) or newer.

> **Signing note:** F-Droid signs its own builds, while GitHub Releases are signed by the project release key. If you switch between F-Droid and GitHub/Obtainium, uninstall the old package first and reinstall. Android cannot update across different signing keys.

### Storage access

Local storage comes from the Local addon. Without root or Shizuku, open a local folder and use **Allow storage access** to grant Android storage access. Returning from the permission screen retries the folder. Protected system folders may still require root or Shizuku.

## Screenshots

<table>
<tr>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="260" alt="Tabbed file browser"></td>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="260" alt="Archive browsing"></td>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="260" alt="Image viewer"></td>
</tr>
<tr>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="260" alt="Syntax-highlighted editor"></td>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="260" alt="Terminal"></td>
<td><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="260" alt="Addon manager"></td>
</tr>
</table>

## Why File

- **One tabbed workspace.** Tabs keep their own history and renderer state, so switching tabs does not reload a folder, web page, image, or editor.
- **Real archive support.** Browse and extract ZIP, 7z, TAR, gzip, bzip2, and xz archives. Create and edit ZIP, 7z, and TAR archives with compression levels, algorithms, and optional passwords for ZIP/7z. Seekable sources are read in place instead of copied first.
- **Everything is optional.** Root/Shizuku, containers, terminal, browser, AI agent, and the daemon are addons. Disable what you do not need. The app still works as a normal file manager without root.
- **Local-first privacy.** No ads, no telemetry, no bundled API keys. Network requests only go to locations and providers you configure.
- **Built for power users.** Linux containers with a nested Wayland desktop and PulseAudio, shell utilities for `run0`/`here`, SFTP/SSH with keys and host verification, APK inspection, and an OpenAI-compatible AI agent with MCP support.

## Features

### Files and locations

- Local storage, SAF trees, FTP, SFTP, SSH, AList, and HTTP(S) locations.
- Multi-tab browsing with independent back/forward history.
- Multi-select copy, move, rename, delete, properties, permission editing, search, filter, bookmarks, and recent locations.
- Open with other apps and share files through Android's `content://` document provider.
- Root or Shizuku access for protected directories when available.

### Archives

Long-press files or a selection and choose **Compress** to pick the archive name, format, and options. Confirming enters copy mode; pasting into a destination folder creates the archive there. ZIP and 7z support compression levels, algorithms, and optional passwords. TAR stores files without compression or encryption. Open a writable archive to paste files, create folders, rename or delete entries, and save edits. APK views stay read-only.

The archive addon reads seekable sources in place. It stages a sequential stream in the app cache when random access is unavailable. A compressed member decodes up to the requested range and caches its prefix until close. Seeking forward in a solid block may also require decoding earlier entries.

### Editor, images, and browser

- Text editor with syntax highlighting and language server support.
- Image viewer with zoom, pan, and rotation.
- HTML and web page rendering with ad blocking, userscripts, site data controls, and a download manager.
- Chrome DevTools tab for WebView debugging.
- APK details, installer, and installed-application browser.

### Power tools

- **Containers:** chroot/proot Linux containers with PulseAudio and a nested Wayland compositor.
- **Terminal:** interactive terminal sessions with extra keys, touch controls, and path drop support. The hub addon connects `run0` and `agent` CLI clients.
- **FTP server:** share a chosen folder over an anonymous read-write FTP server.
- **AI agent:** connect to an OpenAI-compatible provider with configurable tools, approval rules, sessions, and MCP servers.
- **Shell utilities:** `run0`, `here`, and Termux-style clipboard/open integration.

## Addons

All features ship as signed addon APKs that are extracted and loaded on demand. Built-in addons include:

`AI agent` · `APK packages` · `Archives` · `Browser` · `Containers` · `Daemon` · `Editor` · `Folder` · `FTP server` · `Terminal services` · `Images` · `Local` · `Audio host` · `Remote file servers` · `Storage Access Framework` · `Terminal` · `Shell utilities` · `Wayland display`

Third-party addons can be imported as APKs signed with their own key; they do not need the host's signing key. The loader requires a valid APK v2/v3 integrity signature, including for built-in addons.

## Under the hood

- **Kotlin + Jetpack Compose** UI over a pure Kotlin VFS core.
- **Rust native daemon** with multi-client UDS transport, Ed25519 authentication, a central child reaper, and cgroup process-tree containment.
- **7-Zip via JNI** for archive creation and editing; archive views never need a synthetic zip scheme.
- **Nested toolchains:** native Wayland compositor, embedded PulseAudio host, `proot`, ad-block engine, and shell utilities are cross-compiled for Android.
- **Four ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. Release packaging builds per-ABI APKs and a universal APK; CI merges and verifies them.
- **F-Droid ready:** submission notes and draft metadata live under [`fdroid/`](fdroid/), with fastlane store text, graphics, and screenshots under [`fastlane/`](fastlane/).

## Privacy

- No ads and no tracking.
- No telemetry and no bundled provider credentials.
- Container root filesystems are downloaded only when you explicitly create a container.
- AI requests go only to the OpenAI-compatible provider you configure.
- Root and Shizuku are optional; without them the app works as a normal file manager.

## FAQ

**Do I need root or Shizuku?** No. They are optional for protected system directories and some tools.

**Why target SDK 28?** The app needs the legacy storage model for full-disk file management and root/container features. It supports Android 8.0 (API 26) and newer.

**Does the AI agent need an account?** No account is built in. Configure any OpenAI-compatible endpoint; the app ships no API keys.

**Will an F-Droid build update a GitHub Release build?** No. F-Droid signs its own APKs. Uninstall before switching sources.

## Build

Requirements:

- JDK 17
- Android SDK 35
- NDK 30.0.16248370
- Rust nightly; `rust-toolchain.toml` pins the toolchain and components
- Node.js/npm for the pinned DevTools frontend
- meson, ninja, cmake, pkg-config, m4, bison, gettext, gawk, patch, and a host C toolchain for native builds

```bash
# Release: universal APK with all four ABIs.
./gradlew assembleRelease

# Debug: arm64-v8a only by default, so the edit/run loop stays fast.
./gradlew assembleDebug
./gradlew assembleDebug -Pabi=x86_64        # emulator or another device
./gradlew assembleDebug -Pabi=universal     # every ABI
```

`native/build-7zip.sh` downloads the official 7-Zip 26.06 source release and verifies its SHA-256. For local development where GitHub is slow, use `GH_PROXY=https://gh-proxy.com/ ./gradlew assembleDebug`. Leave `GH_PROXY` unset in CI. To build only the archive library, run `NATIVE_OWNERS=archive bash scripts/build-native.sh arm64-v8a`.

A release build runs the native build first. To reuse already staged `app/src/main/jniLibs` and `assets`:

```bash
./gradlew assembleRelease -PskipNativeBuild -PskipDevToolsBuild
```

`-PskipPostprocess` stops the local Zopfli/zipalign/apksigner step. F-Droid uses it because the build server signs the APK itself:

```bash
./gradlew assembleRelease -PskipPostprocess
```

Release builds contain `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. Debug builds compile only the selected ABI (`arm64-v8a` unless `-Pabi` is given). Missing Rust targets are installed on demand for the ABI being built; F-Droid's `prebuild` installs all four because its release build needs them.

The flake at `flake.nix` provides the complete development environment on NixOS (`nix develop`). F-Droid itself builds on Debian with the metadata in `fdroid/`; it does not use Nix.

### Addon signing

Build an addon with `./gradlew :addons:<name>:packageAddon`. The output is `addons/<name>/build/outputs/addon/addon.apk`; the host stages these signed APKs under `assets/addons`. The loader requires a valid APK v2/v3 integrity signature, including for built-in addons. Third-party authors can sign with their own certificate; addons do not need the host's signing key.

The bundled index records each APK's digest. Unchanged installed payloads are reused without copying or updating the catalog; enabled packages are verified once when loaded. Only installation, selection, and enablement are persisted. Startup progress and failures stay in memory and logs, so a failed launch does not quarantine plugins on the next launch. Private services receive the live package snapshot from the host instead of reading a persisted startup record.

For distribution, configure a release key in the root `keystore.properties` with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`, or set `ANDROID_KEYSTORE`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. The properties file takes precedence over the environment. Relative keystore paths resolve from the project root. Keep credentials out of version control. An incomplete custom configuration fails the build.

Without custom signing configuration, AGP creates and uses its default debug keystore. Use that key only for local development and sideloading, not formal releases. `-PskipPostprocess` skips host signing but still signs the embedded addons. Run `./gradlew verifyAddonPackaging` to check addon integrity and the staged index, including the producer/consumer fixtures.

### Addon data migrations

Host and addon data use the shared executor in `:addon-api`. An addon declares `override val migrations: List<DataMigration>` on its `Addon` entry; each `DataMigration(version = 1) { context -> ... }` converts that owner's data before `register()` opens stores. Versions are positive and strictly increasing, independent of APK `versionCode`; keep published steps unchanged and append new ones. No Manifest `schema` field is needed. Backup format versions are separate.

Migration discovery must not open stores. Steps run on an IO dispatcher and must handle absent data and retries after partial failure. Each successful step is checkpointed durably; an unfinished step prevents older code from opening the data. Missing history starts at baseline 0, including existing installations. Pending migrations require a process restart instead of a live addon reload. Changing APKs does not roll data back.

## F-Droid

Submission notes and the `fdroiddata` metadata draft live in [`fdroid/`](fdroid/). Store text, icon, feature graphic, changelogs, and phone screenshots are under [`fastlane/metadata/android/`](fastlane/metadata/android/).

## License

GPL-3.0-only. Third-party licenses are listed in `licenses/native.json`, `app/src/main/assets/licenses.json`, and `app/src/main/assets/native-licenses/`.
