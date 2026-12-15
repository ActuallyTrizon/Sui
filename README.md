# Sui

A rootless, open-source audio recorder and player for Android that replaces bloatware stock
recorders with a studio-grade real-time voice pipeline.

Sui captures through **Oboe**, cleans the signal in a native C++ graph
(**WebRTC HPF + AEC3 → RNNoise → AGC2 → libopus**) at a fixed 48 kHz / 480-sample geometry, and gives you back
the knobs that stock apps hide: AEC tail length, AGC target, VAD threshold, Opus bitrate and
application mode, input routing, and a choice between plain **Base Mode** and elevated
**Shizuku Mode**.

> **Status: 0.2.0.** 0.1.0 shipped a working recorder, library and player. 0.2.0 replaces
> SpeexDSP with WebRTC Audio Processing (HPF, AEC3, AGC2), moves playback to a native Oboe +
> opusfile engine, makes the library a reactive Room database, adds live Shizuku/Base switching,
> hardware input routing, a full player sheet with offline re-processing of WAV and Opus takes, and
> an About card. The native DSP and playback layers are verified by host harnesses; CI builds and
> uploads the debug APK. See [PROGRESS.md](PROGRESS.md).

## Features

| Area | What Sui does |
| --- | --- |
| Recorder | Live post-DSP visualizer, on-screen DSP toggles, pause/resume/stop with a bookmark button, bookmark markers in the notification |
| Library | Searchable, sortable recordings with duration, codec/bitrate, sample rate, DSP tags and waveform previews |
| Player | Scrubbable waveform, 0.5×–2.0× with pitch preservation, bookmark chips, A-B loop, rename / share / delete |
| Post-processing | Re-render an existing WAV or Opus take offline through WebRTC APM + RNNoise into a cleaned copy |
| Customization | Material You dynamic color, accent presets, AMOLED black, visualizer styles, file naming templates |
| About | Developer profile, repository link, license and version in Settings; avatar is bundled |
| Privacy | Everything is processed on-device and stored locally. No network permission is declared. |

## Base Mode vs Shizuku Mode

| | Base Mode (default) | Shizuku Mode (opt-in) |
| --- | --- | --- |
| Setup | None — grant `RECORD_AUDIO` | Install Shizuku, grant its API permission |
| Capture | Standard Oboe input streams | Adds unprocessed `VOICE_RECOGNITION`/`UNPROCESSED` routing where the device allows it |
| System audio | Not available | Internal output loopback where the audio policy permits `CAPTURE_AUDIO_OUTPUT` |
| Process priority | Normal foreground service | Elevated nice/CPU affinity plus wake lock and background appops reinforcement |
| Failure behaviour | — | Binder death falls back to Base Mode without dropping the session |

Shizuku does not grant root. It runs a privileged helper through ADB or wireless debugging, and
Android's own privilege boundary still decides what Sui can reach.

## Requirements

- JDK 17 or newer
- Android SDK with the **API 37.1** platform (published as `platforms;android-37.1`) and build
  tools 36.0.0
- Android **NDK 27+** and **CMake 3.22.1+** (installed through the SDK manager)
- A device or emulator running Android 8.0 (API 26) or newer

## Build

```bash
git clone https://github.com/<you>/sui.git
cd sui
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. CI runs the same command on every push
(`.github/workflows/debug.yml`, JDK 21, API 37.1, NDK 27, all three ABIs) and uploads the
`app-debug.apk` artifact.

The native libraries (`oboe`, `opus`, `rnnoise`, `webrtc-audio-processing`, `ogg`, `opusfile`,
`sonic`) are fetched at configure time from immutable pinned revisions — see
`app/src/main/cpp/cmake/ThirdPartyDeps.cmake`. For an offline or fully reproducible build, drop the
source trees into `app/src/main/cpp/third_party/` using these names and nothing is downloaded:
`oboe`, `opus`, `rnnoise`, `apm` (+ `abseil`), `ogg`, `opusfile`, `sonic`.

Native-only (host) build of the portable DSP core, useful when iterating on the pipeline:

```bash
cmake -S app/src/main/cpp -B build/host -DSUI_HOST_BUILD=ON
cmake --build build/host
```

## Architecture

```
┌──────────────────────────── Jetpack Compose (M3) ───────────────────────────┐
│  Recorder            Library + Player    Settings                          │
│  RecorderViewModel   LibraryViewModel    SettingsViewModel                 │
└───────────────┬──────────────────────────────────┬────────────────────────┘
                │ StateFlow (unidirectional)       │
        ┌───────▼────────┐                 ┌───────▼─────────┐
        │ SettingsRepo   │  DataStore      │  ModeManager    │  Shizuku API
        └───────┬────────┘                 └───────┬─────────┘
                │                                  │ Base ⇄ Shizuku
        ┌───────▼──────────────────────────────────▼─────────┐
        │              NativeEngine (JNI contract)            │
        └───────┬────────────────────────────────────────────┘
                │  JNI_OnLoad / RegisterNatives
┌───────────────▼───────────────── C++17 ─────────────────────────────────────┐
│ Oboe callback (variable bursts: 96/192/256)                                 │
│        │                                                                    │
│        ▼  lock-free SPSC ring buffer                                        │
│  480-sample (10 ms @ 48 kHz) frames                                         │
│        │                                                                    │
│        ▼                                                                    │
│  WebRTC HPF+AEC3 ─▶ RNNoise ─▶ WebRTC AGC2 ─▶ libopus ─▶ writer ─▶ Ogg      │
│                                                                             │
│  media_io: probe ─▶ peak envelope ─▶ offline re-render (WAV/Opus ─▶ DSP ─▶ Opus/WAV) │
└─────────────────────────────────────────────────────────────────────────────┘

  ▲
┌─┴────────────────────── Kotlin media path ──────────────────────────────────┐
│ RecordingRepository Room index ⇄ folder reconcile · peaks from the take   │
│ PlaybackController  native Oboe + opusfile + Sonic: seek · speed · A-B loop │
│ RecordingExporter   FileProvider share · SAF export                         │
└─────────────────────────────────────────────────────────────────────────────┘
```

The audio callback performs no allocation, locking, JNI or disk I/O: it only moves samples into a
lock-free ring buffer. Encoded packets leave through a second ring buffer drained by a dedicated
writer thread.

## Project layout

```
app/src/main/
├── cpp/                     C++17 native engine
│   ├── cmake/               pinned third-party glue
│   ├── engine/              Oboe input + monitor output streams (Android only)
│   ├── sui_dsp/             portable DSP core + media I/O (host-buildable)
│   └── sui_jni.cpp          JNI registration
├── java/com/sui/recorder/
│   ├── core/                model, DataStore, library index, playback, JNI bridge
│   ├── di/                  manual dependency container
│   ├── feature/             recorder, library, settings
│   ├── navigation/          destinations + nav host
│   └── ui/                  theme and shared components
└── res/                     resources
```

## Where recordings live

Takes are written to the app's own external Music folder
(`Android/data/com.sui.recorder/files/Music/Sui`), which needs no storage permission and is visible
over MTP or adb. The Library tab indexes that folder in place, so a file copied in or deleted there
shows up on the next refresh. Share hands out a `FileProvider` URI; Export writes a copy wherever
the user points the Storage Access Framework. Sui never writes into the shared music collection
without that explicit choice.

Bookmarks and the DSP tags shown in the list live in Room, keyed by absolute path: they travel with
the app rather than with the file. The library list is a Room query, so a finished take appears
without a refresh or a restart.

## Known limits

- Playback decodes `.opus` and 48 kHz WAV natively, so it no longer depends on the device's Opus
  decoder. Other WAV rates are refused rather than resampled.
- Offline re-render accepts 48 kHz WAV or Ogg/Opus input — what Sui itself records — and refuses
  anything else instead of resampling silently.
- The A-B loop is enforced on a 100 ms tick, so the B point can overshoot by up to one tick.
- Waveform peaks are measured once while recording and stored with the take; the Library never
  decodes a file to draw a preview.
- Input routing (bottom/top mic, Bluetooth, wired) selects a real `AudioDeviceInfo` endpoint. When
  the chosen device is not connected, capture falls back to the default microphone.
- System audio loopback is not implemented: it needs `MediaProjection` playback capture, which the
  Oboe input path cannot open.

## Third-party licenses

Sui itself is MIT licensed. Bundled dependencies keep their own terms: Oboe (Apache-2.0),
libopus (BSD-3-Clause), RNNoise (BSD-3-Clause), WebRTC Audio Processing (BSD-3-Clause), libogg and
opusfile (BSD-3-Clause), Sonic (Apache-2.0), abseil-cpp (Apache-2.0).
