# File

Android file manager built with Kotlin, Jetpack Compose and a Rust native
daemon. Package name: `io.furryr.file`.

## Features

- Local storage, SAF trees, FTP, SFTP, SSH, AList and HTTP(S) locations.
- Tabs with independent history, archive views, text editor and HTML viewer.
- Optional root or Shizuku access for system directories.
- Optional Linux containers (chroot/proot) with Wayland and PulseAudio.
- Terminal, in-app browser, userscripts, ad blocking and a Chrome DevTools tab.
- Optional AI agent with user-configured OpenAI-compatible providers.

Local storage comes from the Local addon. Without root or Shizuku access, open
a local folder and use **Allow storage access** to grant Android storage access.
Returning from the permission screen retries the folder; protected system
folders may still require root or Shizuku.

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

## F-Droid

Submission notes and the `fdroiddata` metadata draft live in
[`fdroid/`](fdroid/). Store text, icon and changelog are under
`fastlane/metadata/android/`.

## License

GPL-3.0-only. Third-party licenses are listed in `licenses/native.json`,
`app/src/main/assets/licenses.json` and `app/src/main/assets/native-licenses/`.
