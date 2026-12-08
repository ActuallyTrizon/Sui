cmake_minimum_required(VERSION 3.22.1)

project(sui LANGUAGES C CXX)

# The portable DSP core can be built (and unit tested) on a desktop toolchain by
# configuring this file directly with -DSUI_HOST_BUILD=ON.
option(SUI_HOST_BUILD "Build only the portable DSP core: no Oboe, no JNI" OFF)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

list(APPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_LIST_DIR}/cmake")
include(ThirdPartyDeps)

# ---------------------------------------------------------------------------
# Portable DSP core.
#
# Everything in sui_dsp/ is free of Android dependencies so the hard real-time
# rules (48 kHz / 480 frame alignment, lock-free transport) can be exercised on
# a host toolchain: tools/dsp-harness/.
# ---------------------------------------------------------------------------
add_library(sui_dsp STATIC
    sui_dsp/src/dsp_tuning.cpp
)
target_include_directories(sui_dsp PUBLIC "${CMAKE_CURRENT_LIST_DIR}/sui_dsp/include")
target_link_libraries(sui_dsp PUBLIC sui_audio_deps)
target_compile_options(sui_dsp PRIVATE -Wall -Wextra -Wpedantic -Wno-unused-parameter)

# ---------------------------------------------------------------------------
# Android shared library boundary.
# ---------------------------------------------------------------------------
if(NOT SUI_HOST_BUILD)
    add_library(sui SHARED
        sui_jni.cpp
    )
    target_link_libraries(sui PRIVATE sui_dsp)
    target_compile_options(sui PRIVATE -Wall -Wextra -Wno-unused-parameter)
    set_target_properties(sui PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON
        OUTPUT_NAME "sui"
    )
endif()

# Host builds link these into a test executable; see SUI_HOST_BUILD above.
