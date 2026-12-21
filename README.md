# Sui

A rootless, open source audio recorder and player for Android. Sui captures through Oboe, cleans
the signal in a native C++ chain at 48 kHz mono with 480 sample frames, and encodes with libopus.
The chain runs WebRTC HPF and AEC3, RNNoise, a VAD gate and WebRTC AGC2. Users can control AGC
target, VAD threshold, Opus bitrate, application mode and input routing.

Status: 0.2.3 in progress (version still 0.2.2 until release). Version 0.1.0 had a recorder,
library and player. Version 0.2.0 moved to WebRTC Audio Processing, a native Oboe and opusfile
playback engine, a Room library, input routing and offline reprocessing. Version 0.2.1 fixed review
issues. Version 0.2.2 fixes a microphone gain regression from 0.2.0. Version 0.2.3 fixes the next
review and security checklist items. See [PROGRESS.md](PROGRESS.md).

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

## Permissions and privileges

Sui runs fully rootless with `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, a microphone foreground service,
notifications and an optional runtime `BLUETOOTH_CONNECT` request when the Bluetooth input is picked.
No network permission is declared. The earlier Shizuku mode was removed in 0.2.3 because it did not
perform any privileged operation.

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

Takes are written to the app's private files folder (`files/Sui` inside the app sandbox). No
storage permission is needed, and other apps cannot read the folder. Library indexes that folder
in place and rejects symlinks or paths outside it. Share sends a copy through a `FileProvider`
URI. Export writes a copy through the Storage Access Framework. Bookmarks and DSP tags live in
Room, keyed by path.

## Known limits

- Playback supports `.opus` and 48 kHz WAV. Other WAV rates are refused.
- Offline rerender accepts 48 kHz WAV or Ogg/Opus input.
- The AB loop stops decoding at B and wraps when the played position reaches B, so the error is
  bounded by the audio output buffer latency rather than the full playback ring.
- Waveform peaks are built during capture and stored with the take.
- Input routing uses a real `AudioDeviceInfo` endpoint. If the selected device is absent, capture
  falls back to the platform default microphone.
- System audio loopback is not implemented. It needs `MediaProjection` and Android 10+'s
  `AudioPlaybackCapture` path, not the Oboe microphone input path.

## Third party licenses

Sui is MIT licensed. Bundled dependencies keep their own terms: Oboe (Apache 2.0), libopus
(BSD 3 Clause), RNNoise (BSD 3 Clause), WebRTC Audio Processing (BSD 3 Clause), libogg and
opusfile (BSD 3 Clause), Sonic (Apache 2.0) and abseil cpp (Apache 2.0).
