# HeliBoard FA

A personal fork of [HeliBoard](https://github.com/HeliBorg/HeliBoard) with
built-in offline voice typing powered by [tinyasr](https://github.com/dkaraush/tinyasr).

## What is different from upstream HeliBoard

- **Persian + English by default.** On a fresh install only Persian (`fa`,
  selected first) and English (`en-US`) are enabled as writing languages, and
  the language-switch key is shown. Other languages can still be enabled in
  *Settings → Languages & Layouts*.
- **Microphone key in the main keyboard.** A dedicated voice key sits in the
  bottom row (next to the space bar), not in the toolbar. The toolbar no
  longer contains a voice key by default.
- **Built-in offline dictation.** Tapping the microphone starts tinyasr
  recognition on-device with the `en-fa` model (~35 MB) bundled in the APK.
  The recognition language follows the current layout: Persian layout →
  Persian dictation, English layout → English dictation. Live partial text is
  shown as composing text; tap the microphone again to finish.
- **No internet.** The app does not request the `INTERNET` permission. The
  only added permission is `RECORD_AUDIO`.
- **Side-by-side install.** Application id `ir.rashad.heliboardfa`, app name
  "HeliBoard FA", arm64-v8a only.

## How it is built

This repository contains only the delta (overlay files + an exact-match patch
script + the GitHub Actions workflow). The workflow:

1. Clones HeliBoard and tinyasr at pinned commits.
2. Builds tinyasr as an arm64 static library with its C API.
3. Copies the overlay (voice dictation code, JNI bridge, functional layouts),
   the `en-fa` model and Silero VAD into the HeliBoard tree.
4. Applies `tools/apply_patch.py` (fails loudly if upstream drifted).
5. Builds `assembleDebug` (debug-signed, minified) and verifies the APK has
   the microphone permission and no internet permission.

Run it from the Actions tab, or push a `v*` tag to also publish a release
with `HeliBoardFA.apk` attached.

## Install

1. Download `HeliBoardFA.apk` from the release (or the workflow artifact).
2. Install it (allow installs from your browser/files app if asked).
3. Android Settings → System → Languages & input → On-screen keyboard →
   enable **HeliBoard FA** and select it as the current keyboard.
4. Tap the microphone key in the bottom row, allow microphone access, speak,
   and tap it again to finish.

## License

GPL-3.0, like HeliBoard and tinyasr (including its model files). Silero VAD
is MIT. Full source of the fork is this repository plus the pinned upstream
commits named in `.github/workflows/build.yml`.
