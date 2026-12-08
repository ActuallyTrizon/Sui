#pragma once

#include <atomic>
#include <cstddef>
#include <cstring>
#include <type_traits>

namespace sui {

/**
 * Lock-free single-producer / single-consumer ring buffer.
 *
 * This is the only transport between Oboe's real-time callback thread and the
 * DSP/writer threads, so it must never allocate, lock, or call into the JVM.
 * The producer alone writes `writeIndex_`, the consumer alone writes
 * `readIndex_`; publishing happens with release stores and observation with
 * acquire loads, which is sufficient (and cheapest) on the weakly ordered
 * arm64 memory model.
 *
 * Capacity is rounded up to a power of two so index wrapping is a mask instead
 * of a modulo, and both ends are padded onto separate cache lines to avoid
 * false sharing between the audio thread and the writer thread.
 *
 * @tparam T element type, trivially copyable (int16_t, float, packets...)
 * @tparam CapacityPow2 requested capacity; rounded up to the next power of two
 */
template <typename T, std::size_t CapacityPow2>
class SpscRingBuffer {
    static_assert(std::is_trivially_copyable_v<T>,
                  "SpscRingBuffer only transports trivially copyable elements");
    static_assert(CapacityPow2 > 0, "capacity must be non-zero");

public:
    static constexpr std::size_t capacity() noexcept {
        // Round up to a power of two.
        std::size_t c = 1;
        while (c < CapacityPow2) c <<= 1;
        return c;
    }

    SpscRingBuffer() = default;
    SpscRingBuffer(const SpscRingBuffer&) = delete;
    SpscRingBuffer& operator=(const SpscRingBuffer&) = delete;

    /// Frames currently readable by the consumer.
    [[nodiscard]] std::size_t availableRead() const noexcept {
        const std::size_t w = writeIndex_.load(std::memory_order_acquire);
        const std::size_t r = readIndex_.load(std::memory_order_relaxed);
        return w - r;
    }

    /// Slots currently free for the producer.
    [[nodiscard]] std::size_t availableWrite() const noexcept {
        const std::size_t w = writeIndex_.load(std::memory_order_relaxed);
        const std::size_t r = readIndex_.load(std::memory_order_acquire);
        return capacity() - (w - r);
    }

    [[nodiscard]] bool empty() const noexcept { return availableRead() == 0; }

    /**
     * Producer side. Copies as much of `count` as fits and returns the number
     * of elements actually written, so a caller on the audio thread can drop
     * the remainder without blocking.
     */
    std::size_t write(const T* src, std::size_t count) noexcept {
        const std::size_t w = writeIndex_.load(std::memory_order_relaxed);
        const std::size_t r = readIndex_.load(std::memory_order_acquire);
        const std::size_t free = capacity() - (w - r);
        const std::size_t n = count < free ? count : free;
        if (n == 0) return 0;

        const std::size_t mask = capacity() - 1;
        const std::size_t first = (w & mask);
        const std::size_t chunk = (n < capacity() - first) ? n : (capacity() - first);
        std::memcpy(&storage_[first], src, chunk * sizeof(T));
        if (n > chunk) {
            std::memcpy(&storage_[0], src + chunk, (n - chunk) * sizeof(T));
        }

        writeIndex_.store(w + n, std::memory_order_release);
        return n;
    }

    /// Consumer side. Returns the number of elements actually read.
    std::size_t read(T* dst, std::size_t maxCount) noexcept {
        const std::size_t r = readIndex_.load(std::memory_order_relaxed);
        const std::size_t w = writeIndex_.load(std::memory_order_acquire);
        const std::size_t avail = w - r;
        const std::size_t n = maxCount < avail ? maxCount : avail;
        if (n == 0) return 0;

        const std::size_t mask = capacity() - 1;
        const std::size_t first = (r & mask);
        const std::size_t chunk = (n < capacity() - first) ? n : (capacity() - first);
        std::memcpy(dst, &storage_[first], chunk * sizeof(T));
        if (n > chunk) {
            std::memcpy(dst + chunk, &storage_[0], (n - chunk) * sizeof(T));
        }

        readIndex_.store(r + n, std::memory_order_release);
        return n;
    }

    /// Consumer side: peek without consuming (used by the visualiser tap).
    std::size_t peek(T* dst, std::size_t maxCount) const noexcept {
        const std::size_t r = readIndex_.load(std::memory_order_acquire);
        const std::size_t w = writeIndex_.load(std::memory_order_acquire);
        const std::size_t avail = w - r;
        const std::size_t n = maxCount < avail ? maxCount : avail;
        if (n == 0) return 0;

        const std::size_t mask = capacity() - 1;
        const std::size_t first = (r & mask);
        const std::size_t chunk = (n < capacity() - first) ? n : (capacity() - first);
        std::memcpy(dst, &storage_[first], chunk * sizeof(T));
        if (n > chunk) {
            std::memcpy(dst + chunk, &storage_[0], (n - chunk) * sizeof(T));
        }
        return n;
    }

    /// Only safe while both sides are stopped (session teardown).
    void reset() noexcept {
        readIndex_.store(0, std::memory_order_relaxed);
        writeIndex_.store(0, std::memory_order_relaxed);
    }

private:
    static constexpr std::size_t kCacheLine = 64;

    alignas(kCacheLine) std::atomic<std::size_t> writeIndex_{0};
    alignas(kCacheLine) std::atomic<std::size_t> readIndex_{0};
    alignas(kCacheLine) T storage_[capacity()]{};
};

} // namespace sui
