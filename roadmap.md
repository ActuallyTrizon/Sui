# Project Specification & Refactoring Roadmap: Sui v0.2.0 (Android Audio Recorder & Player)

You are an expert Android Systems, UI/UX, and Real-Time Audio DSP Engineer. We are refactoring and upgrading **Sui** from `0.1.0` to `0.2.0`.

`0.1.0` works as a proof-of-concept, but suffers from UI lag, stale state (requiring an app force-kill to see new recordings or setting changes), device-dependent `.opus` playback issues, clipped horizontal UI chips, missing player/recorder controls, and legacy SpeexDSP processing.

## 0. Mandatory Execution & Git Rules
1. **Strict Phase Gates (CRITICAL):** Execute **one phase at a time**. At the end of each phase, verify that `./gradlew assembleDebug` (and native CMake compilation for `arm64-v8a` / `x86_64`) passes with zero errors, update `PROGRESS.md`, make atomic Conventional Commits, and **STOP and wait for user confirmation before starting the next phase.**
2. **GitHub Identity Discovery (Pre-Phase 1 Check):** Before writing code in Phase 1, inspect `git remote -v` and `git log` in the workspace to identify the repository owner's GitHub username. Query the GitHub REST API (`https://api.github.com/users/<username>`) or fetch their profile metadata and avatar URL (`avatar_url`) so it can be embedded locally (or bundled as a drawable/cached resource with offline fallback—remember Sui declares **no `INTERNET` permission** in production) for the new **About** section in Settings.

---

## 1. Architecture & DSP Upgrade Targets (v0.2.0)
* **Replace SpeexDSP with WebRTC Audio Processing (`webrtc-audio-processing`):**
  * Drop `speexdsp` from CMake and the C++ DSP pipeline.
  * Integrate `webrtc-audio-processing` (configured for 48 kHz, 10 ms / 480-sample frames) providing:
    1. **High-Pass Filter** (80 Hz cutoff to eliminate handling/wind rumble).
    2. **AEC3** (Acoustic Echo Cancellation with configurable delay/suppression).
    3. **AGC2** (Adaptive Digital Gain Control with target level dBFS and hard limiter).
  * Chain order per 480-sample (10 ms @ 48 kHz) frame:
    `Oboe Capture -> Lock-Free SPSC Ring Buffer -> WebRTC HPF + AEC3 -> RNNoise (Denoise + VAD) -> WebRTC AGC2 -> Wet/Dry Mixer -> libopus Encoder -> Lock-Free Packet Ring Buffer -> Disk Writer Thread`.
* **Unified Native Oboe + libopus Playback Engine:**
  * Remove reliance on Android `MediaPlayer` / platform Opus demuxers.
  * Implement native `.opus` (`opusfile`/`libogg` + `libopus`) and `.wav` decoding routed directly into an Oboe output stream (`PerformanceMode::LowLatency` / `PowerSaving` for playback) with lock-free ring buffering, real-time pitch-preserved time-stretching (e.g., SoundTouch or Sonic C library for `0.5x`–`2.0x`), and instant sample-accurate seeking.
* **Zero-Lag Reactive Data Layer (Fixing the "Force-Kill" Bug):**
  * Establish a single source of truth via a Room database (`recordings` + `bookmarks` tables) synchronized with `MediaStore` / app storage via a `RecordingRepository` exposing `StateFlow<List<Recording>>`.
  * When `stopRecording()` finalizes the Ogg/Opus or WAV trailer on the C++ writer thread, immediately compute and store the downsampled waveform peak array (e.g., 100 normalized floats) and duration into Room **once** at save time—never recalculate peaks on the UI thread when opening the Library.
  * Bind all Settings (DataStore `Flow`) directly to both the UI and live JNI `updateDspConfig(...)` calls so changes apply immediately without restarting the app.

---

## 2. Phased Implementation Plan

### Phase 1: Workspace Audit, GitHub Profile Fetch, Bug Triage & Dependency Migration
* **Tasks:**
  1. Inspect the existing repository structure, `git remote -v`, and `git log`. Fetch the repository owner's GitHub display name, bio/handle, and avatar image (`avatar_url`) and save the avatar locally in `app/src/main/res/drawable/` (keeping Sui 100% offline with zero `INTERNET` permission).
  2. Audit `0.1.0` codebase to locate all main-thread disk I/O, missing `StateFlow` emissions, and static mock data.
  3. Update `CMakeLists.txt` and `libs.versions.toml`:
     * Remove `speexdsp`.
     * Add `webrtc-audio-processing` and `opusfile` (or `libogg` + `libopus` decoder) + `sonic` (for playback speed/pitch control) with `-O3` and ARM NEON optimizations enabled.
     * Add Room (KSP) and Jetpack Navigation / Compose dependencies if missing.
  4. Verify `./gradlew assembleDebug` compiles cleanly with the new native targets.
* **Gate:** Update `PROGRESS.md`, commit (`chore: migrate native deps to webrtc-apm and setup room`), and **PAUSE for user review.**

### Phase 2: Native C++20 DSP Pipeline & Unified Oboe Playback Engine
* **Tasks:**
  1. Rewrite the C++ capture engine (`AudioCaptureEngine`) with strict real-time rules:
     * Zero allocations, zero mutexes, zero JNI calls inside `onAudioReady`.
     * Lock-free SPSC ring buffer accumulating Oboe bursts into exact **480-sample (10 ms @ 48 kHz)** frames.
     * Wire `WebRTC APM (HPF + AEC3) -> RNNoise -> WebRTC AGC2 -> Wet/Dry Mix -> libopus`.
     * Add live JNI parameter setters (`setDspConfig`, `setInputDeviceId`, `setPauseState`) that update atomic parameters lock-free mid-recording.
     * Compute a downsampled peak envelope array in C++ during recording so waveform data is ready the millisecond `stopRecording()` finishes.
  2. Implement the native C++ playback engine (`AudioPlaybackEngine`) using Oboe + `opusfile`/`libopus` + `sonic`:
     * Support `.opus` and `.wav` playback, sample-accurate `seekTo(ms)`, `setPlaybackSpeed(0.5f..2.0f)`, A-B loop bounds, and live playback position/amplitude polling via lock-free atomics.
  3. Verify clean C++ compilation and zero memory leaks/warnings.
* **Gate:** Update `PROGRESS.md`, commit (`feat(dsp): implement webrtc-apm capture pipeline and native opus playback`), and **PAUSE for user review.**

### Phase 3: Reactive Storage (Room + DataStore), Shizuku Mode Switcher & Foreground Service
* **Tasks:**
  1. Implement `SuiDatabase` (Room) storing recording metadata, file URI/path, codec, bitrate, sample rate, active DSP tags, bookmarks (`timestampMs`, `label`), and precomputed `waveformPeaks: List<Float>`.
  2. Refactor `RecordingForegroundService` and `AudioRepository`:
     * Ensure stopping a recording flushes the native Ogg/Opus pages, inserts the complete entity + precomputed peaks into Room, and triggers an immediate `StateFlow` update in the Library without restarting the app.
     * Add notification actions: `Pause/Resume`, `Add Bookmark`, and `Stop`.
  3. Upgrade `ModeManager` for live **Base Mode $\leftrightarrow$ Shizuku Mode** switching:
     * Allow users to manually toggle between **Base Mode** and **Shizuku Mode** (when Shizuku is available) directly from the top status pill badge or Settings, rather than locking into one mode until restart.
     * Register `Shizuku.addBinderReceivedListener`, `addBinderDeadListener`, and `addRequestPermissionResultListener` to update UI state reactively in real time.
     * Implement Shizuku-enhanced audio routing (`VOICE_RECOGNITION` / `UNPROCESSED` preset, `CAPTURE_AUDIO_OUTPUT` system audio loopback option where supported, and elevated process priority) with seamless mid-session fallback to Base Mode if Shizuku stops.
     * Fix hardware input routing using `AudioManager.getDevices(GET_DEVICES_INPUTS)` and `Oboe::AudioStreamBuilder::setDeviceId(...)` so Bottom Mic, Top Mic, Bluetooth SCO/LE, Wired Headset, and System Audio actually switch hardware endpoints.
* **Gate:** Update `PROGRESS.md`, commit (`feat(core): add reactive room repository, live shizuku switching, and device routing`), and **PAUSE for user review.**

### Phase 4: UI Polish, Full Player Sheet, Offline Re-Processing & GitHub "About" Card
* **Tasks:**
  1. **Fix UI Overflow & Lag in Recorder & Settings:**
     * Replace clipped horizontal chip rows with `LazyRow` (with `contentPadding`) or `FlowRow` so `Voice Isolation`, `Echo Cancel`, `Auto Gain`, `Raw Bypass`, Library sort filters, Visualizer styles, and Input Routing chips never clip off-screen.
     * Fix the file naming template `OutlinedTextField` truncation and add live validation.
     * Ensure the 60fps Jetpack Compose `Canvas` visualizer reads from a lightweight `StateFlow`/frame-clock buffer without triggering full-screen recompositions.
     * Add **Pause/Resume** and **Bookmark** buttons alongside the main Record button during active capture.
  2. **Build Full Library & Bottom-Sheet / Screen Audio Player:**
     * Render precomputed waveform previews instantly in Library cards (zero lag on scroll/open).
     * Build the interactive player view with scrubbable waveform, bookmark markers + "Jump to Bookmark" chips, playback speed selector (`0.5x`, `0.75x`, `1.0x`, `1.25x`, `1.5x`, `2.0x`), A-B loop toggle, rename/delete/share actions, and **Offline Post-Processing** (re-run WebRTC APM + RNNoise on an existing `.wav` or `.opus` file to export a cleaned copy).
  3. **Add "About" Card in Settings:**
     * Add a clean Material 3 **About** section at the bottom of Settings featuring the developer's fetched GitHub profile picture, display name, `@username`, repository link button (`Intent.ACTION_VIEW`), license badge, and version (`0.2.0`).
  4. Update `README.md` with updated architecture docs, Base vs. Shizuku comparison, and build instructions.
* **Gate:** Run final `./gradlew assembleDebug` verification, update `PROGRESS.md`, commit (`feat(ui): complete v0.2.0 player, responsive chips, offline dsp, and about card`), and **STOP to present final v0.2.0 summary.**

