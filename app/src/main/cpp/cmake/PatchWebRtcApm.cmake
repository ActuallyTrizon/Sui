# ---------------------------------------------------------------------------
# Build fixes applied to the fetched WebRTC Audio Processing tree.
#
# The APM sources are downloaded from a pinned archive, not vendored, so the two
# build defects below have to be corrected in place at configure time. Each fix
# is textual and therefore additive-safe: the file is only rewritten when the
# pattern is still present, and every fix is verified afterwards so a future
# revision bump fails the configure step instead of producing a library that
# cannot link.
#
# Included from ThirdPartyDeps.cmake; also runnable on its own:
#   cmake -DSUI_APM_SRC=<apm source dir> -P cmake/PatchWebRtcApm.cmake
# ---------------------------------------------------------------------------

# sui_patch_file(<file> <find> <replace> <what>)
#
# Idempotent: a tree that already carries the replacement is left alone, because
# CMake reconfigures this tree on every Gradle build.
function(sui_patch_file file find replace what)
    file(READ "${file}" _text)
    string(FIND "${_text}" "${replace}" _done)
    if(NOT _done EQUAL -1)
        return()
    endif()
    string(FIND "${_text}" "${find}" _index)
    if(_index EQUAL -1)
        return()
    endif()
    string(REPLACE "${find}" "${replace}" _text "${_text}")
    file(WRITE "${file}" "${_text}")
    message(STATUS "Sui: patched ${what}")
endfunction()

set(_sui_apm_webrtc "${SUI_APM_SRC}/webrtc/CMakeLists.txt")
set(_sui_apm_common_audio "${SUI_APM_SRC}/webrtc/common_audio/CMakeLists.txt")

# 1. `-mfloat-abi=soft` is only valid for 32-bit ARM, but the project applies it
#    whenever NEON is enabled, which aarch64 clang rejects outright.
sui_patch_file("${_sui_apm_webrtc}"
    "if (have_neon)\n    add_compile_options(-mfloat-abi=soft)"
    "if (have_neon AND have_armv7)\n    add_compile_options(-mfloat-abi=soft)"
    "webrtc -mfloat-abi=soft guard")

# 2. `common_audio/fir_filter_factory.cc` constructs `FIRFilterAVX2` whenever the
#    CPU reports AVX2, but the x86 source block never adds `fir_filter_avx2.cc`,
#    so x86_64 links with `undefined symbol: FIRFilterAVX2::FIRFilterAVX2`.
#    Upstream Meson builds that file, which is what this restores.
sui_patch_file("${_sui_apm_common_audio}"
    "            \"fir_filter_sse.cc\"\n            \"fir_filter_sse.h\""
    "            \"fir_filter_sse.cc\"\n            \"fir_filter_sse.h\"\n            \"fir_filter_avx2.cc\"\n            \"fir_filter_avx2.h\""
    "common_audio AVX2 FIR source")

# 3. The two AVX2 kernels need `-mavx2` (the project only adds `-mavx -mfma` for
#    the whole directory). Keeping the wider flag on those files alone means the
#    rest of the module cannot emit AVX2 code on a CPU that lacks it, so the
#    runtime CPU check in the factory still protects every caller.
set(_sui_apm_avx2_marker "# Sui: AVX2 kernel flags")
file(READ "${_sui_apm_webrtc}" _sui_apm_webrtc_text)
string(FIND "${_sui_apm_webrtc_text}" "${_sui_apm_avx2_marker}" _sui_apm_avx2_index)
if(_sui_apm_avx2_index EQUAL -1)
    file(APPEND "${_sui_apm_webrtc}" "
${_sui_apm_avx2_marker}
if (have_avx2)
    set_source_files_properties(
        \"\${CMAKE_CURRENT_SOURCE_DIR}/common_audio/fir_filter_avx2.cc\"
        \"\${CMAKE_CURRENT_SOURCE_DIR}/common_audio/resampler/sinc_resampler_avx2.cc\"
        PROPERTIES COMPILE_OPTIONS \"-mavx2;-mfma\")
endif()
")
    message(STATUS "Sui: patched webrtc -mavx2 kernel flags")
    # Re-read so the verification below sees the appended block too.
    file(READ "${_sui_apm_webrtc}" _sui_apm_webrtc_text)
endif()

# --- verification ----------------------------------------------------------
file(READ "${_sui_apm_common_audio}" _sui_apm_common_text)
if(NOT _sui_apm_common_text MATCHES "fir_filter_avx2\\.cc")
    message(FATAL_ERROR
        "Sui: the AVX2 FIR source patch did not apply. Check SUI_APM_REV against the pinned tree.")
endif()
if(NOT _sui_apm_webrtc_text MATCHES "have_neon AND have_armv7")
    message(FATAL_ERROR
        "Sui: the -mfloat-abi patch did not apply. Check SUI_APM_REV against the pinned tree.")
endif()
if(NOT _sui_apm_webrtc_text MATCHES "AVX2 kernel flags")
    message(FATAL_ERROR
        "Sui: the AVX2 flag patch did not apply. Check SUI_APM_REV against the pinned tree.")
endif()
