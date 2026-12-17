#pragma once

#include <cstdint>

#include "sui/dsp_tuning.h"

namespace sui {

/**
 * Fixed-size peak envelope built on the DSP thread while recording.
 * When all slots fill, adjacent pairs merge and resolution halves.
 * Read only after `stop()` has joined the DSP thread.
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

    void pushFrame(const std::int16_t* frame, int count) noexcept {
        if (frame == nullptr || count <= 0 || finished_) return;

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
