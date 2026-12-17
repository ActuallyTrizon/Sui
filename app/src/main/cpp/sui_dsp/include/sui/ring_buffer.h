#pragma once

#include <atomic>
#include <cstddef>
#include <cstring>
#include <type_traits>

namespace sui {

/**
 * Lock-free single-producer, single-consumer ring buffer for real-time audio.
 * Capacity rounds up to a power of two. No allocation or locks.
 */
template <typename T, std::size_t CapacityPow2>
class SpscRingBuffer {
    static_assert(std::is_trivially_copyable_v<T>,
                  "SpscRingBuffer only transports trivially copyable elements");
    static_assert(CapacityPow2 > 0, "capacity must be non-zero");

public:
    static constexpr std::size_t capacity() noexcept {
        std::size_t c = 1;
        while (c < CapacityPow2) c <<= 1;
        return c;
    }

    SpscRingBuffer() = default;
    SpscRingBuffer(const SpscRingBuffer&) = delete;
    SpscRingBuffer& operator=(const SpscRingBuffer&) = delete;

    [[nodiscard]] std::size_t availableRead() const noexcept {
        const std::size_t w = writeIndex_.load(std::memory_order_acquire);
        const std::size_t r = readIndex_.load(std::memory_order_relaxed);
        return w - r;
    }

    [[nodiscard]] std::size_t availableWrite() const noexcept {
        const std::size_t w = writeIndex_.load(std::memory_order_relaxed);
        const std::size_t r = readIndex_.load(std::memory_order_acquire);
        return capacity() - (w - r);
    }

    [[nodiscard]] bool empty() const noexcept { return availableRead() == 0; }

    /// Copies what fits and returns the number of elements written.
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

    /// Returns the number of elements read.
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

    /// Call only while both sides are stopped.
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
