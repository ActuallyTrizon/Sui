# Sui — Progress

Living status file. Updated after every completed task.

## Phase 1 — Repo setup, M3 skeleton, mode manager

- [x] Git repository, Android `.gitignore`
- [x] Gradle Kotlin DSL, version catalog, wrapper (Gradle 9.9.3, AGP 9.5.3, Kotlin 2.5.0)
- [x] `README.md` and this file
- [x] CMakeLists (C++17) with pinned `oboe`, `opus`, `speexdsp`, `rnnoise`
- [x] Portable DSP core: lock-free SPSC ring buffer, tuning contract, 48 kHz/480 frame asserts
- [x] JNI registration (`JNI_OnLoad` + `RegisterNatives`) and resilient Kotlin bridge
- [x] Material 3 theme engine: Material You dynamic color, accent presets, AMOLED, shape/type scale
- [x] DataStore-backed settings (appearance, DSP, encoding, input routing, naming template)
- [x] Navigation scaffold: Recorder / Library / Settings
- [x] `ModeManager` with Shizuku bind/permission checks, binder death listener, Base fallback
- [ ] Phase 2 — native engine, ring buffers, DSP chain, Opus writer
- [ ] Phase 3 — foreground service, recorder UI, live visualizer
- [ ] Phase 4 — player, offline post-processing, export/share

## Architecture notes

**Toolchain.** Gradle 9.9.3 + AGP 9.5.3 + Kotlin 2.5.0, Compose BOM 2026.12.00, compileSdk 36,
minSdk 26, targetSdk 36. Versions were resolved against the live Maven metadata rather than
written from memory.

**Dependency injection.** Manual `AppContainer` instead of Hilt. The graph is four objects deep,
and skipping KSP removes an annotation-processor version coupling from a build that already has
NDK/CMake in the loop.

**Real-time contract.** `sui/dsp_tuning.h` hard-codes 48 kHz and 480 samples with a
`static_assert`, and the RNNoise frame size is verified at runtime by the host harness.
`sui/ring_buffer.h` is a power-of-two SPSC queue with cache-line padded indices, release/acquire
publication and no allocation on the audio path.

**Native dependency pinning.** Sources are fetched from GitHub archives at an immutable commit,
not a tag, because tags move. RNNoise is pinned to a master commit rather than `v0.2`: the tagged
release ships without `rnnoise_data.c` (its generated model) and without the NEON support header
that `vec_neon.h` includes, so it does not compile as published. SpeexDSP has no CMake build
upstream, so the project supplies the `config.h`/`speexdsp_config_types.h` that autotools would
generate for a floating-point kiss-fft build.

**Privilege modes.** `ModeManager` is an interface with a single Shizuku implementation. Every
Shizuku call is wrapped: absent service, denied permission and binder death all resolve to Base
Mode with a one-shot `fallbackOccurred` flag instead of an exception, which is what lets a
recording survive Shizuku dying mid-session.

**Theming.** Dynamic color wins when available and enabled, otherwise an accent preset; AMOLED is
applied as a final overlay on the dark scheme so it composes with either path.

## Known issues / gaps

- `./gradlew assembleDebug` has **not** been executed in the development sandbox (no JDK, no
  Android SDK, no NDK). Native compilation and the DSP contracts were verified on a host
  toolchain instead — see the verification log below. The Gradle/Kotlin layer is unverified.
- Material 3 *Expressive* is currently expressed through the shape/type scale and motion of
  standard M3 components. `MaterialExpressiveTheme` is not used yet to avoid an unverifiable
  experimental API in a build that cannot be compiled here.
- Recorder capture button is intentionally inert; `RecordingForegroundService` arrives in Phase 3.
- Library is an empty-state shell until the storage layer lands in Phase 4.
- `SystemAudio` input is hidden unless Shizuku Mode is active and does not yet route anywhere.
- No unit tests yet: the test dependency is wired, but tests cannot be executed in this
  environment, and unverified tests are worse than none.

## Verification log

**Host native build (2026-12-08)** — `SUI_HOST_BUILD=ON` with the real `ThirdPartyDeps.cmake`:

- opus 1.5.2, RNNoise (pinned master), SpeexDSP (pinned master) all configured and compiled
- `libsui_dsp.a` built with `-Wall -Wextra -Wpedantic` clean
- Harness results: ring buffer capacity rounding, wrap-around across the 512/1024 boundary,
  multithreaded SPSC ordering over 200 000 samples, tuning clamp/NaN handling, AEC tail frame
  alignment, RNNoise frame size == 480, Speex AEC+AGC processing a frame, Opus encoding one
  10 ms frame at 32 kbps → all passed.

**Not verified:** Compose UI, Kotlin compilation, resource linking, Android LTO/NDK build for
arm64-v8a, Shizuku runtime behaviour on a device.
