cmake_minimum_required(VERSION 3.22.1)

project(sui LANGUAGES C CXX)

# The portable DSP core can be built (and unit tested) on a desktop toolchain by
# configuring this file directly with -DSUI_HOST_BUILD=ON.
option(SUI_HOST_BUILD "Build only the portable DSP core: no Oboe, no JNI" OFF)
option(SUI_BUILD_TESTS "Build host checks for the portable DSP core" ON)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

list(APPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_LIST_DIR}/cmake")
include(ThirdPartyDeps)

find_package(Threads REQUIRED)

# ---------------------------------------------------------------------------
# Portable DSP core.
#
# Everything in sui_dsp/ is free of Android dependencies so the hard real-time
# rules (48 kHz / 480 frame alignment, lock-free transport, the enhancement
# chain, the Opus/Ogg writer) can be exercised on a host toolchain.
# ---------------------------------------------------------------------------
add_library(sui_dsp STATIC
    sui_dsp/src/dsp_tuning.cpp
    sui_dsp/src/dsp_chain.cpp
    sui_dsp/src/media_io.cpp
    sui_dsp/src/ogg_muxer.cpp
    sui_dsp/src/playback_engine.cpp
    sui_dsp/src/playback_source.cpp
    sui_dsp/src/recording_pipeline.cpp
)
target_include_directories(sui_dsp PUBLIC "${CMAKE_CURRENT_LIST_DIR}/sui_dsp/include")
target_link_libraries(sui_dsp PUBLIC sui_audio_deps Threads::Threads)
# -O3 even in debug builds: the DSP stages run inside a 10 ms frame budget, and
# an unoptimised graph misses it on mid-range hardware.
target_compile_options(sui_dsp PRIVATE -Wall -Wextra -Wpedantic -Wno-unused-parameter -O3)

# ---------------------------------------------------------------------------
# Android stream layer. Oboe and android/log only exist on device, so this is
# excluded from host builds; the pipeline above is driven directly by the
# harness instead.
# ---------------------------------------------------------------------------
if(NOT SUI_HOST_BUILD)
    add_library(sui_engine STATIC
        engine/oboe_audio_io.cpp
        engine/oboe_playback_io.cpp
    )
    target_include_directories(sui_engine PUBLIC "${CMAKE_CURRENT_LIST_DIR}")
    target_link_libraries(sui_engine PUBLIC sui_dsp)
    target_compile_options(sui_engine PRIVATE -Wall -Wextra -Wno-unused-parameter -O3)

    # -----------------------------------------------------------------------
    # Shared library boundary.
    # -----------------------------------------------------------------------
    add_library(sui SHARED
        sui_jni.cpp
    )
    target_include_directories(sui PRIVATE "${CMAKE_CURRENT_LIST_DIR}")
    target_link_libraries(sui PRIVATE sui_engine)
    target_compile_options(sui PRIVATE -Wall -Wextra -Wno-unused-parameter)
    set_target_properties(sui PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON
        OUTPUT_NAME "sui"
    )
elseif(SUI_BUILD_TESTS)
    add_executable(sui_host_checks tests/host_checks.cpp)
    target_link_libraries(sui_host_checks PRIVATE sui_dsp)
    target_compile_options(sui_host_checks PRIVATE -Wall -Wextra -O2)
endif()
