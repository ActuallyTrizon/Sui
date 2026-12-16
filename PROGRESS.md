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

## Phase 2 — Native engine, DSP chain, Opus/Ogg writer

- [x] Oboe input stream: 48 kHz mono, low latency, exclusive, unprocessed-ish preset
- [x] Oboe output stream: headphone monitoring + AEC far-end reference, opened only when requested
- [x] Device-rate safety: 44.1 kHz capture is resampled to the fixed 48 kHz DSP clock
- [x] Stream recovery: route changes reconnect the streams, bounded to a single attempt at a time
- [x] `DspChain`: SpeexDSP AEC → RNNoise (wet/dry) → smoothed VAD gate → SpeexDSP AGC
- [x] Deferred reconfiguration: live tuning changes land on a frame boundary, AEC rebuild included
- [x] `RecordingPipeline`: capture ring → DSP thread (re-blocks into 480) → packet ring → writer thread
- [x] libopus encoder (bitrate, VBR, complexity, VOIP/AUDIO signal), 10 ms frames
- [x] Ogg muxer: CRCs, BOS/EOS pages, `OpusHead` pre-skip, `OpusTags`, multi-packet pages
- [x] WAV writer (16/24-bit) for the compatibility formats already exposed in settings
- [x] JNI surface: start/stop/pause/resume, monitor toggle, live DSP config, level meter, stats
- [x] Kotlin contract: `RecordingRequest`, `CapturePreset`, `RecordingStats`, typed wrappers
- [x] Host harness: container round-trip, DSP chain, full pipeline proven by Opus decode
## Phase 3 — Foreground service, recorder UI, live visualizer

- [x] `RecordingForegroundService`: microphone FGS type, wake lock, state machine
- [x] Notification with elapsed time and pause / resume / stop actions
- [x] Process-wide `RecordingController` (StateFlow, no binder) so an activity
      recreation cannot interrupt a take
- [x] Destination resolution: naming template, format extension, collision suffix
- [x] Recorder UI: record / pause / resume / stop, live timer, saved and failed states
- [x] Runtime permissions: `RECORD_AUDIO` plus `POST_NOTIFICATIONS` on Android 13+
- [x] Live visualizer fed by the native RMS meter at ~30 fps
- [x] DSP toggles applied to the running graph without restarting the take
## Phase 4 — Library, player, offline rendering

- [x] Native media layer: header-only probe (Ogg/Opus and PCM WAV), waveform envelope from a
      full decode, and an offline WAV -> DSP -> Opus/WAV renderer
- [x] Host harness for that layer: 27 checks covering probe, peaks, the Opus round trip, the
      RNNoise render path and the rejection cases
- [x] Recording index over the recordings folder: duration, format, bitrate, sample rate, size
- [x] Waveform previews in the list and a scrubbable playhead in the player
- [x] Bookmarks stored per recording, added from the recording notification or the player
- [x] DSP tags per take, kept current when a toggle changes mid-session
- [x] Search, sort (newest / oldest / longest / name) and delete with confirmation
- [x] Media3 playback: seek, 0.5x-2.0x with pitch preserved, bookmark jumps, A-B loop
- [x] Offline re-render of a WAV take into the current encoding settings
- [x] Share through FileProvider and export through SAF, with no storage permission
- [x] README: build instructions, architecture diagram, Base vs Shizuku table

## 0.2.0 Phase 1 — audit, GitHub profile, dependency migration

### Audit of 0.1.0 (what causes the reported symptoms)

| Symptom | Cause found in the code |
| --- | --- |
| A new take needs an app restart to appear | `RecordingLibrary.refresh()` is called only from `LibraryViewModel.init` and from the library's own delete/re-render paths. The service never signals the index after a save, so the list is a snapshot from process start. |
| Library lag when opening or scrolling | Every `refresh()` re-lists the folder and, for each file, probes the container **and** decodes the whole file again for the waveform peaks. Peaks are never cached, so the cost is paid on every refresh. |
| Bookmarks and DSP tags live outside the file | DataStore keyed by absolute path. There is no queryable store, so search/sort run in Kotlin over a list rebuilt from disk. |
| Settings changes need a restart | DSP values reach the native graph only from `RecorderViewModel`; `SettingsViewModel` writes DataStore and stops there, so a running take keeps the old tuning. |
| Clipped chips | `SettingsScreen` lays accent swatches and action buttons out in a fixed `Row`; the recorder chip row is a `LazyRow` but has no `contentPadding`, so the first and last chip sit on the edge. |
| File-name field truncation | The naming template `OutlinedTextField` is single line with no input validation. |
| `.opus` playback differs per device | Playback goes through Media3, which uses the platform Opus decoder; on devices without one the file will not play at all. |

### Changes in this phase

- [x] Scope of this phase: dependency migration, no UI behaviour change yet
- [x] `ThirdPartyDeps.cmake`: SpeexDSP target removed
- [x] `ThirdPartyDeps.cmake`: WebRTC Audio Processing added (CMake port, pinned), with abseil
      fetched separately and linked in place of the missing submodule
- [x] `ThirdPartyDeps.cmake`: libogg, opusfile and Sonic added for the playback engine
- [x] `DspChain` rebuilt on WebRTC APM: HPF (80 Hz) + AEC3 in one instance, AGC2 (adaptive
      digital gain + saturation limiter) in a second, with RNNoise and the VAD gate between them
- [x] Device-rate resampling removed: the input stream asks AAudio for 48 kHz with an explicit
      conversion quality and rejects a stream that still opens at another rate
- [x] Version catalog: KSP 2.3.10 and Room 2.8.5; Room is wired to KSP in the app module
- [x] Version bumped to 0.2.0 (versionCode 2)
- [x] GitHub profile of the repository owner fetched and the avatar bundled at
      `res/drawable-nodpi/dev_avatar_trizon.jpg` (no network permission, works offline)
- [x] About-card strings added (the card itself is phase 4)

### Build fixes found by CI

- [x] `armeabi-v7a` link failed with `undefined symbol: WebRtcSpl_ComplexBitReverse`. WebRTC APM
      builds two 32-bit ARM kernels as `.S` files, but CMake only compiles assembly when the ASM
      language is on and the APM project declares C and C++ only. `enable_language(ASM)` restores
      both kernels; on arm64 the C implementations are used, which is why only ARMv7 broke.
- [x] `x86_64` link failed with `undefined symbol: FIRFilterAVX2::FIRFilterAVX2(…)`.
      `common_audio/fir_filter_factory.cc` constructs the AVX2 filter whenever the CPU reports AVX2,
      but the x86 source block never lists `fir_filter_avx2.cc`. The file is added back (upstream
      Meson builds it) and gets `-mavx2 -mfma` on that translation unit only, so the rest of the
      module cannot emit AVX2 code on a CPU without it.
- [x] Those textual fixes live in `cmake/PatchWebRtcApm.cmake`: idempotent (CMake reconfigures the
      tree on every build), verified after each run, and runnable on its own with
      `cmake -DSUI_APM_SRC=<dir> -P cmake/PatchWebRtcApm.cmake`.
- [x] `libogg` needed a generated `config_types.h` on Android; that template is now configured from
      the pinned source instead of assuming the Linux branch of `os_types.h`.

### Verification

- Host build of the whole native graph (`-DSUI_HOST_BUILD=ON`) from a clean cache: configure and
  `libsui_dsp.a` both succeed, so the pinned revisions and the APM glue are real
- Host harness `/tmp/apm_test.cpp` (not committed): APM symbols link, RNNoise VAD stays in range,
  AGC2 keeps a tone audible without clipping, AEC3 attenuates a synthetic echo, raw bypass is
  sample exact — 4 checks, 0 failures
- `c++ -fsyntax-only` on `sui_jni.cpp` and `oboe_audio_io.cpp` against the Oboe/JNI shims: clean
- `./gradlew assembleDebug`: **not run here** (no JDK/SDK in this sandbox). CI is the gate.

## 0.2.0 Phase 2 — capture rules, waveform envelope, native playback engine

### Capture

- [x] Re-checked against the real-time rules: the Oboe callback only copies into a lock-free
      SPSC ring; the DSP thread re-blocks arbitrary bursts into exact 480-sample frames; the
      writer thread owns the container and all file I/O. No allocation, mutex, JNI call or disk
      access happens in `onAudioReady`.
- [x] `PeakEnvelope`: the waveform is accumulated on the DSP thread while recording. 100 buckets,
      halving its resolution whenever they fill, so a take of any length keeps a full profile
      without allocating. Ready the moment `stop()` joins the DSP thread.
- [x] `nativeGetRecordingPeaks()` exposes that envelope; phase 3 stores it with the take so the
      Library never decodes a file to draw a waveform again.
- [x] `nativeSetInputDeviceId()` moves a running capture to another `AudioDeviceInfo` endpoint by
      reopening the input stream; 0 returns to the platform default. The routing UI lands in
      phase 3.

### Playback (native)

- [x] `PlaybackSource`: random-access decode of Ogg/Opus (opusfile) and PCM WAV (16/24 bit, mono
      or stereo) into mono 48 kHz. Sample-accurate seek, header-only duration, clamping at the end.
- [x] `PlaybackEngine`: decoder thread -> Sonic (0.5x-2.0x, pitch preserved) -> 80 ms lock-free ring
      -> Oboe output. A-B looping wraps on the decoder thread, decoding stops at end of file, and
      position/amplitude are atomics polled by the UI.
- [x] Seek handshake: the output callback drops what is buffered before the decoder moves the
      playhead, so a seek never replays up to 80 ms of the audio the user skipped.
- [x] `OboePlaybackIO`: low latency first, power saving as the fallback, float or int16 device
      format, and the stream is reopened on a route change.
- [x] JNI: open/close, play/pause, seek, speed, A-B loop, state snapshot, amplitude, last error.
- [x] `PlaybackController` rewritten on the native engine with the same public API, so the player
      UI did not change. Media3 and ExoPlayer are removed from the build entirely: playback no
      longer depends on the platform Opus decoder.

### Verification

- Host harness `/tmp/playback_test.cpp` (not committed): 37 checks, 0 failures. It covers the
  envelope (density, merging, bucket peaks), WAV decode (duration, full-length reads, silence,
  clamped seeks), Opus decode (a real file produced through the offline renderer, duration, seek),
  and the engine (audible output, pause holding position, seek rewinding, 2x advancing the source
  twice as fast, speed clamping, A-B loop staying inside the region, close releasing the file).
- `c++ -fsyntax-only` on `sui_jni.cpp`, `oboe_audio_io.cpp` and `oboe_playback_io.cpp` against the
  Oboe/JNI shims: clean.
- `./gradlew assembleDebug`: **not run here** (no JDK/SDK in this sandbox). CI is the gate.

## 0.2.0 Phase 3 — reactive storage, live mode switching, device routing

### Room storage

- [x] `SuiDatabase` (version 1, `sui_library.db`) with two tables: `recordings` (path key,
      name, codec, sample rate, channels, bitrate, duration, size, modification time, peaks,
      DSP tags) and `bookmarks` (path, `positionMs`, label, creation time, indexed by path).
      Lists have no Room column type, so `RecordingConverters` stores them as unit-separated text.
- [x] `RecordingDao`: an observable `SELECT` for the library plus plain queries for the sync and
      the bookmarks. The flow is the whole mechanism behind the "force-kill" fix: an insert is a
      new emission, so a finished take reaches the list with no refresh and no restart.
- [x] A bookmark has no foreign key to its recording on purpose. Markers can be dropped during a
      take, before the recording row exists; a key would either block them or delete them.
- [x] The old DataStore notes (`sui_recording_metadata`) are imported once into Room by
      `LegacyMetadataStore`, which then removes the old keys and marks the store migrated.

### Repository

- [x] `RecordingRepository` replaces `RecordingLibrary`. It owns `StateFlow<LibraryState>` built
      from the Room flow, so the screen never triggers a rescan to see a change.
- [x] `save()` is called by the service the moment the container is finalised: it takes the
      duration and the envelope the DSP thread built (`nativeGetRecordingPeaks`) and writes one
      row. No file is decoded for a waveform the app already measured. The write runs in the
      repository's own scope, because the service's scope dies with the service right after.
- [x] `refresh()` reconciles the index with the folder: unknown files are probed (and measured
      once), files whose size changed are re-probed, and rows whose file is gone are dropped with
      their bookmarks. The folder stays authoritative, so a wiped database refills.
- [x] Bookmarks moved from preferences to the `bookmarks` table. The 250 ms merge window and the
      list-the-player-reads behaviour are unchanged, so the player UI did not need edits.

### Mode switching and routing

- [x] `AppSettings.mode` is persisted, and `PrivilegeState` now separates `preferred` (what the
      user asked for) from `mode` (what is usable), so a switch left on with Shizuku stopped shows
      the request without claiming to fulfil it.
- [x] `ShizukuModeManager.setPreferredMode()` writes the preference; a collector on the settings
      flow refreshes the state, so Base <-> Shizuku changes live from the pill dialog or Settings
      with no restart. Binder received/dead and permission-result listeners are unchanged and
      still drop the app to Base mid-session without touching the take.
- [x] The capture preset follows the mode: `Unprocessed` when elevated, `VoiceRecognition`
      otherwise. An elevated take asks the platform for the least-processed path it allows.
- [x] `InputRouting` resolves bottom/top mic, Bluetooth (SCO and LE on API 31+), wired and USB
      headsets through `AudioManager.getDevices(GET_DEVICES_INPUTS)`. The id is applied before
      the stream opens, so capture starts on the chosen endpoint; a running take is moved with
      `nativeSetInputDeviceId` when the setting changes, and a failed reopen finalises the take
      instead of recording silence.
- [x] Any source without a matching device falls back to the platform default (id 0). Settings
      says so under the chips rather than pretending the device is there.
- [x] Notification actions (Pause/Resume, Bookmark, Stop) already existed; bookmarks taken during
      a take now go straight into the Room table `bookmarks`.

### Verification

- `python3 third_party_cache/check.py`: 53 source files, 159 strings, 43 Kotlin files — OK
  (resource references, format arguments, package/path agreement, brace balance, import symbols).
- `./gradlew assembleDebug`: **not run here** (no JDK/SDK in this sandbox). CI is the gate. The
  Kotlin/Room layer is the first part of this project that compiles only in CI.
- Untested on a device: Room schema creation (first run creates the database), the legacy import,
  live mode switching and endpoint switching all need a real install.

## 0.2.0 Phase 4 — UI polish, full player, offline re-processing, About card

### UI

- [x] `ChoiceChips` uses `FlowRow`: DSP toggles, visualizer styles, encoding options, input routing
      and library sort chips wrap instead of clipping. The recorder's DSP row and the accent swatch
      row wrap the same way.
- [x] Naming template field: live validation (`NamingTemplate.issue`: blank, illegal characters,
      too long) shown as supporting text with an error colour; an invalid template is not saved
      until it is fixed, and the field shows the expanded preview otherwise.
- [x] Visualizer levels moved into a plain `FloatArray` with a revision counter read inside the
      Canvas draw scope, so a new level redraws only the canvas and does not recompose the screen.
- [x] Recorder active controls: pause/resume, stop and a bookmark button, with the bookmark count
      shown under the timer; the service publishes the count in `RecordingState.Active`.

### Player and library

- [x] Player sheet actions: rename (validated dialog), share, delete with confirmation, and offline
      re-render; the sheet scrolls and the speed / bookmark rows wrap.
- [x] `RecordingRepository.rename()`: renames the file on disk, keeps the extension, refuses an
      existing name, and updates the Room row and bookmark paths.
- [x] Offline re-render now accepts Ogg/Opus as well as WAV input: `media_io::render` decodes an
      Opus source through the existing `OpusSource` before the enhancement graph. `canReRender` is
      true for any 48 kHz take.
- [x] Library notices for rename (success and failure).

### About card

- [x] Material 3 About card at the bottom of Settings: bundled avatar (`dev_avatar_trizon.jpg`),
      display name, handle, bio, repository link (`ACTION_VIEW`), MIT license badge and version from
      the installed package.

### Docs

- [x] `README.md`: status, feature table, architecture diagram updated for the Room repository and
      WAV/Opus re-render, known limits updated.

### Verification

- `c++ -std=c++17 -fsyntax-only` on `media_io.cpp` against the pinned Opus headers: clean.
- `python3 third_party_cache/check.py`: 53 source files, 171 strings, 43 Kotlin files — OK.
- `./gradlew assembleDebug`: **not run here** (no JDK/SDK in this sandbox). CI is the gate.
- Untested on a device: FlowRow layouts, rename flow, Opus re-render output, About card image.

## 0.2.1 — bug fixes and edge cases (released 2026-12-16)

**Status: released.** Full list with rationale in `checklist.txt`. All review items
21–30 are fixed; item 20 (naming preview spacing) is carried to 0.2.2.

- [x] Service opens the session on `Dispatchers.IO`; a stop that cancels the start
      closes the engine instead of leaking a running session.
- [x] Bookmark insertion returns whether a marker was added, is serialized, and the
      service counter only increments on a real insert.
- [x] Settings DSP changes apply to a running take (and its saved tags) through
      `NativeEngine.setDspConfig`; appearance/encoding changes do not trigger a rebuild.
- [x] Removed the inert AEC tail slider (AEC3 sizes its own filter).
- [x] Correct `MicTop` availability lookup.
- [x] Folder reconcile no longer keeps an old duration for a changed file; refresh is
      serialized and runs when the Library screen enters composition.
- [x] Share launch guarded; FileProvider also exposes the internal fallback folder.
- [x] Playback open/close serialized on a single-thread dispatcher; seek clamped;
      playhead rebased on speed change instead of rescaling elapsed time.
- [x] Pause/resume adaptive reset is deferred to the DSP thread (`DspChain::requestReset`).
- [x] Case-insensitive `.wav` playback, odd `fmt ` chunk pad handling, and stereo capture
      downmix averages all channels.
- [x] Toast when microphone permission is denied.
- [x] On-device review fixes: real Opus bitrate description, player sheet bottom inset,
      and version bump to 0.2.1 (versionCode 3).
- [x] Source review fixes 21–26: delete the destination on a failed/cancelled start;
      sign-extend 24-bit WAV samples before the stereo downmix; guard playback transport
      while buffering and disable it in the sheet; keep the speed chosen during open;
      flush a valid pending naming template on Settings dispose; guard the Shizuku web
      store fallback.
- [x] Source review fixes 27–30: drain Sonic and the playback ring before reporting
      ended; request output sample-rate conversion and reject non-48 kHz/non-mono
      streams; skip Opus pre-skip and trim at the final granule; remove unused
      `setAecTailMs`, clear `isPlaying` on a missing native snapshot, and treat a
      missing file as successfully deleted.

### On-device review (2026-12-16)

Checked the signed 0.2.0 APK on a device: recorder permissions, record/pause/resume/stop,
bookmark count, saved state, library search/sort/waveform, player seek/speed/loop/bookmark,
rename validation, notification Pause/Bookmark/Stop actions, and Settings/About.
Fixed in this pass: bitrate slider description, player sheet content under the system
navigation bar, and version reporting. The double `-clean` file and notification Stop
reports were test artifacts, not bugs; the naming preview spacing was not reproduced.

### Verification

- `python3 third_party_cache/check.py`: 53 source files, 171 strings, 43 Kotlin files — OK.
- `g++ -std=c++17 -fsyntax-only -Wall -Wextra -Wpedantic` clean on the changed native
  files using minimal header stubs for the missing opusfile/sonic/WebRTC headers (the
  stubs were not committed).
- `./gradlew assembleDebug`: not run here (no JDK/SDK). CI is the gate. No fix was
  tested on a device.

## Architecture notes

**Toolchain.** Gradle 9.9.3 + AGP 9.5.3 + Kotlin 2.5.0, Compose BOM 2026.12.00, compileSdk 37.1,
minSdk 26, targetSdk 36. Versions were resolved against the live Maven metadata rather than
written from memory. Kotlin compilation comes from AGP 9's built-in Kotlin support, so
`org.jetbrains.kotlin.android` is deliberately not applied anywhere; only the Compose compiler
plugin is applied per module. `jvmTarget` is left to default to `targetCompatibility` (17).

**Dependency injection.** Manual `AppContainer` instead of Hilt. The graph is four objects deep,
and skipping KSP removes an annotation-processor version coupling from a build that already has
NDK/CMake in the loop.

**Real-time contract.** `sui/dsp_tuning.h` hard-codes 48 kHz and 480 samples with a
`static_assert`, and the RNNoise frame size is verified at runtime by the host harness.
`sui/ring_buffer.h` is a power-of-two SPSC queue with cache-line padded indices, release/acquire
publication and no allocation on the audio path.

**Three-thread model (Phase 2).** Oboe's callback only copies into the capture ring. A DSP thread
drains it, re-blocks arbitrary burst sizes into exact 480-sample frames, runs `DspChain` and the
encoder, then pushes packets into a 256-slot ring. A writer thread owns the container and all file
I/O, so a slow filesystem cannot stall the graph. On `stop()` the DSP loop first drains everything
already captured; only a trailing partial frame is discarded, because padding it would fabricate
audio.

**DSP order (0.2.0).** WebRTC HPF (80 Hz) + AEC3 → RNNoise with a wet/dry blend → VAD gate →
WebRTC AGC2 (adaptive digital gain plus its saturation limiter). WebRTC applies its stages in a
fixed internal order, so echo cancellation and gain control run in two separate AudioProcessing
instances; that split is what puts RNNoise between them. The gate ramps open fast and closed
slowly instead of switching per frame, which avoids audible clicks at the VAD threshold.

**Reconfiguration.** `setTuning()` publishes a request; the DSP thread applies it at a frame
boundary. Changing the AEC tail reallocates the adaptive filter, which must never happen under the
frame clock — hence the deferral rather than a lock around `process()`.

**Device sample rate.** Oboe is asked for 48 kHz with an explicit sample rate conversion quality,
so AAudio converts a 44.1 kHz device for Sui instead of the graph doing it. A stream that still
opens at another rate is refused and reported through `nativeGetAudioDiagnostics`: `DspChain` and
the encoder must never see a variable rate. If the *output* device will not run 48 kHz mono,
monitoring is dropped rather than playing the tap at the wrong speed.

**Ogg muxing.** The project writes Ogg itself instead of vendoring libogg: one logical stream needs
a page writer, the Ogg CRC-32 (0x04C11DB7, not zlib's) and two header packets. Pages accumulate
until ~4 KB or 255 lacing segments, so the 27-byte header does not dominate a 32 kbps stream.
Granule positions count pre-skip plus encoded samples, and the file always ends with an EOS page
even if no audio reached it.

**Native dependency pinning.** Sources are fetched from GitHub archives at an immutable commit,
not a tag, because tags move. RNNoise is pinned to a master commit rather than `v0.2`: the tagged
release ships without `rnnoise_data.c` (its generated model) and without the NEON support header
that `vec_neon.h` includes, so it does not compile as published. WebRTC Audio Processing is Meson
only upstream, so Sui builds the maintained CMake port and links abseil into the submodule slot
that GitHub archives leave empty.

**Privilege modes.** `ModeManager` is an interface with a single Shizuku implementation. Every
Shizuku call is wrapped: absent service, denied permission and binder death all resolve to Base
Mode with a one-shot `fallbackOccurred` flag instead of an exception, which is what lets a
recording survive Shizuku dying mid-session.

**Theming.** Dynamic color wins when available and enabled, otherwise an accent preset; AMOLED is
applied as a final overlay on the dark scheme so it composes with either path.

**Session ownership (Phase 3).** The foreground service owns the native session; the UI never
calls start/stop on the engine directly. Commands are start-service intents, state flows back
through a process-wide `RecordingController` holding a `StateFlow`. No binder is used because both
sides live in the same process: an activity recreation, a tab switch or a configuration change
therefore cannot interrupt a take, and there is no connection to leak. `START_NOT_STICKY` is
deliberate — a recording process that was killed cannot be resumed without punching a hole in the
file.

**Level metering.** The native RMS/peak/VAD values are lock-free atomic reads. The UI polls
amplitude every 33 ms and keeps a 42-slot history for the visualiser; each poll is one static JNI
call returning a float, so nothing is allocated and no callback crosses the JVM on the audio path.
The infinite phase animation is read inside the draw scope, so animation redraws the canvas
instead of recomposing the card.

**Pause semantics.** Pausing stops the DSP from writing, so paused spans are absent from the file
rather than encoded as silence, and the timer excludes them. The AEC/AGC adaptive state is reset
on resume because it was trained on discarded audio.

**Library index (Phase 4).** There is no database: the recordings folder is the index, and
every refresh scans it, probes each container and decodes each file once for its peak envelope.
One writer (the foreground service) means a stale index is impossible, and the cost is paid only
when the Library tab opens. Bookmarks and DSP tags live in a second DataStore keyed by absolute
path, because neither container has a portable place for them (Ogg `OpusTags` would cover Opus
only, and a WAV `LIST` chunk would have to be patched into a file being streamed).

**Playback (Phase 4).** Media3/ExoPlayer behind `PlaybackController`, one player for the process.
Speed goes through `PlaybackParameters(speed, 1.0f)`, which time-stretches without shifting pitch;
the A-B region is enforced by the 100 ms position ticker rather than by the player, so it behaves
the same during scrubbing. Opus playback needs a platform Opus decoder (present on API 29+ and some
older devices); WAV always works. Decoding through our own engine instead would remove that
dependency at the cost of a second playback implementation.

**Offline rendering (Phase 4).** `sui::render` reads a 48 kHz PCM WAV, re-blocks it into 480-sample
frames, runs the same `DspChain` the live path uses and writes Opus/Ogg or WAV. It refuses other
sample rates and Opus sources instead of silently resampling: the documented workflow is "clean up a
raw WAV take", and every WAV Sui writes is already 48 kHz.

## Known issues / gaps

- `./gradlew assembleDebug` cannot run in the development sandbox (no JDK, no Android SDK, no
  NDK), so the Gradle/Kotlin layer is gated by the CI workflow instead of by the author. That
  workflow is green as of `b46304b` (run 48733999554) and uploads the debug APK.
- The Oboe layer (`cpp/engine/`) is Android-only and therefore never *ran* here; it type-checks
  against the real Oboe 1.9.3 headers and the callback paths are exercised indirectly by the
  pipeline tests, but on-device stream behaviour is unproven until Phase 3.
- `setInputPreset`/`setSharingMode` are requests: a device may refuse an exclusive low-latency
  stream. Oboe falls back internally; `nativeGetAudioDiagnostics` reports what actually opened.
- AEC has no far-end signal unless monitoring is on, because Sui only knows what *it* plays. With
  monitoring off the reference is silence and the canceller passes audio through largely intact.
- Pause drains and discards captured audio while keeping the file open; the resulting Opus stream
  has a continuous timeline rather than a gap. Bookmarks are stored per recording and can be added
  while recording from the notification action.
- WAV recording writes from the DSP thread (24-bit stereo frames do not fit the Opus packet bound),
  so a stalled filesystem can delay audio there; Opus is unaffected.
- Material 3 *Expressive* is currently expressed through the shape/type scale and motion of
  standard M3 components. `MaterialExpressiveTheme` is not used yet to avoid an unverifiable
  experimental API in a build that cannot be compiled here.
- Recordings are written to the app-specific external Music directory
  (`Android/data/com.sui.recorder/files/Music/Sui`), not to the shared collection. The library
  indexes that folder, and export/share go through SAF and FileProvider; nothing is published into
  `MediaStore` unless the user exports it there.
- Headphone monitoring exists in the engine but the recorder UI keeps it off until there is a
  control for it.
- The built-in mic split is a name guess: Android usually reports one `TYPE_BUILTIN_MIC`, and
  phones that report two name them differently, so "bottom" and "top" can land on the same
  endpoint on some hardware.
- There is no crash recovery for an abandoned take: a process killed mid-recording leaves an Ogg
  stream without its EOS page. Scanning and repair belong to the library phase.
- `SystemAudio` never resolves to an endpoint. Loopback needs playback capture with a
  `MediaProjection`, which the Oboe input path cannot open, so the setting reports that the build
  does not support it and records from the default microphone instead.
- No unit tests yet: the test dependency is wired, but tests cannot be executed in this
  environment, and unverified tests are worse than none. The native side is covered by the host
  harnesses instead.
- Waveform peaks are stored with the take, so the library never decodes for a preview. A file
  whose size changed under the app is re-measured, which is one decode for that file.
- Bookmarks and DSP tags are keyed by absolute path in Room: moving or renaming a recording
  outside Sui detaches its notes. Moving the notes into the container (`OpusTags` for Opus) is the
  durable fix.
- The A-B loop is enforced on the 100 ms position tick, so the B point can overshoot by up to one
  tick. It also restarts from A rather than seeking sample-exactly.
- Offline re-render accepts 48 kHz WAV only. Opus sources and other sample rates are refused with a
  message instead of being resampled on the fly.
- Room has no migration path yet (schema version 1). A later schema change needs a `Migration`;
  until then only the folder-refill path recovers a lost index.

## Verification log

**Host native build (2026-12-08)** — `SUI_HOST_BUILD=ON` with the real `ThirdPartyDeps.cmake`:

- opus 1.5.2, RNNoise (pinned master), SpeexDSP (pinned master) all configured and compiled
- `libsui_dsp.a` built with `-Wall -Wextra -Wpedantic` clean
- Harness results: ring buffer capacity rounding, wrap-around across the 512/1024 boundary,
  multithreaded SPSC ordering over 200 000 samples, tuning clamp/NaN handling, AEC tail frame
  alignment, RNNoise frame size == 480, Speex AEC+AGC processing a frame, Opus encoding one
  10 ms frame at 32 kbps → all passed.

**Phase 2 host tests (2026-12-09)** — same harness, extended:

- Ogg muxer: 60 packets of 10–529 bytes round-trip; every page checksum recomputed and matched,
  sequence numbers contiguous, BOS on the first page, `OpusHead` fields (version, channels,
  pre-skip, 48 000 rate) exact, `OpusTags` present, EOS on the last page, final granule equal to
  pre-skip + 60×480, and all 60 packets recoverable from the lacing tables.
- WAV writer: 16-bit and 24-bit/stereo file sizes match the patched RIFF and data chunk sizes.
- DSP chain: AEC+RNNoise+AGC run 40 frames with VAD in range and audio surviving; `rawBypass` is
  bit-exact and tears the echo canceller down; re-applying tuning rebuilds it live.
- Pipeline (Ogg): one second of 440 Hz tone pushed in 128/192/240/480-sample bursts was re-blocked,
  enhanced, encoded and muxed; the resulting file decodes with libopus into exactly 48 000 samples
  across 100 packets with no decode errors, and the page CRCs are valid.
- Pipeline (WAV): passthrough capture produced ≥ 1 s of PCM with a consistent data chunk.
- `libsui_dsp.a` rebuilt from the shipped `app/src/main/cpp/CMakeLists.txt` (not just the harness)
  with no warnings from Sui code.

**JNI consistency** — both `sui_jni.cpp` and `engine/oboe_audio_io.cpp` compile clean against the
real Oboe headers with `-Wall -Wextra` (the only warning is an unused parameter inside Oboe's own
`AudioStream.h`). A script derives the JNI descriptor of every Kotlin `external fun` and compares
it with the `RegisterNatives` table: 17 declarations, 17 registrations, all matching. This caught
three wrong descriptors, including `nativeSanitizeTuning`, which had shipped in Phase 1 with an
`int` in a `float` slot and would have failed on first call.

**Static checks** — version catalog parses as TOML; every XML resource and the manifest are
well-formed; all 82 string resources referenced from Kotlin/XML exist; every
`@string`/`@color`/`@drawable`/`@mipmap` reference resolves; format-argument counts match the
placeholder counts; each Kotlin `package` matches its directory; braces balance in all 25 Kotlin
files; and every `com.sui.recorder.*` import resolves to a declared symbol. Gradle wrapper JAR
validated as a complete zip.

**Phase 3 static verification (2026-12-09)** — the Kotlin layer still cannot be compiled here (no
JDK/SDK/NDK), so this phase was checked structurally: the manifest declares the service with
`foregroundServiceType="microphone"` and the matching `FOREGROUND_SERVICE_MICROPHONE` permission;
`.service.RecordingForegroundService` matches its package and directory; every `R.string`,
`R.drawable` and `com.sui.recorder.*` symbol referenced from the new Kotlin resolves to a declared
resource or file; format-argument counts match their placeholders; braces balance across all 29
Kotlin files. The state machine was reviewed by hand for the start/stop race (stopping while the
streams are still opening cancels the start and shuts the engine down instead of leaving an
orphaned session).

**Not verified:** Compose UI rendering, Kotlin compilation, AAPT resource linking, the
`assembleDebug` gate itself, arm64-v8a NDK compilation, Oboe stream behaviour on a device, and
Shizuku runtime behaviour. Kotlin now compiles on CI, but no native source has been through the NDK
toolchain: `engine/oboe_audio_io.cpp` and `sui_jni.cpp` have only been syntax-checked on the host
against the Oboe 1.9.3 headers and a JNI shim, so the first NDK compile and link is still the real
gate. The foreground service, notification actions, permission flow and wake-lock behaviour have
never run on a device.

**CI iteration (2026-12-09/10)** — the first GitHub Actions run (`logs_130406550438`) reached
Gradle 9.9.3 with JDK 21 and the pinned SDK packages, then failed during plugin application:
AGP 9 rejects `org.jetbrains.kotlin.android` because Kotlin support is built in. Fixing that
surfaced a second blocker before it could fail a run: `androidx.core:core:1.19.1` declares
`minCompileSdk=37` in its AAR metadata, which `compileSdk 36` cannot satisfy. Both were fixed
(migrated to built-in Kotlin, `compileSdk = 37` with `compileSdkMinor = 0`, and API 37 is only
published as `platforms;android-37.0`, so that is the package CI installs).

The next run (48452009472) got past configuration, dependency resolution and resource merging and
reached `:app:compileDebugKotlin`, which reported two real source errors. The Shizuku import used
the Maven group id as the package name: the artifact is `dev.rikka.shizuku:api`, but its classes
live in `rikka.shizuku` (the manifest and ProGuard rules already used that package). Separately
`RecordingForegroundService` called the `CoroutineScope.isActive` extension inside `scope.launch`
without importing it. Both are fixed, and the next run (48532803053) reached
`:app:compileDebugKotlin` with warnings only — the Kotlin layer compiles.

That run then failed earlier in the task graph, at `:app:checkDebugAarMetadata`: the Compose 1.13.x
modules (foundation-layout, animation, ui, ui-tooling) declare `minCompileMinorSdk=1` as well as
`minCompileSdk=37`, so compiling against android-37.0 is rejected. `compileSdkMinor` is now 1 and
CI installs `platforms;android-37.1`.

The following run (48535503467) cleared the AAR metadata check and reached the native build, so
CMake is now exercised: libopus and SpeexDSP configure, and RNNoise stopped it with `Cannot find
source file: .../rnnoise-src/src/rnn_data.c`. The pin was a 2025 master commit — the LPCNet-style
rewrite (`nnet.c`, `rnnoise_tables.c`, no trained weights in tree) — while `sui_rnnoise`'s source
list, and the tree the DSP graph was host-tested against, are the pre-rewrite layout. RNNoise is now
pinned to v0.1.1 (`6cbfd53`), whose archive contains exactly those seven files.

Reading that run took six attempts: requests to `results-receiver.actions.githubusercontent.com`
timed out while every other GitHub host answered. The workflow now tees Gradle's output to
`gradle-build.log` and, on failure, re-emits the key error lines as annotations and uploads the file
as the `gradle-build-log` artifact, so a build error stays readable from the API alone.

Run 48704548001 confirmed the RNNoise repin: `configureCMakeDebug[arm64-v8a]` passed. It then failed
at `:app:processDebugResources` with `AAPT: error: unexpected element <queries> found in
<manifest><application>` — the Shizuku package visibility block was inside `<application>`, where
AAPT does not allow it. `<queries>` now sits at manifest level, which is what the manifest merger
and the runtime package lookup both expect. That run also exposed a flaw in the new CI diagnostics:
the default runner shell is `bash -e` without `pipefail`, so `| tee` swallowed Gradle's exit status,
the build step reported success and the upload step then found no APK. The step now sets
`pipefail`, so a failing build fails the step and its errors reach the annotations.

That fix closed the loop: run 48733999554 (`b46304b`) is the first green run — Kotlin, AAPT
resource linking, the arm64-v8a/armeabi-v7a/x86_64 CMake build and the APK upload all pass.

**Phase 4 static verification (2026-12-11).** The new media layer was checked with a host harness
(`media_io.cpp` compiled against the real libopus, RNNoise and SpeexDSP archives) that writes a
440 Hz 48 kHz take, probes both WAV depths, builds a 64-bucket envelope, renders it to Ogg/Opus and
WAV, decodes the Opus back to check duration and peaks, runs the RNNoise path, and asserts the
rejection cases: 27 checks, all passing. `sui_jni.cpp` and `engine/oboe_audio_io.cpp` were
syntax-checked against the Oboe 1.9.3 headers and the JNI shim, and the JNI signature strings were
cross-checked against the Kotlin declarations. The Kotlin added in this phase has **not** been
compiled: there is no JDK in this sandbox, so CI is the first compiler to see it.
