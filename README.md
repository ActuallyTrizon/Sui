# Sui

A rootless, open source audio recorder and player for Android. Sui captures through Oboe, cleans
the signal in a native C++ chain at 48 kHz mono with 480 sample frames, and encodes with libopus.
The chain runs WebRTC HPF and AEC3, RNNoise, a VAD gate and WebRTC AGC2. Users can control AGC
target, VAD threshold, Opus bitrate, application mode, input routing and Base or Shizuku mode.

Status: 0.2.2. Version 0.1.0 had a recorder, library and player. Version 0.2.0 moved to WebRTC
Audio Processing, a native Oboe and opusfile playback engine, a Room library, live mode switching,
input routing and offline reprocessing. Version 0.2.1 fixed review issues. Version 0.2.2 fixes a
microphone gain regression from 0.2.0 and cleans up code and docs. See [PROGRESS.md](PROGRESS.md).

## Features

| Area | What Sui does |
| --- | --- |
| Recorder | Live visualizer, DSP toggles, pause, resume, stop and bookmarks in the notification |
| Library | Search and sort recordings with duration, format, bitrate, sample rate, DSP tags and waveforms |
| Player | Scrubbable waveform, 0.5x to 2.0x pitch preserving speed, bookmark jumps and AB loop |
| Post processing | Rerender a 48 kHz WAV or Opus take offline into a cleaned copy |
| Look and feel | Material You color, accent presets, AMOLED black, visualizer styles and naming templates |
| About | Developer profile, repository link, license and version in Settings |
| Privacy | All audio stays on device. Sui declares no network permission. |

## Base Mode and Shizuku Mode

| | Base Mode (default) | Shizuku Mode (opt in) |
| --- | --- | --- |
| Setup | Grant `RECORD_AUDIO` | Install Shizuku and grant its API permission |
| Capture | Standard Oboe input stream | Same input path with elevated process priority |
| Process priority | Normal foreground service | Elevated nice value, CPU affinity, wake lock and appops support |
| Failure behaviour | None | Binder death falls back to Base Mode without dropping the session |

Shizuku does not grant root. Android still decides what Sui can reach.

## Requirements

- JDK 17 or newer
- Android SDK with the API 37.1 platform (`platforms;android-37.1`) and build tools 36.0.0
- NDK 27 or newer and CMake 3.22.1 or newer
- A device or emulator with Android 8.0 (API 26) or newer

## Build

```bash
git clone https://github.com/ActuallyTrizon/Sui.git
cd Sui
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. CI runs on every push in
`.github/workflows/build.yml` with JDK 21, API 37.1, NDK 27 and three ABIs. It builds a signed
release APK with `assembleRelease` and uploads `sui-release-apk`.

Native libraries (`oboe`, `opus`, `rnnoise`, `webrtc audio processing`, `ogg`, `opusfile` and
`sonic`) are fetched at configure time from pinned revisions. See
`app/src/main/cpp/cmake/ThirdPartyDeps.cmake`. For an offline build, place the source trees under
`app/src/main/cpp/third_party/` with those names.

To build only the portable native DSP core on a host machine:

```bash
cmake -S app/src/main/cpp -B build/host -DSUI_HOST_BUILD=ON
cmake --build build/host
```

## Architecture

- Compose UI: Recorder, Library with player, and Settings screens.
- Kotlin core: manual dependency container, DataStore settings, Room recording index, native
  playback controller and export/share helpers.
- Native core: Oboe input callback writes to a lock free ring. A DSP thread reblocks to 480
  sample frames and runs the chain. A writer thread owns the Opus or WAV container. Playback
  decodes on its own thread, applies Sonic time stretch and feeds an 80 ms output ring.

The audio callback does no allocation, locking, JNI or disk I/O.

## Where recordings live

Takes are written to the app's external Music folder
(`Android/data/com.trizon.sui/files/Music/Sui`). No storage permission is needed. Library
indexes that folder in place. Share uses a `FileProvider` URI. Export uses the Storage Access
Framework. Bookmarks and DSP tags live in Room, keyed by path.

## Known limits

- Playback supports `.opus` and 48 kHz WAV. Other WAV rates are refused.
- Offline rerender accepts 48 kHz WAV or Ogg/Opus input.
- The AB loop checks its end point on each 480 sample chunk, so it can overshoot by up to 10 ms.
- Waveform peaks are built during capture and stored with the take.
- Input routing uses a real `AudioDeviceInfo` endpoint. If the selected device is absent, capture
  falls back to the platform default microphone.
- System audio loopback is not implemented. It needs `MediaProjection`, which the Oboe input path
  does not use.

## Third party licenses

Sui is MIT licensed. Bundled dependencies keep their own terms: Oboe (Apache 2.0), libopus
(BSD 3 Clause), RNNoise (BSD 3 Clause), WebRTC Audio Processing (BSD 3 Clause), libogg and
opusfile (BSD 3 Clause), Sonic (Apache 2.0) and abseil cpp (Apache 2.0).
