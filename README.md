# Sui

A rootless, open-source audio recorder and player for Android that replaces bloatware stock
recorders with a studio-grade real-time voice pipeline.

Sui captures through **Oboe**, cleans the signal in a native C++ graph
(**RNNoise → SpeexDSP → libopus**) at a fixed 48 kHz / 480-sample geometry, and gives you back
the knobs that stock apps hide: AEC tail length, AGC target, VAD threshold, Opus bitrate and
application mode, input routing, and a choice between plain **Base Mode** and elevated
**Shizuku Mode**.

> **Status: Phase 3 complete.** Sui records: a microphone foreground service drives the native
> engine, the recorder screen has working record / pause / resume / stop with a live level
> visualizer, and the native DSP chain and Ogg/Opus writer are verified on a host toolchain by
> end-to-end decode tests. The library and player arrive in Phase 4. See
> [PROGRESS.md](PROGRESS.md).

## Features

| Area | What Sui does |
| --- | --- |
| Recorder | Live post-DSP visualizer, on-screen DSP toggles, pause/resume into one Opus stream, bookmark markers |
| Library | Searchable, sortable recordings with duration, codec/bitrate, sample rate, DSP tags and waveform previews |
| Player | Scrubbing, 0.5×–2.0× with pitch preservation, bookmark jumps, A-B loop |
| Post-processing | Re-render an existing raw WAV offline through RNNoise/Opus |
| Customization | Material You dynamic color, accent presets, AMOLED black, visualizer styles, file naming templates |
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

The APK lands in `app/build/outputs/apk/debug/`.

The native libraries (`oboe`, `opus`, `speexdsp`, `rnnoise`) are fetched at configure time from
immutable pinned revisions — see `app/src/main/cpp/cmake/ThirdPartyDeps.cmake`. For an offline or
fully reproducible build, drop the four source trees into `app/src/main/cpp/third_party/` and
nothing is downloaded.

Native-only (host) build of the portable DSP core, useful when iterating on the pipeline:

```bash
cmake -S app/src/main/cpp -B build/host -DSUI_HOST_BUILD=ON
cmake --build build/host
```

## Architecture

```
┌──────────────────────────── Jetpack Compose (M3) ───────────────────────────┐
│  Recorder            Library             Settings                          │
│  RecorderViewModel   (Phase 4)           SettingsViewModel                 │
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
│  SpeexDSP AEC ─▶ RNNoise ─▶ SpeexDSP AGC ─▶ libopus ─▶ writer thread ─▶ Ogg │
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
│   ├── sui_dsp/             portable DSP core (host-buildable)
│   └── sui_jni.cpp          JNI registration
├── java/com/sui/recorder/
│   ├── core/                model, DataStore, mode manager, JNI bridge
│   ├── di/                  manual dependency container
│   ├── feature/             recorder, library, settings
│   ├── navigation/          destinations + nav host
│   └── ui/                  theme and shared components
└── res/                     resources
```

## Third-party licenses

Sui itself is MIT licensed. Bundled dependencies keep their own terms: Oboe (Apache-2.0),
libopus (BSD-3-Clause), SpeexDSP (BSD-3-Clause), RNNoise (BSD-3-Clause).
