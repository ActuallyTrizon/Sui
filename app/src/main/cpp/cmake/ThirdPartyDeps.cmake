# ---------------------------------------------------------------------------
# Sui third-party audio dependency glue.
#
# The native stack is now:
#   * Oboe                    - low latency AAudio/OpenSL ES streams (Apache-2.0)
#   * libopus                 - Opus encode/decode (BSD-3-Clause)
#   * webrtc-audio-processing - HPF, AEC3 and AGC2 (BSD-3-Clause)
#   * RNNoise                 - neural noise suppression (BSD-3-Clause)
#   * libogg + opusfile       - Ogg/Opus demuxing for the playback engine (BSD)
#   * Sonic                   - pitch-preserved time stretching (Apache-2.0)
#
# Sources are fetched at configure time from pinned, immutable tarballs so that a
# clean checkout always builds the exact revisions the DSP graph was tuned
# against. To build offline, drop the trees into SUI_THIRD_PARTY_DIR
# (app/src/main/cpp/third_party by default, named as below) and no network access
# is needed.
# ---------------------------------------------------------------------------
include_guard(GLOBAL)

include(FetchContent)

if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW) # use extraction time for downloaded archives
endif()

set(SUI_THIRD_PARTY_DIR "${CMAKE_CURRENT_LIST_DIR}/../third_party"
    CACHE PATH "Optional pre-vendored oboe/opus/webrtc-apm/... sources")

# Pinned revisions. Tags are resolved to commits here on purpose: a tag can be
# moved upstream, a SHA cannot.
set(SUI_OBOE_REV     "b15f5e39c01a7ada306d959e5129620b145fb8b4") # 1.9.3
set(SUI_OPUS_REV     "ddbe48383984d56acd9e1ab6a090c54ca6b735a6") # v1.5.2
# RNNoise is pinned to v0.1.1 on purpose: v0.2 and later are the LPCNet-style
# rewrite (nnet.c / rnnoise_tables.c / vec_*.h) whose source set does not match
# the weights-in-tree layout below, and v0.1.1 is the tree the DSP graph was
# tuned against.
set(SUI_RNNOISE_REV  "6cbfd53eb348a8d394e0757b4025c6ded34eb2b6") # v0.1.1

# WebRTC APM. Upstream (pulseaudio/webrtc-audio-processing) is Meson only since
# v1.0, so Sui builds the maintained CMake port instead. It vendors the APM
# source tree unchanged plus a small C wrapper, and expects abseil-cpp as a
# submodule; the submodule is fetched separately below because GitHub archive
# tarballs never contain submodule content.
set(SUI_APM_REV      "2d34106f2ab170ebbdf557b8ad646e906887289f")
set(SUI_ABSEIL_REV   "edbf66288b7e21c33b39512affc593ff7c3e18fd") # what that tree pins

# Playback stack.
set(SUI_OGG_REV      "db03f952b25717fd5c4938817c9290837a4ae1b2") # v1.3.6
set(SUI_OPUSFILE_REV "0c237f414280000141a0fc0b21b17f12c8ae5ae0") # v0.12
set(SUI_SONIC_REV    "b93885dcb70aae50c6f76b0fe4e0868f029a077e") # master 2026-03

# sui_obtain_source(<out-var> <name> <github-owner/repo> <rev> <sha256>)
#
# Prefers a vendored copy (no network, no surprises for distro packagers) and
# falls back to a pinned GitHub archive otherwise. The archive hash is checked
# before extraction. The result is cached in `<out-var>` as the source
# directory of that dependency.
function(sui_obtain_source out_var name repo rev sha256)
    if(EXISTS "${SUI_THIRD_PARTY_DIR}/${name}")
        set(${out_var} "${SUI_THIRD_PARTY_DIR}/${name}" PARENT_SCOPE)
        message(STATUS "Sui: third-party ${name} <- vendored (${SUI_THIRD_PARTY_DIR}/${name})")
        return()
    endif()

    FetchContent_Declare(${name}
        URL "https://github.com/${repo}/archive/${rev}.tar.gz"
        URL_HASH SHA256=${sha256}
    )
    FetchContent_GetProperties(${name})
    if(NOT ${name}_POPULATED)
        FetchContent_Populate(${name})
    endif()
    set(${out_var} "${${name}_SOURCE_DIR}" PARENT_SCOPE)
    message(STATUS "Sui: third-party ${name} <- ${repo}@${rev}")
endfunction()

sui_obtain_source(SUI_OBOE_SRC     oboe     "google/oboe"                               ${SUI_OBOE_REV}
    bc605cc0cee75126ab22443a4b4eb3d2b69d0bdc3caf07450659a11798fcb4a1)
sui_obtain_source(SUI_OPUS_SRC     opus     "xiph/opus"                                 ${SUI_OPUS_REV}
    18e9d9e26565e279753aafb6823a482ef85ea9fddbfdcdbff8fd095b12dd96b6)
sui_obtain_source(SUI_RNNOISE_SRC  rnnoise  "xiph/rnnoise"                              ${SUI_RNNOISE_REV}
    5900832175a507e1ee5d4d596ff2c2b3a4eb66c59d2a12d33095c79e673e953d)
sui_obtain_source(SUI_APM_SRC      apm      "jiemojiemo/webrtc-audio-processing-cmake"  ${SUI_APM_REV}
    ae4eaa2a22ba041ebe187372fad38e57ef23b690263d7ff8182986f3ffbe4ce1)
sui_obtain_source(SUI_ABSEIL_SRC   abseil   "abseil/abseil-cpp"                         ${SUI_ABSEIL_REV}
    535446e459f25a6e8061fd48afb53a9ef517a8bdad13539a812f95a777ce5385)
sui_obtain_source(SUI_OGG_SRC      ogg      "xiph/ogg"                                  ${SUI_OGG_REV}
    20fb2b33748c24ddbbb5ad9e105cc258709a8703b5bd6d6480386bfd9c113be4)
sui_obtain_source(SUI_OPUSFILE_SRC opusfile "xiph/opusfile"                             ${SUI_OPUSFILE_REV}
    b7d0700675f64763f9c24c7c118be3e8e8c2118bc5896327abfc99a74979d14a)
sui_obtain_source(SUI_SONIC_SRC    sonic    "waywardgeek/sonic"                         ${SUI_SONIC_REV}
    b76d832649306b53e716c271014c0b8f89f6bcefc43e5068a2eca3cf1946324c)

foreach(_dir IN ITEMS SUI_OBOE_SRC SUI_OPUS_SRC SUI_RNNOISE_SRC SUI_APM_SRC
                      SUI_ABSEIL_SRC SUI_OGG_SRC SUI_OPUSFILE_SRC SUI_SONIC_SRC)
    if(NOT EXISTS "${${_dir}}")
        message(FATAL_ERROR "Sui: could not resolve source directory for ${_dir}")
    endif()
endforeach()

# ---------------------------------------------------------------------------
# libopus - upstream ships a CMake build, so hand it our options and keep it out
# of the default target set.
# ---------------------------------------------------------------------------
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS     OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING      OFF CACHE BOOL "" FORCE)
set(OPUS_DISABLE_HARDENING  OFF CACHE BOOL "" FORCE)

add_subdirectory("${SUI_OPUS_SRC}" "${CMAKE_BINARY_DIR}/third_party/opus" EXCLUDE_FROM_ALL)

# ---------------------------------------------------------------------------
# RNNoise - no upstream CMake file, so build the library sources directly.
# `denoise.c` needs only src/ and include/ on the include path and no config.h.
# ---------------------------------------------------------------------------
add_library(sui_rnnoise STATIC
    "${SUI_RNNOISE_SRC}/src/denoise.c"
    "${SUI_RNNOISE_SRC}/src/rnn.c"
    "${SUI_RNNOISE_SRC}/src/rnn_data.c"
    "${SUI_RNNOISE_SRC}/src/rnn_reader.c"
    "${SUI_RNNOISE_SRC}/src/celt_lpc.c"
    "${SUI_RNNOISE_SRC}/src/pitch.c"
    "${SUI_RNNOISE_SRC}/src/kiss_fft.c"
)
target_include_directories(sui_rnnoise
    PUBLIC  "${SUI_RNNOISE_SRC}/include"
    PRIVATE "${SUI_RNNOISE_SRC}/src"
)
target_compile_options(sui_rnnoise PRIVATE -O3 -ffast-math -fno-finite-math-only)

# ---------------------------------------------------------------------------
# WebRTC Audio Processing (HPF + AEC3 + AGC2).
#
# The CMake port is added as a subproject. Three things have to be arranged
# before `add_subdirectory` works on all three ABIs:
#   1. its `abseil-cpp/` submodule directory has to exist, because the port does
#      `add_subdirectory(abseil-cpp)`;
#   2. the ASM language has to be enabled, or the two 32-bit ARM kernels are
#      silently dropped and the link fails;
#   3. three build defects in its CMake files are corrected in place
#      (``-mfloat-abi=soft` on aarch64, the missing AVX2 FIR source on x86, and
#      the missing `-mavx2` flag) - see PatchWebRtcApm.cmake.
# ---------------------------------------------------------------------------
# The archive of that repository carries `abseil-cpp/` as an empty directory
# (GitHub turns submodule entries into empty folders), so the placeholder has to
# go before the real tree can be linked in its place.
if(NOT EXISTS "${SUI_APM_SRC}/abseil-cpp/CMakeLists.txt")
    file(REMOVE_RECURSE "${SUI_APM_SRC}/abseil-cpp")
    file(CREATE_LINK "${SUI_ABSEIL_SRC}" "${SUI_APM_SRC}/abseil-cpp" SYMBOLIC)
endif()

# Build defects in the pinned APM tree are corrected here; see the module for
# what each fix is for and why it has to be textual.
include("${CMAKE_CURRENT_LIST_DIR}/PatchWebRtcApm.cmake")

# 32-bit ARM builds two of APM's kernels as hand written assembly
# (`complex_bit_reverse_arm.S`, `filter_ar_fast_q12_armv7.S`). Without the ASM
# language enabled CMake silently drops those sources and the shared library
# fails to link with `undefined symbol: WebRtcSpl_ComplexBitReverse`.
enable_language(ASM)

set(BUILD_EXAMPLE OFF CACHE BOOL "" FORCE)
add_subdirectory("${SUI_APM_SRC}" "${CMAKE_BINARY_DIR}/third_party/webrtc_apm" EXCLUDE_FROM_ALL)

# The public APM header includes absl headers directly, and absl is linked
# PRIVATE by that project, so its include directory has to be re-exported here.
target_include_directories(webrtc_apm_wrapper PUBLIC "${SUI_ABSEIL_SRC}")

# ---------------------------------------------------------------------------
# libogg - upstream releases ship config_types.h as a configure template. Generate
# the Android/Linux form locally, then build only the two translation units.
# ---------------------------------------------------------------------------
set(_sui_ogg_config_dir "${CMAKE_BINARY_DIR}/third_party/ogg/include/ogg")
file(MAKE_DIRECTORY "${_sui_ogg_config_dir}")
set(INCLUDE_INTTYPES_H 1)
set(INCLUDE_STDINT_H 1)
set(INCLUDE_SYS_TYPES_H 1)
set(SIZE16 int16_t)
set(USIZE16 uint16_t)
set(SIZE32 int32_t)
set(USIZE32 uint32_t)
set(SIZE64 int64_t)
set(USIZE64 uint64_t)
configure_file(
    "${SUI_OGG_SRC}/include/ogg/config_types.h.in"
    "${_sui_ogg_config_dir}/config_types.h"
    @ONLY
)
add_library(sui_ogg STATIC
    "${SUI_OGG_SRC}/src/bitwise.c"
    "${SUI_OGG_SRC}/src/framing.c"
)
target_include_directories(sui_ogg PUBLIC
    "${SUI_OGG_SRC}/include"
    "${CMAKE_BINARY_DIR}/third_party/ogg/include"
)

# ---------------------------------------------------------------------------
# opusfile - autotools only, and the HTTP layer is not needed for local files.
# `wincerts.c`/`http.c` are therefore left out; `config.h` is optional
# (HAVE_CONFIG_H is not defined).
# ---------------------------------------------------------------------------
add_library(sui_opusfile STATIC
    "${SUI_OPUSFILE_SRC}/src/opusfile.c"
    "${SUI_OPUSFILE_SRC}/src/info.c"
    "${SUI_OPUSFILE_SRC}/src/internal.c"
    "${SUI_OPUSFILE_SRC}/src/stream.c"
)
target_include_directories(sui_opusfile
    PUBLIC  "${SUI_OPUSFILE_SRC}/include"
    PRIVATE "${SUI_OPUSFILE_SRC}/src"
            "${SUI_OPUS_SRC}/include"
            "${SUI_OGG_SRC}/include"
)
target_link_libraries(sui_opusfile PUBLIC sui_ogg opus)
target_compile_options(sui_opusfile PRIVATE -O3)

# ---------------------------------------------------------------------------
# Sonic - one C file, no build system of its own.
# ---------------------------------------------------------------------------
add_library(sui_sonic STATIC "${SUI_SONIC_SRC}/sonic.c")
target_include_directories(sui_sonic PUBLIC "${SUI_SONIC_SRC}")
target_compile_options(sui_sonic PRIVATE -O3)

# ---------------------------------------------------------------------------
# Oboe + the aggregate link interface every DSP consumer uses.
# ---------------------------------------------------------------------------
add_library(sui_audio_deps INTERFACE)
target_link_libraries(sui_audio_deps INTERFACE
    sui_rnnoise
    webrtc_apm_wrapper
    opus
    sui_ogg
    sui_opusfile
    sui_sonic
)

if(NOT SUI_HOST_BUILD)
    set(OBOE_BUILD_TESTS   OFF CACHE BOOL "" FORCE)
    set(OBOE_BUILD_SAMPLES OFF CACHE BOOL "" FORCE)
    set(OBOE_BUILD_DOCS    OFF CACHE BOOL "" FORCE)

    add_subdirectory("${SUI_OBOE_SRC}" "${CMAKE_BINARY_DIR}/third_party/oboe" EXCLUDE_FROM_ALL)

    target_link_libraries(sui_audio_deps INTERFACE oboe log)
else()
    message(STATUS "Sui: host build - skipping Oboe (Android-only) and JNI")
endif()
