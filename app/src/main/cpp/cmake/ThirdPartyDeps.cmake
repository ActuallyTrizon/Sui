# ---------------------------------------------------------------------------
# Sui third-party audio dependency glue.
#
# Four upstream projects make up the native stack:
#   * Oboe      - low latency AAudio/OpenSL ES streams (Apache-2.0)
#   * libopus   - Opus encode/decode (BSD-3-Clause)
#   * SpeexDSP  - AEC / AGC / resampler (BSD-3-Clause)
#   * RNNoise   - neural noise suppression (BSD-3-Clause)
#
# Sources are fetched at configure time from pinned, immutable tarballs so that a
# clean checkout always builds the exact revisions the DSP graph was tuned
# against. To build offline, drop the four trees into SUI_THIRD_PARTY_DIR
# (app/src/main/cpp/third_party by default) and no network access is needed.
# ---------------------------------------------------------------------------
include_guard(GLOBAL)

include(FetchContent)

if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW) # use extraction time for downloaded archives
endif()

set(SUI_THIRD_PARTY_DIR "${CMAKE_CURRENT_LIST_DIR}/../third_party"
    CACHE PATH "Optional pre-vendored oboe/opus/speexdsp/rnnoise sources")

# Pinned revisions. Tags are resolved to commits here on purpose: a tag can be
# moved upstream, a SHA cannot.
set(SUI_OBOE_REV    "b15f5e39c01a7ada306d959e5129620b145fb8b4") # 1.9.3
set(SUI_OPUS_REV    "ddbe48383984d56acd9e1ab6a090c54ca6b735a6") # v1.5.2
set(SUI_SPEEXDSP_REV "7a158783df74efe7c2d1c6ee8363c1e695c71226")
# RNNoise is pinned to a master commit rather than the v0.2 tag: the tagged
# tarball ships neither its NEON support header nor the generated model data
# (rnnoise_data.c) that rnn.h requires, so it cannot be built as published. This
# revision carries the trained weights in-tree and needs no code generation.
set(SUI_RNNOISE_REV "70f1d256acd4b34a572f999a05c87bf00b67730d")

# sui_obtain_source(<out-var> <name> <github-owner/repo> <rev>)
#
# Prefers a vendored copy (no network, no surprises for distro packagers) and
# falls back to a pinned GitHub archive otherwise. The result is cached in
# `<out-var>` as the source directory of that dependency.
function(sui_obtain_source out_var name repo rev)
    if(EXISTS "${SUI_THIRD_PARTY_DIR}/${name}")
        set(${out_var} "${SUI_THIRD_PARTY_DIR}/${name}" PARENT_SCOPE)
        message(STATUS "Sui: third-party ${name} <- vendored (${SUI_THIRD_PARTY_DIR}/${name})")
        return()
    endif()

    FetchContent_Declare(${name}
        URL "https://github.com/${repo}/archive/${rev}.tar.gz"
    )
    FetchContent_GetProperties(${name})
    if(NOT ${name}_POPULATED)
        FetchContent_Populate(${name})
    endif()
    set(${out_var} "${${name}_SOURCE_DIR}" PARENT_SCOPE)
    message(STATUS "Sui: third-party ${name} <- ${repo}@${rev}")
endfunction()

sui_obtain_source(SUI_OBOE_SRC    oboe     "google/oboe"    ${SUI_OBOE_REV})
sui_obtain_source(SUI_OPUS_SRC    opus     "xiph/opus"      ${SUI_OPUS_REV})
sui_obtain_source(SUI_SPEEXDSP_SRC speexdsp "xiph/speexdsp" ${SUI_SPEEXDSP_REV})
sui_obtain_source(SUI_RNNOISE_SRC rnnoise  "xiph/rnnoise"  ${SUI_RNNOISE_REV})

foreach(_dir IN ITEMS SUI_OBOE_SRC SUI_OPUS_SRC SUI_SPEEXDSP_SRC SUI_RNNOISE_SRC)
    if(NOT EXISTS "${${_dir}}")
        message(FATAL_ERROR "Sui: could not resolve source directory for ${_dir}")
    endif()
endforeach()

# ---------------------------------------------------------------------------
# libopus - upstream ships a CMake build, so hand it our options and keep it out
# of the default target set.
# ---------------------------------------------------------------------------
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS       OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING        OFF CACHE BOOL "" FORCE)
set(OPUS_CUSTOM_MODES         ON  CACHE BOOL "" FORCE)
set(OPUS_FLOAT_API            ON  CACHE BOOL "" FORCE)
set(OPUS_DISABLE_HARDENING    OFF CACHE BOOL "" FORCE)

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
# SpeexDSP - autotools only upstream. `preprocess.c` includes "config.h"
# unconditionally, so the build has to synthesise the same defines that
# `./configure` would emit for a floating point / kiss-fft build.
# ---------------------------------------------------------------------------
set(SUI_SPEEXDSP_CFG_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated/speexdsp")
file(MAKE_DIRECTORY "${SUI_SPEEXDSP_CFG_DIR}")

file(WRITE "${SUI_SPEEXDSP_CFG_DIR}/config.h" "\
/* Generated by Sui's build. Equivalent to upstream's autotools output for a
   floating point build using the bundled kiss-fft. Do not edit. */
#ifndef SUI_SPEEXDSP_CONFIG_H
#define SUI_SPEEXDSP_CONFIG_H
#define EXPORT
#define FLOATING_POINT
#define USE_KISS_FFT
#define USE_ALLOCA
#endif
")

file(WRITE "${SUI_SPEEXDSP_CFG_DIR}/speexdsp_config_types.h" "\
/* Generated by Sui's build, mirrors upstream's configure output. */
#ifndef __SPEEX_TYPES_H__
#define __SPEEX_TYPES_H__
#include <stdint.h>
typedef int16_t spx_int16_t;
typedef uint16_t spx_uint16_t;
typedef int32_t spx_int32_t;
typedef uint32_t spx_uint32_t;
#endif
")

add_library(sui_speexdsp STATIC
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/mdf.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/fftwrap.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/filterbank.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/preprocess.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/resample.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/kiss_fft.c"
    "${SUI_SPEEXDSP_SRC}/libspeexdsp/kiss_fftr.c"
)
target_include_directories(sui_speexdsp
    PUBLIC  "${SUI_SPEEXDSP_SRC}/include"
            "${SUI_SPEEXDSP_SRC}/libspeexdsp"
            "${SUI_SPEEXDSP_CFG_DIR}"
    PRIVATE "${SUI_SPEEXDSP_SRC}/libspeexdsp"
)
target_compile_definitions(sui_speexdsp PRIVATE HAVE_CONFIG_H=1)

# ---------------------------------------------------------------------------
# Oboe + the aggregate link interface every DSP consumer uses.
# ---------------------------------------------------------------------------
add_library(sui_audio_deps INTERFACE)
target_link_libraries(sui_audio_deps INTERFACE sui_rnnoise sui_speexdsp opus)

if(NOT SUI_HOST_BUILD)
    set(OBOE_BUILD_TESTS   OFF CACHE BOOL "" FORCE)
    set(OBOE_BUILD_SAMPLES OFF CACHE BOOL "" FORCE)
    set(OBOE_BUILD_DOCS    OFF CACHE BOOL "" FORCE)

    add_subdirectory("${SUI_OBOE_SRC}" "${CMAKE_BINARY_DIR}/third_party/oboe" EXCLUDE_FROM_ALL)

    target_link_libraries(sui_audio_deps INTERFACE oboe log)
else()
    message(STATUS "Sui: host build - skipping Oboe (Android-only) and JNI")
endif()
