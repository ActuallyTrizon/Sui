#pragma once

#include <cstdint>

#include "sui/dsp_tuning.h"

namespace sui {

/**
 * Waveform envelope of a recording, accumulated while it is being captured.
 *
 * The Library renders one bar per bucket, so the only thing it needs is a
 * coarse peak profile. Computing that at save time means decoding the finished
 * file again, which is exactly the lag 0.1.0 showed whenever the Library opened.
 * This builds the profile from the frames that pass through the DSP thread
 * instead, so it is ready the moment `stop()` returns.
 *
 * The bucket count is fixed, but the recording length is not, so the envelope
 * keeps halving its resolution: once all 100 slots are used, every pair is
 * merged and each slot covers twice as much audio. That is O(slots) work, it
 * happens on the DSP thread, and it never allocates.
 *
 * Not thread safe: `pushFrame()` runs on the DSP thread, and only after `stop()`
 * has joined that thread may anyone read the result.
 */
class PeakEnvelope {
public:
    static constexpr int kSlots = 100;

    void reset() noexcept {
        for (float& slot : peaks_) slot = 0.0f;
        used_ = 0;
        slotPeak_ = 0.0f;
        framesInSlot_ = 0;
        framesPerSlot_ = 1;
        finished_ = false;
    }

    /// Adds one processed frame. `count` is normally `kFrameSize`.
    void pushFrame(const std::int16_t* frame, int count) noexcept {
        if (frame == nullptr || count <= 0 || finished_) return;

        // Peak of this frame, normalised to [0, 1].
        std::int32_t peak = 0;
        for (int i = 0; i < count; ++i) {
            const std::int32_t value = frame[i] < 0 ? -frame[i] : frame[i];
            if (value > peak) peak = value;
        }
        const float normalised = static_cast<float>(peak) / 32768.0f;
        if (normalised > slotPeak_) slotPeak_ = normalised;

        ++framesInSlot_;
        if (framesInSlot_ >= framesPerSlot_) commitSlot();
    }

    /// Publishes the partial last slot. Call once, after the final frame.
    void finish() noexcept {
        if (finished_) return;
        if (framesInSlot_ > 0) commitSlot();
        finished_ = true;
    }

    [[nodiscard]] const float* data() const noexcept { return peaks_; }
    [[nodiscard]] int size() const noexcept { return used_; }
    [[nodiscard]] bool isEmpty() const noexcept { return used_ == 0; }

private:
    void commitSlot() noexcept {
        if (used_ >= kSlots) merge();
        peaks_[used_++] = slotPeak_;
        slotPeak_ = 0.0f;
        framesInSlot_ = 0;
    }

    /// Halves the resolution so there is room for another slot.
    void merge() noexcept {
        const int half = kSlots / 2;
        for (int i = 0; i < half; ++i) {
            const float a = peaks_[2 * i];
            const float b = peaks_[2 * i + 1];
            peaks_[i] = a > b ? a : b;
        }
        for (int i = half; i < kSlots; ++i) peaks_[i] = 0.0f;
        used_ = half;
        framesPerSlot_ *= 2;
    }

    float peaks_[kSlots]{};
    int used_ = 0;
    float slotPeak_ = 0.0f;
    int framesInSlot_ = 0;
    int framesPerSlot_ = 1;
    bool finished_ = false;
};

} // namespace sui
