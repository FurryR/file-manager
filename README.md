# File

Android file manager built with Kotlin, Jetpack Compose and a Rust native
daemon. Package name: `io.furryr.file`.

## Features

- Local storage, SAF trees, FTP, SFTP, SSH, AList and HTTP(S) locations.
- Tabs with independent history, text editor, image viewer and HTML viewer.
- Browse and extract ZIP, 7z, TAR, gzip, bzip2 and xz archives, and create or edit ZIP, 7z and TAR using 7-Zip via JNI.
- Optional root or Shizuku access for system directories.
- Optional Linux containers (chroot/proot) with Wayland and PulseAudio.
- Terminal, in-app browser, userscripts, ad blocking and a Chrome DevTools tab.
- Optional AI agent with user-configured OpenAI-compatible providers.

Local storage comes from the Local addon. Without root or Shizuku access, open
a local folder and use **Allow storage access** to grant Android storage access.
Returning from the permission screen retries the folder; protected system
folders may still require root or Shizuku.

Long-press a file or selection and choose **Compress** to pick the archive
name, format and options; confirming puts the files in copy mode, and pasting
into a destination folder creates the archive there. ZIP and 7z support
compression levels, algorithms and optional passwords. TAR stores files without
compression or encryption. Open a writable archive to paste files, create
folders, rename or delete entries and save edits. APK views stay read-only.

The archive addon reads seekable sources in place. It stages a sequential stream
in the app cache when random access is unavailable. A compressed member decodes
up to the requested range and caches its prefix until close. Seeking forward in
a solid block may also require decoding earlier entries.

## Build

Requirements:

- JDK 17
- Android SDK 35
- NDK 30.0.16248370
- Rust nightly; `rust-toolchain.toml` pins the toolchain and components
- Node.js/npm for the pinned DevTools frontend
- meson, ninja, cmake, pkg-config, m4, bison, gettext, gawk, patch and a host
  C toolchain for native builds

```bash
# Release: universal APK with all four ABIs.
./gradlew assembleRelease

# Debug: arm64-v8a only by default, so the edit/run loop stays fast.
./gradlew assembleDebug
./gradlew assembleDebug -Pabi=x86_64        # emulator or another device
./gradlew assembleDebug -Pabi=universal     # every ABI
```

`native/build-7zip.sh` downloads the official 7-Zip 26.06 source release and
verifies its SHA-256. For local development where GitHub is slow, use
`GH_PROXY=https://gh-proxy.com/ ./gradlew assembleDebug`. Leave `GH_PROXY`
unset in CI. To build only the archive library, run
`NATIVE_OWNERS=archive bash scripts/build-native.sh arm64-v8a`.

A release build runs the native build first. To reuse already staged
`app/src/main/jniLibs` and `assets`:

```bash
./gradlew assembleRelease -PskipNativeBuild -PskipDevToolsBuild
```

`-PskipPostprocess` stops the local Zopfli/zipalign/apksigner step. F-Droid
uses it because the build server signs the APK itself:

```bash
./gradlew assembleRelease -PskipPostprocess
```

Release builds contain `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`.
Debug builds compile only the selected ABI (arm64-v8a unless `-Pabi` is
given). Missing Rust targets are installed on demand for the ABI being
built; F-Droid's `prebuild` installs all four because its release build
needs them.

The flake at `flake.nix` provides the complete development environment on
NixOS (`nix develop`). F-Droid itself builds on Debian with the metadata in
`fdroid/`; it does not use Nix.

### Addon signing

Build an addon with `./gradlew :addons:<name>:packageAddon`. The output is
`addons/<name>/build/outputs/addon/addon.apk`; the host stages these signed
APKs under `assets/addons`. The loader requires a valid APK v2/v3 integrity
signature, including for built-in addons. Third-party authors can sign with
their own certificate; addons do not need the host's signing key.

The bundled index records each APK's digest. Unchanged installed payloads are
reused without copying or updating the catalog; enabled packages are verified
once when loaded. Only installation, selection and enablement are persisted.
Startup progress and failures stay in memory and logs, so a failed launch does
not quarantine plugins on the next launch. Private services receive the live
package snapshot from the host instead of reading a persisted startup record.

For distribution, configure a release key in the root `keystore.properties`
with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, or set
`ANDROID_KEYSTORE`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and
`ANDROID_KEY_PASSWORD`. The properties file takes precedence over the
environment. Relative keystore paths resolve from the project root. Keep
credentials out of version control. An incomplete custom configuration fails
the build.

Without custom signing configuration, AGP creates and uses its default debug
keystore. Use that key only for local development and sideloading, not formal
releases. `-PskipPostprocess` skips host signing but still signs the embedded
addons. Run `./gradlew verifyAddonPackaging` to check addon integrity and the
staged index, including the producer/consumer fixtures.

### Addon data migrations

Host and addon data use the shared executor in `:addon-api`. An addon declares
`override val migrations: List<DataMigration>` on its `Addon` entry; each
`DataMigration(version = 1) { context -> ... }` converts that owner's data
before `register()` opens stores. Versions are positive and strictly increasing,
independent of APK `versionCode`; keep published steps unchanged and append new
ones. No Manifest `schema` field is needed. Backup format versions are separate.

Migration discovery must not open stores. Steps run on an IO dispatcher and must
handle absent data and retries after partial failure. Each successful step is
checkpointed durably; an unfinished step prevents older code from opening the
data. Missing history starts at baseline 0, including existing installations.
Pending migrations require a process restart instead of a live addon reload.
Changing APKs does not roll data back.

## F-Droid

Submission notes and the `fdroiddata` metadata draft live in
[`fdroid/`](fdroid/). Store text, icon and changelog are under
`fastlane/metadata/android/`.

## License

GPL-3.0-only. Third-party licenses are listed in `licenses/native.json`,
`app/src/main/assets/licenses.json` and `app/src/main/assets/native-licenses/`.
