# Sui Progress

Living status file, updated after each completed task.

## 0.2.3 (next)

Status: base prepared 2026-12-19. Version stays 0.2.2 until work on 0.2.3 starts. Findings are in
the local `checklist.md` 0.2.3 section.

- [x] Removed stale SpeexDSP, old build output and duplicate source archives from `third_party_cache/`.
- [x] Renamed the CI workflow to `.github/workflows/build.yml` and fixed the README description.
- [x] Source cleanup: unused imports, dead DAO and native helpers, spare blank lines.
- [x] LICENSE third party list updated: SpeexDSP removed, current dependencies added.
- [x] Local checklist and roadmap renamed to `.md`; both are ignored along with `CLAUDE.md` and
      `AGENTS.md`. The `*.txt` ignore rule is gone.
- [x] Package and application id moved from `com.sui.recorder` to `com.trizon.sui` across Kotlin,
      Gradle, ProGuard, the manifest and JNI. Old app data is not shared with the new id; a fresh
      install is needed.
- [ ] Open review items for 0.2.3: stereo Opus playback half length, early A-B loop wrap, main
      thread stop, input route failure state, silent playback output errors, and others listed in
      `checklist.md`.

## 0.2.2 (released 2026-12-17)

Status: released 2026-12-17. Device check item 2 confirmed by the user on 2026-12-19. The microphone
regression is fixed completely.

- [x] Fixed the microphone gain regression from 0.2.0 and 0.2.1. The default `MicBottom` route no
      longer binds a specific `AudioDeviceInfo` id, it uses device id 0 so Android picks the main
      mic. Capture always uses `VoiceRecognition`, not the quiet `Unprocessed` preset in Shizuku
      mode. Explicit top, Bluetooth and wired routes still bind their device.
- [x] Reviewed the naming preview under the template field. It uses standard `OutlinedTextField`
      `supportingText` with no custom layout. No source defect found.
- [x] Checked the AB loop: it wraps on the decoder thread every 480 samples, so worst case
      overshoot is about 10 ms. README limit corrected.
- [x] Kept the refusal of non 48 kHz WAV input and documented it.
- [x] Marked system audio loopback out of scope for 0.2.2. It needs `MediaProjection`.
- [x] Shortened comments across Kotlin and C++ sources and removed decorative separators.
- [x] Shortened `README.md` and this file, removed unnecessary dashes and fixed the clone URL.
- [x] Version 0.2.2 (versionCode 4), phase note and About fallback updated.

Verification:

- `python3 third_party_cache/check.py`: 53 source files, 171 strings, 43 Kotlin files, OK.
- C++ syntax check on changed native files passed with host header stubs.
- The mic fix and the 0.2.1 fixes were confirmed on a device on 2026-12-19.

## 0.2.1 (released 2026-12-16)

- [x] Service starts the session on `Dispatchers.IO` and removes a failed or cancelled file.
- [x] Bookmark count only increments on a real insert. Bookmark writes are serialized.
- [x] Settings DSP changes reach a running take. Removed the unused AEC tail slider.
- [x] Fixed top mic availability. Reconcile updates changed durations and refreshes on tab entry.
- [x] Share launch is guarded and FileProvider exposes the fallback folder.
- [x] Playback open and close are serialized. Seek is clamped. Speed changes rebase position.
- [x] Playback drains Sonic and the ring before reporting ended. Output requests sample rate
      conversion and rejects wrong geometry. Opus analysis skips pre skip and trims to the final
      granule. 24 bit WAV downmix sign extends first.
- [x] Buffering blocks transport changes. Speed picked during open is kept. Naming template flushes
      on dispose. Missing browser fallback is guarded.
- [x] Removed dead `setAecTailMs`. Missing native snapshot clears playing. Missing file delete
      succeeds.
- [x] On device review fixes: bitrate description, player sheet navigation inset and version
      strings.
- [x] Source review items 21 to 30 fixed. Item 20 carried to 0.2.2.

## 0.2.0

- [x] Replaced SpeexDSP with WebRTC Audio Processing: 80 Hz HPF, AEC3, RNNoise and AGC2.
- [x] Native Oboe and opusfile playback engine with Sonic speed change, seek and AB loop.
- [x] Room library index with bookmarks, DSP tags and live updates.
- [x] Live Base and Shizuku mode switching with Base fallback.
- [x] Input routing, full player sheet, offline rerender, visualizer and About card.
- [x] README build steps, architecture notes and host harness checks.

## 0.1.0

- [x] Gradle project, Material 3 theme and settings in DataStore.
- [x] Native Oboe capture, SpeexDSP and RNNoise chain, Opus/Ogg and WAV writers.
- [x] Foreground service, recorder screen, live meter and notification actions.
- [x] Library, Media3 playback, bookmarks, search, sort and export.
- [x] Host harness for the native pipeline and container round trips.

## Architecture notes

Sui uses Kotlin, Compose and Material 3. The manual `AppContainer` replaces Hilt. The native core
uses 48 kHz and 480 sample frames. `sui/ring_buffer.h` is a power of two SPSC queue with no
allocation on the audio path.

Capture has three threads. The Oboe callback copies into the capture ring. The DSP thread forms
480 sample frames and runs the chain. The writer thread owns the container and file I/O. On stop,
queued audio is drained; a partial final frame is dropped. Playback has a decoder thread, a Sonic
time stretcher and an 80 ms output ring. Its Oboe callback only drains that ring.

The DSP chain reads: WebRTC HPF and AEC3, RNNoise with a wet/dry blend, a smoothed VAD gate, then
WebRTC AGC2 in a second instance. Tuning changes apply at the next frame boundary. A device that
opens at another rate is rejected or converted by AAudio. The output stream must be 48 kHz mono.

Ogg muxing is written in tree: OpusHead, OpusTags, audio pages and an EOS page with the Ogg CRC.
Native sources are pinned to commits, not tags. Shizuku calls resolve to Base Mode on absent
service, denied permission or binder death.

The foreground service owns the recording session. The UI sends intents and reads state from
`RecordingController`; no binder is used. Level metering uses atomic reads polled about 30 times
per second. Pausing stops DSP output, so paused spans are absent from the file and timer.
