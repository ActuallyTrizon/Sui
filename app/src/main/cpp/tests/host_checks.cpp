#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <string>
#include <thread>
#include <vector>

#include <opus.h>

#include "sui/dsp_tuning.h"
#include "sui/media_io.h"
#include "sui/ogg_muxer.h"
#include "sui/playback_engine.h"
#include "sui/playback_source.h"

namespace {

namespace fs = std::filesystem;
using namespace std::chrono_literals;

int g_failures = 0;

void check(bool condition, const std::string& label) {
    if (!condition) {
        std::cerr << "FAIL: " << label << "\n";
        ++g_failures;
    } else {
        std::cout << "ok: " << label << "\n";
    }
}

void putLe16(std::vector<std::uint8_t>& out, std::uint16_t value) {
    out.push_back(static_cast<std::uint8_t>(value & 0xFF));
    out.push_back(static_cast<std::uint8_t>((value >> 8) & 0xFF));
}

void putLe32(std::vector<std::uint8_t>& out, std::uint32_t value) {
    out.push_back(static_cast<std::uint8_t>(value & 0xFF));
    out.push_back(static_cast<std::uint8_t>((value >> 8) & 0xFF));
    out.push_back(static_cast<std::uint8_t>((value >> 16) & 0xFF));
    out.push_back(static_cast<std::uint8_t>((value >> 24) & 0xFF));
}

uint16_t readLe16(const std::uint8_t* p) {
    return static_cast<std::uint16_t>(p[0] | (p[1] << 8));
}

uint32_t readLe32(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) | (static_cast<std::uint32_t>(p[3]) << 24);
}

void writeWav(const fs::path& path, int channels, const std::vector<std::int16_t>& samples,
              std::uint32_t declaredDataBytes) {
    std::vector<std::uint8_t> bytes;
    const char* riff = "RIFF";
    bytes.insert(bytes.end(), riff, riff + 4);
    putLe32(bytes, 36 + declaredDataBytes);
    const char* wave = "WAVEfmt ";
    bytes.insert(bytes.end(), wave, wave + 8);
    putLe32(bytes, 16);
    putLe16(bytes, 1);
    putLe16(bytes, static_cast<std::uint16_t>(channels));
    putLe32(bytes, 48000);
    putLe32(bytes, 48000u * static_cast<std::uint32_t>(channels) * 2u);
    putLe16(bytes, static_cast<std::uint16_t>(channels * 2));
    putLe16(bytes, 16);
    const char* data = "data";
    bytes.insert(bytes.end(), data, data + 4);
    putLe32(bytes, declaredDataBytes);
    const auto* raw = reinterpret_cast<const std::uint8_t*>(samples.data());
    bytes.insert(bytes.end(), raw, raw + samples.size() * sizeof(std::int16_t));

    std::ofstream out(path, std::ios::binary);
    out.write(reinterpret_cast<const char*>(bytes.data()),
              static_cast<std::streamsize>(bytes.size()));
}

std::vector<std::uint8_t> readAll(const fs::path& path) {
    std::ifstream in(path, std::ios::binary);
    return std::vector<std::uint8_t>((std::istreambuf_iterator<char>(in)),
                                     std::istreambuf_iterator<char>());
}

void testTruncatedWavProbe(const fs::path& dir) {
    const fs::path path = dir / "truncated.wav";
    const std::vector<std::int16_t> samples(48000, 0); // 1 second of mono 16-bit
    // Header claims 10 seconds, file has only 1 second.
    writeWav(path, 1, samples, 48000u * 2u * 10u);
    const sui::MediaInfo info = sui::probe(path.string());
    check(info.valid, "truncated WAV probes as valid");
    check(info.durationMs >= 900 && info.durationMs <= 1100,
          "truncated WAV duration is clamped to file length");
}

void testOfflineRenderFrameCount(const fs::path& dir) {
    const fs::path input = dir / "input.wav";
    const std::vector<std::int16_t> samples(481, 1000);
    writeWav(input, 1, samples, static_cast<std::uint32_t>(samples.size() * 2));

    sui::DspTuning tuning;
    tuning.rawBypass = true;

    const fs::path wavOut = dir / "out.wav";
    std::string error;
    check(sui::render(input.string(), wavOut.string(), sui::OutputFormat::Wav16, 32000, true,
                      tuning, &error),
          "WAV render succeeds");
    check(fs::file_size(wavOut) == 44 + samples.size() * 2,
          "WAV render writes only real frames");

    const fs::path oggOut = dir / "out.opus";
    error.clear();
    check(sui::render(input.string(), oggOut.string(), sui::OutputFormat::OggOpus, 32000, true,
                      tuning, &error),
          "Opus render succeeds");
    const sui::MediaInfo oggInfo = sui::probe(oggOut.string());
    check(oggInfo.valid && oggInfo.durationMs >= 9 && oggInfo.durationMs <= 11,
          "Opus render does not pad the final frame");
}

void testOpusHeadLayout(const fs::path& dir) {
    const fs::path path = dir / "head.opus";
    const std::uint32_t preSkip = 312;
    sui::OggOpusWriter writer;
    check(writer.open(path.string(), 1, 48000, static_cast<std::int32_t>(preSkip), 0x1234u),
          "OpusHead writer opens");
    check(writer.close(), "OpusHead writer closes");

    const auto bytes = readAll(path);
    std::size_t at = 0;
    for (std::size_t i = 0; i + 19 <= bytes.size(); ++i) {
        if (std::memcmp(bytes.data() + i, "OpusHead", 8) == 0) {
            at = i;
            break;
        }
    }
    check(at != 0, "OpusHead magic present");
    if (at == 0) return;
    const std::uint8_t* head = bytes.data() + at;
    check(head[8] == 1, "OpusHead version is 1");
    check(head[9] == 1, "OpusHead channels is 1");
    check(readLe16(head + 10) == preSkip, "OpusHead pre-skip is 16-bit at offset 10");
    check(readLe32(head + 12) == 48000, "OpusHead input rate is 32-bit at offset 12");
    check(readLe16(head + 16) == 0, "OpusHead output gain is zero at offset 16");
    check(head[18] == 0, "OpusHead mapping family is zero at offset 18");
}

void testStereoOpusDecode(const fs::path& dir) {
    const fs::path path = dir / "stereo.opus";
    int error = OPUS_OK;
    OpusEncoder* encoder = opus_encoder_create(48000, 2, OPUS_APPLICATION_AUDIO, &error);
    check(error == OPUS_OK && encoder != nullptr, "stereo Opus encoder opens");
    if (encoder == nullptr) return;

    int lookahead = 0;
    opus_encoder_ctl(encoder, OPUS_GET_LOOKAHEAD(&lookahead));
    sui::OggOpusWriter writer;
    check(writer.open(path.string(), 2, 48000, lookahead, 0x2222u), "stereo Ogg writer opens");

    std::vector<std::int16_t> input(480 * 2);
    for (int i = 0; i < 480; ++i) {
        input[2 * i] = 1000;
        input[2 * i + 1] = 3000;
    }
    std::vector<unsigned char> packet(1276);
    const int packets = 10;
    for (int n = 0; n < packets; ++n) {
        const int bytes = opus_encode(encoder, input.data(), 480, packet.data(),
                                      static_cast<opus_int32>(packet.size()));
        check(bytes > 0, "stereo packet encodes");
        if (bytes <= 0) break;
        writer.writePacket(packet.data(), static_cast<std::size_t>(bytes), 480);
    }
    writer.close();
    opus_encoder_destroy(encoder);

    sui::PlaybackSource source;
    std::string openError;
    check(source.open(path.string(), &openError), "stereo Opus opens");
    std::vector<std::int16_t> output(480);
    const int first = source.read(output.data(), 480);
    check(first == 480, "stereo Opus read returns full 480 frames");

    std::size_t total = first > 0 ? static_cast<std::size_t>(first) : 0;
    for (;;) {
        const int got = source.read(output.data(), 480);
        if (got <= 0) break;
        total += static_cast<std::size_t>(got);
    }
    check(total == static_cast<std::size_t>(packets) * 480,
          "stereo Opus decode returns all frames");
}

void testLoopEndPlaysToB(const fs::path& dir) {
    const fs::path path = dir / "loop.wav";
    const std::vector<std::int16_t> samples(48000 * 2, 1000); // 2 seconds
    writeWav(path, 1, samples, static_cast<std::uint32_t>(samples.size() * 2));

    sui::PlaybackEngine engine;
    std::string error;
    check(engine.open(path.string(), &error), "loop test opens");
    engine.setLoop(200, 300);
    engine.seekTo(200);
    engine.play();

    std::vector<std::int16_t> output(480);
    std::int64_t maxBeforeWrap = 0;
    bool wrapped = false;
    bool seenNearB = false;
    for (int i = 0; i < 1500 && !wrapped; ++i) {
        engine.pull(output.data(), 480);
        const std::int64_t pos = engine.positionMs();
        if (pos >= 285 && pos <= 305) seenNearB = true;
        if (!wrapped && pos <= 300) maxBeforeWrap = std::max(maxBeforeWrap, pos);
        if (seenNearB && pos <= 210) wrapped = true;
        std::this_thread::sleep_for(2ms);
    }
    engine.close();
    check(wrapped, "A-B loop wraps");
    check(maxBeforeWrap >= 285, "A-B loop plays to B before wrapping");
    check(maxBeforeWrap <= 310, "A-B loop does not pass B by more than one buffer");
}

} // namespace

int main() {
    const fs::path dir = fs::temp_directory_path() / "sui_host_checks";
    std::error_code ignored;
    fs::remove_all(dir, ignored);
    fs::create_directories(dir);

    testTruncatedWavProbe(dir);
    testOfflineRenderFrameCount(dir);
    testOpusHeadLayout(dir);
    testStereoOpusDecode(dir);
    testLoopEndPlaysToB(dir);

    fs::remove_all(dir, ignored);
    if (g_failures == 0) {
        std::cout << "All host checks passed.\n";
        return 0;
    }
    std::cerr << g_failures << " host check(s) failed.\n";
    return 1;
}
